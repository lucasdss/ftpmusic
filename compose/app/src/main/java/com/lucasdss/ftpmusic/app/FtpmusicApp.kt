package com.lucasdss.ftpmusic.app

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.lucasdss.ftpmusic.app.data.cache.CacheService
import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker
import com.lucasdss.ftpmusic.app.data.db.PlaylistSyncWorker
import com.lucasdss.ftpmusic.app.data.db.ScrobbleSyncWorker
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class FtpmusicApp :
    Application(),
    Configuration.Provider {

    /**
     * ADR-0140 / WorkManager wiring: workers are `@HiltWorker` with
     * `@AssistedInject` constructors, so the default reflective factory cannot
     * instantiate them. Without this provider every periodic/unique worker
     * (metadata sync, enrichment) fails at instantiation and `doWork` never
     * runs — see docs/FTPMUSIC_DIAGNOSTICS_20261031_SYNC_PLAYBACK_BEHAVIOR_REPORT.md F1.
     * The manifest removes the stock `WorkManagerInitializer` so WorkManager
     * initialises on demand with this configuration.
     */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    @Inject lateinit var workerFactory: HiltWorkerFactory

    @Inject lateinit var downloadManager: DownloadManager

    @Inject lateinit var cacheService: CacheService

    @Inject lateinit var playlistSyncWorker: PlaylistSyncWorker

    @Inject lateinit var scrobbleSyncWorker: ScrobbleSyncWorker

    @Inject lateinit var metadataSyncWorker: MetadataSyncWorker

    @Inject lateinit var storage: SecureStorage

    @Inject lateinit var offlineModeManager: OfflineModeManager

    @Inject lateinit var networkPolicyHolder: com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyHolder

    @Inject lateinit var serverConfigStore: com.lucasdss.ftpmusic.app.di.ServerConfigStore

    @Inject lateinit var serverReachabilityMonitor: com.lucasdss.ftpmusic.app.data.repository.ServerReachabilityMonitor

    @Inject lateinit var preferenceBootstrap: com.lucasdss.ftpmusic.app.data.preferences.PreferenceBootstrap

    @Inject lateinit var appUpdateProbe: com.lucasdss.ftpmusic.app.data.update.AppUpdateProbe

    @Inject lateinit var syncHealthGuard: com.lucasdss.ftpmusic.app.data.sync.SyncHealthGuard

    @Inject lateinit var dailyMixRepository: com.lucasdss.ftpmusic.app.data.repository.DailyMixRepository

    @Inject lateinit var configRestoreService: com.lucasdss.ftpmusic.app.data.backup.ConfigRestoreService

    @Inject lateinit var backupScheduleStore: com.lucasdss.ftpmusic.app.data.backup.BackupScheduleStore

    @Inject lateinit var backupScheduler: com.lucasdss.ftpmusic.app.data.backup.BackupScheduler

    override fun onCreate() {
        super.onCreate()
        // N7: a process boundary in the ring. Without it a process death reads
        // as a multi-hour network outage between the last teardown line and the
        // first line of the new process.
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-app",
            "app start pid=${android.os.Process.myPid()} " +
                "ver=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})",
        )
        // Single authoritative server-config restore — runs before any worker,
        // ViewModel, playback or UI composition. A transient read failure keeps
        // the store uninitialized so splash/MediaService/UI can retry.
        try {
            serverConfigStore.initialize()
        } catch (e: Exception) {
            Log.w("ftpmusic-network", "Server config restore failed: ${e.message}")
        }
        // Restore the persisted offline toggle BEFORE any worker starts, so the
        // download manager, sync workers and scrobble service all respect it
        // from the first network call. (SettingsViewModel also re-applies it on
        // settings open — this is the process-death safety net.)
        try {
            offlineModeManager.initialize()
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-offline", "Offline restore failed: ${e.message}")
        }
        // Restore prefs that live in process RAM (headers, journal, continuous
        // play, cover quota) before workers / first network (ADR-0044).
        try {
            preferenceBootstrap.hydrate()
        } catch (e: Exception) {
            Log.w("ftpmusic-prefs", "Preference bootstrap failed: ${e.message}")
        }
        // ADR-0119 / car BT: restore last-N resume crumbs across process death.
        try {
            com.lucasdss.ftpmusic.app.playback.BtResumeEvents.bind(storage)
        } catch (e: Exception) {
            Log.w("ftpmusic-bt", "BtResumeEvents bind failed: ${e.message}")
        }
        // Seed OS network before reachability monitor (airplane-at-boot gate).
        try {
            val cm = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            com.lucasdss.ftpmusic.app.di.NetworkAvailabilityHolder.initialize(cm)
        } catch (e: Exception) {
            Log.w("ftpmusic-net", "OS network seed failed: ${e.message}")
        }
        // Keepalive + NetworkCallback so ReachabilityStateHolder recovers when
        // the server/network come back even if the UI is idle (no opportunistic
        // API traffic). Must start AFTER config + offline restore.
        try {
            serverReachabilityMonitor.start()
        } catch (e: Exception) {
            Log.w("ftpmusic-reachability", "Reachability monitor start failed: ${e.message}")
        }
        // ADR-0105: restore cellular media + sync Wi‑Fi-only before download/sync workers.
        try {
            networkPolicyHolder.initialize()
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-netpolicy", "Network policy restore failed: ${e.message}")
        }
        // v1.0.0: Remote Library Management (yt-dlp) removed. Purge any
        // credentials stored by pre-release builds of that feature — the
        // feature is unreachable now, so stale secrets must not linger.
        try {
            storage.removeRemoteSourceKeys()
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-secure", "Remote-source key cleanup failed: ${e.message}")
        }
        // Configure Coil with a dedicated disk cache for cover art.
        // Size follows Settings cover-art quota (default 300MB).
        try {
            val coverQuotaBytes = coverArtQuotaBytes()
            // crossfade(false): Lazy list fling must not pay appear-anim cost
            // on every recycled cell (ADR 0096 / SCROLL_FPS). CoverArtImage
            // already forces sized decode + no crossfade; defaults match.
            // Dedicated OkHttp client for Coil — same custom headers as Subsonic
            // REST, separate pool so cover fetches do not starve API maxRequestsPerHost.
            val coilHttp = okhttp3.OkHttpClient.Builder()
                .addInterceptor(com.lucasdss.ftpmusic.app.data.network.RequestTraceInterceptor())
                .addInterceptor(com.lucasdss.ftpmusic.app.data.network.CustomHeadersInterceptor())
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            coil.ImageLoader.Builder(this)
                .okHttpClient(coilHttp)
                .diskCache {
                    coil.disk.DiskCache.Builder()
                        .directory(cacheDir.resolve("coil_cover_cache"))
                        .maxSizeBytes(coverQuotaBytes)
                        .build()
                }
                .crossfade(false)
                .allowHardware(true)
                .apply {
                    if (BuildConfig.IMAGE_DIAGNOSTICS) {
                        logger(coil.util.DebugLogger())
                    }
                }
                .build()
                .let { coil.Coil.setImageLoader(it) }
            if (BuildConfig.IMAGE_DIAGNOSTICS) {
                Log.w("ftpmusic-images", "[diag] Coil ImageLoader installed (DebugLogger on)")
            }
        } catch (e: Exception) {
            if (BuildConfig.IMAGE_DIAGNOSTICS) {
                Log.w(
                    "ftpmusic-images",
                    "[diag] Coil ImageLoader setup FAILED: ${e.javaClass.simpleName}: ${e.message}",
                )
            }
        }
        // Start download worker — processes cache-warming, play-queue pre-fetch, and user downloads
        downloadManager.start()
        // Start playlist sync worker — flushes pending changes to server
        playlistSyncWorker.start()
        // ADR-0166: drain pending listen_events to Navidrome
        scrobbleSyncWorker.start()
        offlineModeManager.addOnOnlineListener { scrobbleSyncWorker.flushNow() }
        // Start metadata sync — initial run, then periodic via WorkManager
        metadataSyncWorker.start()
        schedulePeriodicMetadataSync()
        try {
            com.lucasdss.ftpmusic.app.ui.library.FirstLoginSyncNotifier.install(this)
        } catch (e: Exception) {
            Log.w("ftpmusic-sync", "First-login sync notifier install failed: ${e.message}")
        }
        try {
            backupScheduler.sync(backupScheduleStore.enabled())
        } catch (e: Exception) {
            Log.w("ftpmusic-backup", "schedule backup failed: ${e.javaClass.simpleName}")
        }
        observeForegroundSyncHealth()
        // ADR-0140: cold-start Play update probe (issue tray); fail-soft.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                appUpdateProbe.probe()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ftpmusic-update", "[App] update probe failed: ${e.message}")
            }
        }
        // Initialize auto-cache byte counters for LRU eviction; then heal
        // download intent from a prior config restore (ADR-0182).
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                cacheService.initialize()
                Log.d("ftpmusic-cache", "[App] CacheService initialized")
            } catch (e: Exception) {
                Log.w("ftpmusic-cache", "[App] CacheService init failed: ${e.message}")
            }
            try {
                configRestoreService.healPendingDownloadsAfterInit()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ftpmusic-backup", "[App] download heal failed: ${e.message}")
            }
        }
        // DM-16: rescue orphan ready→pending and drop stale building rows after
        // process death, without waiting for the next Home/sync generation.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                dailyMixRepository.reconcileOrphans()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ftpmusic-dailymix", "[App] reconcileOrphans failed: ${e.message}")
            }
        }
    }

    /**
     * F1 follow-up (§11.4 / §6.4): WorkManager is the only automatic sync
     * trigger, and periodic work can be deferred for days. ON_START fires once
     * per app foreground (not per activity), which is exactly the moment we can
     * compare persisted stamps and compensate with one DELTA if WM has gone
     * silent. Cheap: prefs reads plus a fire-and-forget `syncNowAsync`.
     */
    private fun observeForegroundSyncHealth() {
        try {
            androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(
                object : androidx.lifecycle.DefaultLifecycleObserver {
                    override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                        try {
                            serverReachabilityMonitor.setAppForeground(true)
                        } catch (e: Exception) {
                            Log.w("ftpmusic-reachability", "foreground reachability resume failed: ${e.message}")
                        }
                        try {
                            syncHealthGuard.onAppForeground()
                        } catch (e: Exception) {
                            Log.w("ftpmusic-synchealth", "foreground sync-health check failed: ${e.message}")
                        }
                    }

                    override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                        try {
                            // Keepalive slowdown only — NetworkCallback stays registered.
                            serverReachabilityMonitor.setAppForeground(false)
                        } catch (e: Exception) {
                            Log.w("ftpmusic-reachability", "background reachability slowdown failed: ${e.message}")
                        }
                    }
                },
            )
        } catch (e: Exception) {
            // ProcessLifecycleOwner unavailable (plain-JVM / unusual host) — the
            // periodic worker stays the only trigger, exactly as before.
            Log.w("ftpmusic-synchealth", "foreground observer unavailable: ${e.message}")
        }
    }

    private fun schedulePeriodicMetadataSync() {
        try {
            networkPolicyHolder.rescheduleMetadataSync()
        } catch (e: IllegalStateException) {
            // WorkManager not available (unit test environment)
            Log.d("ftpmusic-work", "WorkManager not available: ${e.message}")
        } catch (e: Exception) {
            Log.w("ftpmusic-work", "schedulePeriodicMetadataSync failed: ${e.message}")
        }
    }

    private fun coverArtQuotaBytes(): Long {
        val mb = storage.get(SecureStorage.KEY_COVER_ART_QUOTA_MB)?.toIntOrNull()
            ?: com.lucasdss.ftpmusic.app.data.cache.CoverArtFallbackService.DEFAULT_QUOTA_MB
        return mb.coerceIn(50, 1000).toLong() * 1024 * 1024
    }
}
