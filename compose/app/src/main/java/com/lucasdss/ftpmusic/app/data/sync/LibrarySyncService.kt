package com.lucasdss.ftpmusic.app.data.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.lucasdss.ftpmusic.app.MainActivity
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker
import com.lucasdss.ftpmusic.app.data.db.SyncStatus
import com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog
import com.lucasdss.ftpmusic.app.ui.library.FirstSyncBannerState
import com.lucasdss.ftpmusic.app.ui.library.FirstSyncRunningSubtitle
import com.lucasdss.ftpmusic.app.ui.library.toDisplay
import com.lucasdss.ftpmusic.app.ui.library.toFirstSyncBanner
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground service (`dataSync`) that keeps the process alive for long
 * uncapped library metadata syncs (ADR-0139). Started/stopped by
 * [MetadataSyncWorker] around the real sync Job — not a second sync engine.
 */
@AndroidEntryPoint
class LibrarySyncService : Service() {

    @Inject lateinit var metadataSyncWorker: MetadataSyncWorker

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var statusJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        val firstLoginBoot =
            com.lucasdss.ftpmusic.app.ui.library.FirstLoginSyncNotifier.isActive()
        promoteForeground(
            buildNotification(
                if (firstLoginBoot) {
                    getString(R.string.sync_banner_notif_title)
                } else {
                    getString(R.string.library_sync_notif_title)
                },
                if (firstLoginBoot) {
                    getString(R.string.sync_banner_notif_working)
                } else {
                    getString(R.string.library_sync_notif_body)
                },
                null,
            ),
        )
        statusJob = scope.launch {
            metadataSyncWorker.status.collectLatest { status ->
                val firstLogin =
                    com.lucasdss.ftpmusic.app.ui.library.FirstLoginSyncNotifier.isActive()
                val title = if (firstLogin) {
                    getString(R.string.sync_banner_notif_title)
                } else {
                    getString(R.string.library_sync_notif_title)
                }
                val body = progressBody(status, firstLogin)
                val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(title, body, status))
                if (!status.isRunning &&
                    (status.phase == "complete" || status.phase == "error" || status.phase == "idle")
                ) {
                    stopSelfSafely()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopSelfSafely()

            else -> {
                val firstLogin =
                    com.lucasdss.ftpmusic.app.ui.library.FirstLoginSyncNotifier.isActive()
                promoteForeground(
                    buildNotification(
                        if (firstLogin) {
                            getString(R.string.sync_banner_notif_title)
                        } else {
                            getString(R.string.library_sync_notif_title)
                        },
                        if (firstLogin) {
                            getString(R.string.sync_banner_notif_working)
                        } else {
                            getString(R.string.library_sync_notif_body)
                        },
                        null,
                    ),
                )
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15+ `dataSync` 6-hour timeout — cancel the in-flight sync Job
     * (ADR-0139) then tear down FGS so mid-write work does not continue orphaned.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "onTimeout startId=$startId fgsType=$fgsType — cancelling sync + stopping")
        DiagnosticLog.w(TAG, "onTimeout startId=$startId fgsType=$fgsType")
        try {
            metadataSyncWorker.stop()
        } catch (e: Exception) {
            Log.w(TAG, "onTimeout stop worker: ${e.message}")
        }
        stopSelfSafely()
    }

    override fun onDestroy() {
        statusJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun stopSelfSafely() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun promoteForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed: ${e.message}")
            DiagnosticLog.w(TAG, "startForeground failed: ${e.message}")
        }
    }

    private fun progressBody(status: SyncStatus, firstLogin: Boolean): String {
        val mapped = status.toFirstSyncBanner(active = true)
        if (mapped is FirstSyncBannerState.Running) {
            return when (val subtitle = mapped.toDisplay().subtitle) {
                FirstSyncRunningSubtitle.Working ->
                    if (firstLogin) {
                        getString(R.string.sync_banner_notif_working)
                    } else {
                        getString(R.string.library_sync_notif_body)
                    }
                is FirstSyncRunningSubtitle.AlbumsSoFar ->
                    getString(R.string.sync_banner_notif_albums, subtitle.count)
                is FirstSyncRunningSubtitle.AlbumsOfTotal ->
                    getString(R.string.sync_banner_notif_progress, subtitle.current, subtitle.total)
                is FirstSyncRunningSubtitle.TrackDrain ->
                    getString(R.string.sync_banner_notif_track_drain, subtitle.current, subtitle.total)
                is FirstSyncRunningSubtitle.TracksSoFar ->
                    getString(R.string.sync_banner_notif_tracks, subtitle.count)
                is FirstSyncRunningSubtitle.Phase ->
                    getString(R.string.sync_banner_notif_phase, subtitle.phase)
            }
        }
        if (status.phase.isNotBlank() && status.phase != "idle") {
            return getString(R.string.library_sync_notif_phase, status.phase)
        }
        return if (firstLogin) {
            getString(R.string.sync_banner_notif_working)
        } else {
            getString(R.string.library_sync_notif_body)
        }
    }

    private fun buildNotification(
        title: String,
        body: String,
        status: SyncStatus?,
    ): Notification {
        val launch = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this,
            0,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(pending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        val running = status?.takeIf { it.isRunning }?.toFirstSyncBanner(active = true)
            as? FirstSyncBannerState.Running
        val display = running?.toDisplay()
        when {
            display?.barFraction != null -> {
                when (val subtitle = display.subtitle) {
                    is FirstSyncRunningSubtitle.AlbumsOfTotal ->
                        builder.setProgress(subtitle.total, subtitle.current, false)
                    is FirstSyncRunningSubtitle.TrackDrain ->
                        builder.setProgress(subtitle.total, subtitle.current, false)
                    else -> {
                        val pct = (display.barFraction * 100).toInt().coerceIn(0, 100)
                        builder.setProgress(100, pct, false)
                    }
                }
            }
            status?.isRunning == true -> builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    companion object {
        private const val TAG = "ftpmusic-library-sync"
        const val CHANNEL_ID = "library_sync"
        const val NOTIFICATION_ID = 7102
        const val ACTION_START = "com.lucasdss.ftpmusic.app.action.LIBRARY_SYNC_START"
        const val ACTION_STOP = "com.lucasdss.ftpmusic.app.action.LIBRARY_SYNC_STOP"

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.library_sync_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.library_sync_channel_desc)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        fun start(context: Context) {
            ensureChannel(context)
            val intent = Intent(context, LibrarySyncService::class.java).apply {
                action = ACTION_START
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                DiagnosticLog.d(TAG, "startForegroundService OK")
            } catch (e: Exception) {
                val fgsBlocked = Build.VERSION.SDK_INT >= 31 &&
                    e.javaClass.name.endsWith("ForegroundServiceStartNotAllowedException")
                Log.w(TAG, "startForegroundService failed fgsBlocked=$fgsBlocked: ${e.message}")
                DiagnosticLog.w(
                    TAG,
                    "startForegroundService failed fgsBlocked=$fgsBlocked: ${e.message}",
                )
                // Fall back: sync continues in-process without FGS when OS blocks it.
            }
        }

        /** Prefer [Context.stopService] — never startService just to tear down. */
        fun stop(context: Context) {
            try {
                val stopped = context.stopService(Intent(context, LibrarySyncService::class.java))
                DiagnosticLog.d(TAG, "stopService stopped=$stopped")
            } catch (e: Exception) {
                Log.w(TAG, "stopService failed: ${e.message}")
            }
        }
    }
}
