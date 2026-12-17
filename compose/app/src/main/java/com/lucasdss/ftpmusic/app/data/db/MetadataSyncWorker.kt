package com.lucasdss.ftpmusic.app.data.db

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog
import com.lucasdss.ftpmusic.app.data.model.Album
import com.lucasdss.ftpmusic.app.data.model.Artist
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import com.lucasdss.ftpmusic.app.di.SubsonicCredentials
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SyncStatus(
    val albums: Int = 0,
    val albumsTotal: Int = 0,
    val artists: Int = 0,
    val artistsTotal: Int = 0,
    val albumTracksProgress: Int = 0,
    val albumTracksProgressTotal: Int = 0,
    val genres: Int = 0,
    val genresTotal: Int = 0,
    val trackCount: Int = 0,
    // Daily Mix generation (runs after sync)
    val dailyMixProgress: Int = 0,
    val dailyMixTotal: Int = 0,
    val phase: String = "",
    val isRunning: Boolean = false,
    val elapsedMs: Long = 0L,
    /** Monotonic per sync job; SyncingScreen exit must match this run. */
    val runId: Long = 0L,
    /** True only when track drain finished (not soft-stopped). Set atomically with phase=complete. */
    val drainComplete: Boolean = false,
) {
    /** Per-row progress row for the six-row SyncingScreen layout. */
    data class Row(
        val label: String,
        val icon: String, // "✓" "⟳" "◦" ""
        val progress: Int, // current count
        val total: Int, // total (0 = no denominator, show as plain counter)
        val showProgress: Boolean = false, // true = show progress bar under label
    )

    fun toRows(): List<Row> {
        val albumsDone = albums >= albumsTotal && albumsTotal > 0
        val albumTracksDone = albumTracksProgress >= albumTracksProgressTotal && albumTracksProgressTotal > 0
        val artistsDone = artists >= artistsTotal && artistsTotal > 0
        val genresDone = genres >= genresTotal && genresTotal > 0
        val dailyMixDone = dailyMixProgress >= dailyMixTotal && dailyMixTotal > 0

        return listOf(
            Row(
                "Albums",
                icon(albumsDone, isRunning && phase == "albums"),
                albums,
                albumsTotal,
                showProgress =
                    isRunning && phase == "albums",
            ),
            Row(
                "  Album tracks",
                icon(albumTracksDone, isRunning && phase == "tracks"),
                albumTracksProgress,
                albumTracksProgressTotal,
                showProgress =
                    isRunning && phase == "tracks",
            ),
            Row(
                "Artists",
                icon(artistsDone, isRunning && phase == "artists"),
                artists,
                artistsTotal,
                showProgress =
                    isRunning && phase == "artists",
            ),
            Row(
                "Genres",
                icon(genresDone, isRunning && phase == "genres"),
                genres,
                genresTotal,
                showProgress =
                    isRunning && phase == "genres",
            ),
            Row(
                "Tracks",
                if (isRunning &&
                    phase == "tracks"
                ) {
                    "⟳"
                } else if (!isRunning &&
                    trackCount > 0
                ) {
                    "✓"
                } else {
                    "◦"
                },
                trackCount,
                0,
                showProgress = false,
            ),
            Row(
                "Daily Mix",
                icon(dailyMixDone, isRunning && phase == "dailyMix"),
                dailyMixProgress,
                dailyMixTotal,
                showProgress =
                    isRunning && phase == "dailyMix",
            ),
        )
    }

    companion object {
        private fun icon(done: Boolean, inProgress: Boolean) = when {
            done -> "✓"
            inProgress -> "⟳"
            else -> "◦"
        }
    }
}

/**
 * Background worker that fetches and caches library metadata (albums, artists)
 * for offline availability and fast startup. Runs on app start and periodically.
 *
 * Mirrors Substreamer's SyncWorker pattern — caches metadata locally so the
 * library is available without a live API call.
 */
class MetadataSyncWorker(
    private val context: Context,
    private val api: SubsonicApi,
    private val authHelper: SubsonicAuthHelper,
    private val metadataDao: CachedMetadataDao,
    private val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao,
    private val genreMixDao: GenreMixDao,
    private val coverArtFallback: com.lucasdss.ftpmusic.app.data.cache.CoverArtFallbackService,
    private val offlineModeManager: com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager,
    private val dailyMixRepository: com.lucasdss.ftpmusic.app.data.repository.DailyMixRepository,
    private val searchIndexRebuilder: com.lucasdss.ftpmusic.app.data.search.SearchIndexRebuilder? = null,
    private val metadataEnrichRunner: MetadataEnrichRunner? = null,
    private val desiredRepository: com.lucasdss.ftpmusic.app.data.repository.DesiredRepository,
    private val syncSkipAlbumDao: SyncSkipAlbumDao? = null,
    private val playlistRepository: com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository? = null,
    private val listenEventDao: ListenEventDao? = null,
    private val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage? = null,
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) {
    companion object {
        private const val TAG = "ftpmusic-metasync"
        private const val PAGE_SIZE = 500
        /** Cap synthetic Profile events per track on first-setup seed (ADR-0166). */
        internal const val SEED_EVENT_CAP = 100

        /** SharedPreferences file name for sync stats/versions. */
        const val PREFS_NAME = "ftpmusic_sync"

        const val PREF_LAST_DELTA_SYNC_MS = "last_delta_sync_ms"
        const val PREF_LAST_FULL_SYNC_MS = "last_full_sync_ms"
        const val PREF_LAST_METADATA_SYNC_MS = "last_metadata_sync_ms"
        const val PREF_METADATA_SYNC_DURATION_MS = "metadata_sync_duration_ms"

        /** Last completed sync mode: "FULL" or "DELTA". */
        const val PREF_LAST_SYNC_MODE = "last_sync_mode"

        /** Why the last syncNowAsync returned null / skipped (empty when ran). */
        const val PREF_LAST_SYNC_SKIP_REASON = "last_sync_skip_reason"

        /** Last WorkManager SyncScheduleWorker attempt (diagnostics / ADR-0109 amend). */
        const val PREF_LAST_WM_ATTEMPT_MS = "last_wm_attempt_ms"
        const val PREF_LAST_WM_SKIP_REASON = "last_wm_skip_reason"

        /**
         * N5 (2026-11-01): display-only freshness. The cadence stamps above only
         * advance on a full track drain (ADR-0068), so a soft-stopped DELTA that
         * refreshed the corpus still reads as "never synced" in the header.
         */
        const val PREF_LAST_SYNC_ATTEMPT_MS = "last_sync_attempt_ms"
        const val PREF_LAST_SYNC_OUTCOME = "last_sync_outcome"
        const val PREF_SOFT_STOP_STREAK = "soft_stop_streak"
        const val PREF_LAST_DRAIN_COMPLETE_MS = "last_drain_complete_ms"

        const val SYNC_OUTCOME_COMPLETE = "complete"
        const val SYNC_OUTCOME_SOFT_STOPPED = "soft-stopped"
        const val SYNC_OUTCOME_ERROR = "error"

        const val PREF_HOME_RECENT_IDS = HomeRecentCache.PREF_HOME_RECENT_IDS
        const val PREF_HOME_RECENT_FETCHED_MS = HomeRecentCache.PREF_HOME_RECENT_FETCHED_MS

        /** Auto FULL catalog heal cadence (ADR-0045). */
        const val FULL_SYNC_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000

        /**
         * Bump when cached album tracks must be re-fetched.
         * v3: existing libraries predate OpenSubsonic `rg_*` on `tracks`.
         */
        private const val METADATA_VERSION = 3

        /** Minimum cooldown between auto-triggered sync starts (prevents rapid re-syncs). */
        private const val MIN_SYNC_COOLDOWN_MS = 5 * 60 * 1000L // 5 minutes

        /** Rate-limit spacing between per-genre `getSongsByGenre` calls. */
        private const val GENRE_FETCH_DELAY_MS = 200L

        /** Songs fetched per genre for Daily Mix + search corpus warm. */
        private const val GENRE_SONG_FETCH_COUNT = 200

        /** Top genres by song_count always warmed for local search (beyond mix picks). */
        private const val SEARCH_INDEX_WARM_GENRE_COUNT = 100

        /**
         * Parse Subsonic/Navidrome playDate (ISO-8601 or epoch ms/sec) to epoch ms.
         * Returns null when absent or unparseable.
         */
        @VisibleForTesting
        internal fun parsePlayDateMs(raw: Any?): Long? {
            when (raw) {
                null -> return null
                is Number -> {
                    val n = raw.toLong()
                    // Heuristic: seconds vs millis
                    return if (n in 1..9_999_999_999L) n * 1000L else n.takeIf { it > 0L }
                }
                is String -> {
                    val trimmed = raw.trim()
                    if (trimmed.isEmpty()) return null
                    trimmed.toLongOrNull()?.let { n ->
                        return if (n in 1..9_999_999_999L) n * 1000L else n.takeIf { it > 0L }
                    }
                    return try {
                        java.time.Instant.parse(trimmed).toEpochMilli()
                    } catch (_: Exception) {
                        try {
                            java.time.OffsetDateTime.parse(trimmed).toInstant().toEpochMilli()
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
                else -> return null
            }
        }

        /** getRandomSongs size per round (Subsonic max commonly 500). */
        private const val ORPHAN_RANDOM_SONG_SIZE = 500

        /** Safety ceiling so random densify cannot loop forever on a huge catalog. */
        private const val ORPHAN_RANDOM_ROUNDS_MAX = 50

        /**
         * Safety ceiling for album-list pagination (500 × 10k = 5M albums).
         * Guards against servers that ignore `offset` and never return a short page.
         */
        private const val ALBUM_LIST_MAX_PAGES = 10_000

        /**
         * Soft-stop track drain after this many consecutive getAlbum nulls in one run.
         * Does **not** set phase=error — remaining albums wait for the next sync.
         */
        private const val TRACK_CONSECUTIVE_FAIL_SOFT_STOP = 8

        /**
         * Choose periodic sync mode from watermark.
         * Never synced full (or older than 7d) → FULL; else DELTA.
         */
        fun resolvePeriodicMode(lastFullSyncMs: Long, nowMs: Long = System.currentTimeMillis()): LibrarySyncMode {
            if (lastFullSyncMs <= 0L) return LibrarySyncMode.FULL
            if (nowMs - lastFullSyncMs >= FULL_SYNC_INTERVAL_MS) return LibrarySyncMode.FULL
            return LibrarySyncMode.DELTA
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private var syncJob: Job? = null
    private val syncJobs = mutableSetOf<Job>()
    private val isSyncing = AtomicBoolean(false)
    private val trackLimiter = AdaptiveSyncLimiter()
    private val nextRunId = AtomicLong(1L)

    /** Accumulates Subsonic playCount/playDate during a sync for first-setup seed. */
    private val pendingServerPlayStats =
        java.util.concurrent.ConcurrentHashMap<String, ServerPlayStats>()

    @Volatile private var lastSyncFinishMs: Long = 0L

    /**
     * N4: what the track drain actually did. `syncAlbumTracks` returns only a
     * Boolean, so the export could not tell a complete drain from a soft-stop
     * that deferred albums (and printed "complete" either way).
     */
    private data class TrackDrainReport(
        val complete: Boolean = true,
        val failed: Int = 0,
        val pending: Int = 0,
        val fetchedTracks: Int = 0,
        val softStopStreak: Int = 0,
        val firstFailedAlbumId: String? = null,
        val lastFailReason: String? = null,
    )

    @Volatile private var lastTrackDrain = TrackDrainReport()

    /** Album IDs whose metadata (songCount/duration) changed since last sync —
     *  their tracks are re-fetched during the tracks phase (incremental staleness). */
    private val changedAlbumIds = mutableSetOf<String>()

    /** Observable sync status — SyncingScreen observes for progress display */
    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    /**
     * In-memory revision bumped only by [writeHomeRecentSnapshot] (not touch).
     * LibraryViewModel collects to repaint Home Recently Added after sync warm
     * while process is alive (ADR-0109 amend). Resets on process death.
     */
    private val _homeRecentRevision = MutableStateFlow(0L)
    val homeRecentRevision: StateFlow<Long> = _homeRecentRevision.asStateFlow()

    fun start(initialDelayMs: Long = 2000L) {
        // Empty catalog: Home owns first-login FULL sync (ambient banner). Soft-stop /
        // incomplete drain with cached albums heals here so returning users stay on Home.
        syncJob = scope.launch {
            delay(initialDelayMs)
            if (SubsonicCredentials.username.isEmpty()) return@launch
            if (!hasMetadata()) {
                android.util.Log.d(TAG, "start(): empty library — Home owns first sync")
                DiagnosticLog.d(TAG, "start skip — empty library")
                return@launch
            }
            if (!isDrainIncomplete()) {
                android.util.Log.d(TAG, "start(): drain complete — no auto sync")
                return@launch
            }
            android.util.Log.d(TAG, "start(): incomplete drain with metadata — background FULL")
            DiagnosticLog.d(TAG, "start background heal mode=FULL reason=drain_incomplete")
            // Bypass cooldown: soft-stop hangover must not wait out a prior finish stamp.
            // CAS inside syncNowAsync collapses races with SyncHealthGuard / WM.
            syncNowAsync(
                mode = LibrarySyncMode.FULL,
                bypassCooldown = true,
            )
        }
    }

    /** Prefs-backed incomplete-drain check (SplashRouter + start). */
    fun isDrainIncomplete(): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return LibraryDrainState.isDrainIncomplete(
            prefs.getLong(PREF_LAST_DRAIN_COMPLETE_MS, 0L),
            prefs.getString(PREF_LAST_SYNC_OUTCOME, ""),
        )
    }

    /** True when cached library metadata already exists. */
    suspend fun hasMetadata(): Boolean = metadataDao.albumCount() > 0

    fun lastFullSyncMs(): Long = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getLong(PREF_LAST_FULL_SYNC_MS, 0L)

    fun lastDeltaSyncMs(): Long = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getLong(PREF_LAST_DELTA_SYNC_MS, 0L)

    /** Last soft-skip reason written by [recordSkipReason] (empty when sync ran). */
    fun lastSkipReason(): String = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(PREF_LAST_SYNC_SKIP_REASON, "") ?: ""

    private fun recordSkipReason(reason: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(PREF_LAST_SYNC_SKIP_REASON, reason)
            .apply()
    }

    private fun clearSkipReason() {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(PREF_LAST_SYNC_SKIP_REASON, "")
            .apply()
    }

    fun stop() {
        syncJob?.cancel()
        syncJobs.toList().forEach { it.cancel() }
    }

    /** Kick off a sync. No-ops if already in progress (atomic CAS guard).
     *  @param forceTrackResync re-fetch tracks for ALL albums (Resync Library button)
     *  @param mode DELTA (newest upsert) or FULL (alphabetical replace)
     *  @return true if sync started, false if another sync is already running */
    fun syncNow(
        forceTrackResync: Boolean = false,
        mode: LibrarySyncMode = if (forceTrackResync) LibrarySyncMode.FULL else LibrarySyncMode.DELTA,
        allowCellularOverride: Boolean = false,
    ): Boolean = syncNowAsync(forceTrackResync, mode, allowCellularOverride) != null

    /** Launch the sync. Returns a Job. */
    @VisibleForTesting
    internal fun syncNowAsync(
        forceTrackResync: Boolean = false,
        mode: LibrarySyncMode = if (forceTrackResync) LibrarySyncMode.FULL else LibrarySyncMode.DELTA,
        allowCellularOverride: Boolean = false,
        bypassCooldown: Boolean = false,
    ): kotlinx.coroutines.Job? {
        // Software offline mode: metadata is already cached locally — nothing to
        // fetch, and the local-first contract forbids the network call.
        if (offlineModeManager.isOfflineEnabled()) {
            android.util.Log.d(TAG, "Skipping sync — offline mode enabled")
            DiagnosticLog.d(TAG, "skip sync — offline")
            recordSkipReason("offline")
            return null
        }
        // Reachability gate — avoid burning retries when server is marked down.
        if (!com.lucasdss.ftpmusic.app.di.ReachabilityStateHolder.isReachable.value) {
            android.util.Log.d(TAG, "Skipping sync — server unreachable")
            DiagnosticLog.d(TAG, "skip sync — unreachable")
            recordSkipReason("unreachable")
            return null
        }
        // ADR-0105: cellular local-only or Wi-Fi-only sync (override bypasses Wi-Fi-only only).
        val effectiveCellularOverride =
            allowCellularOverride ||
                com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState.consumeCellularSyncOverride()
        if (com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState.shouldSkipMetadataSync(effectiveCellularOverride)) {
            android.util.Log.d(TAG, "Skipping sync — cellular network policy")
            DiagnosticLog.d(TAG, "skip sync — cellular policy override=$effectiveCellularOverride")
            recordSkipReason("cellular_policy")
            return null
        }
        // Cooldown: skip auto-triggered syncs if the last sync finished recently.
        // Force resyncs and SyncingScreen-owned runs bypass the cooldown.
        if (!forceTrackResync && !bypassCooldown) {
            val elapsed = System.currentTimeMillis() - lastSyncFinishMs
            if (lastSyncFinishMs > 0L && elapsed < MIN_SYNC_COOLDOWN_MS) {
                android.util.Log.d(TAG, "Skipping sync — cooldown active (${elapsed}ms < ${MIN_SYNC_COOLDOWN_MS}ms)")
                DiagnosticLog.d(TAG, "skip sync — cooldown")
                recordSkipReason("cooldown")
                return null
            }
        }
        if (!isSyncing.compareAndSet(false, true)) {
            recordSkipReason("already_running")
            return null
        }
        clearSkipReason()
        val resolvedMode = if (forceTrackResync) LibrarySyncMode.FULL else mode
        val cellularOverride = effectiveCellularOverride
        val job = scope.launch syncJob@{
            syncJobs.add(coroutineContext[kotlinx.coroutines.Job]!!)
            val startMs = System.currentTimeMillis()
            // N5: attempt stamp is independent of the ADR-0068 cadence stamps.
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putLong(PREF_LAST_SYNC_ATTEMPT_MS, startMs)
                .apply()
            trackLimiter.reset()
            // ADR-0139: long uncapped syncs need a dataSync FGS while the process is alive.
            com.lucasdss.ftpmusic.app.data.sync.LibrarySyncService.start(context)
            // Emit initial status with all rows visible, totals set to what we know.
            // runId bumps here atomically with isRunning so SyncingScreen can latch this run.
            val runId = nextRunId.getAndIncrement()
            _status.value = SyncStatus(
                albumsTotal = 1,
                artistsTotal = 1,
                genresTotal = 1,
                albumTracksProgressTotal = 1,
                phase = "albums",
                isRunning = true,
                elapsedMs = 0L,
                runId = runId,
                drainComplete = false,
            )
            fun abortIfCellularPolicyViolated(): Boolean {
                if (!com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState.shouldSkipMetadataSync(cellularOverride)) {
                    return false
                }
                Log.w(TAG, "Aborting sync — cellular policy mid-run")
                DiagnosticLog.d(TAG, "abort sync — cellular policy")
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putString(PREF_LAST_SYNC_OUTCOME, SYNC_OUTCOME_ERROR)
                    .apply()
                _status.value = _status.value.copy(
                    phase = "error",
                    isRunning = false,
                    elapsedMs = System.currentTimeMillis() - startMs,
                    drainComplete = false,
                )
                return true
            }
            var catalogMutated = false
            var cancelledWithoutCooldown = false
            try {
                Log.d(TAG, "Starting metadata sync… mode=$resolvedMode forceTrackResync=$forceTrackResync")
                DiagnosticLog.d(TAG, "sync start mode=$resolvedMode force=$forceTrackResync")
                syncAlbums(resolvedMode) { catalogMutated = true }
                if (abortIfCellularPolicyViolated()) return@syncJob
                val albumCount = metadataDao.albumCount()
                DiagnosticLog.d(TAG, "phase=albums albums=$albumCount mode=$resolvedMode")
                _status.value = _status.value.copy(
                    albums = albumCount,
                    albumsTotal = albumCount,
                    phase = "artists",
                    elapsedMs = System.currentTimeMillis() - startMs,
                )

                syncArtists()
                if (abortIfCellularPolicyViolated()) return@syncJob
                val artistCount = metadataDao.artistCount()
                DiagnosticLog.d(TAG, "phase=artists artists=$artistCount")
                _status.value = _status.value.copy(
                    artists = artistCount,
                    artistsTotal = artistCount,
                    phase = "genres",
                    elapsedMs = System.currentTimeMillis() - startMs,
                )

                syncGenres()
                if (abortIfCellularPolicyViolated()) return@syncJob
                val genreCount = genreMixDao.getTopGenres().size
                DiagnosticLog.d(TAG, "phase=genres genres=$genreCount")
                _status.value = _status.value.copy(
                    genres = genreCount,
                    genresTotal = genreCount,
                    phase = "orphans",
                    elapsedMs = System.currentTimeMillis() - startMs,
                )

                // ADR-0085: densify album-less / deep-genre songs into `tracks`.
                syncOrphanSongs(force = forceTrackResync, mode = resolvedMode)
                if (abortIfCellularPolicyViolated()) return@syncJob
                DiagnosticLog.d(TAG, "phase=orphans")

                // Sync stars and ratings from server (mirror Navidrome favorites)
                syncStarredAndRatings()
                if (abortIfCellularPolicyViolated()) return@syncJob
                DiagnosticLog.d(TAG, "phase=stars")
                Log.d(TAG, "Starred/ratings sync complete")

                // False when soft-stopped mid-drain — ADR-0068: do not advance
                // FULL/DELTA cadence watermarks (incomplete track corpus).
                // FULL re-arms exhausted skip rows so server-side repairs can heal
                // without requiring the Resync button.
                val tracksDrainComplete = syncAlbumTracks(
                    force = forceTrackResync,
                    retryExhausted = resolvedMode == LibrarySyncMode.FULL,
                )
                val drain = lastTrackDrain
                if (abortIfCellularPolicyViolated()) return@syncJob
                // Recompute artist album counts AFTER tracks are cached so
                // track-artist attribution is included (Navidrome attributes
                // some albums to "Original Soundtrack" while their tracks are
                // by the real artist). Without this ordering, artists like
                // Aerosmith/2Cellos would show album_count=0. Mirrors the
                // artist detail page's merged queries (by id, by name, by
                // track artist).
                try {
                    metadataDao.updateArtistAlbumCounts()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
                // First-run Custom Daily Mix seeding: materialize the top-20
                // genres as default mixes ONCE (marker in custom_mix_state).
                // Runs AFTER tracks are cached and BEFORE the Daily Mix phase.
                try {
                    dailyMixRepository.seedIfNeeded()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
                // Always merge cached album/genre songs into `tracks` so search
                // finds singles + never-played catalog rows (ADR 0078 / phase-2).
                try {
                    trackDao.populateAllTrackGenres()
                    trackDao.populateGenresFromCachedGenreSongs()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "populate tracks for search index: ${e.message}")
                }
                // ADR-0108: FULL heals search corpus; DELTA stays upsert-only densify.
                if (resolvedMode == LibrarySyncMode.FULL) {
                    try {
                        val pruned = trackDao.reconcileSearchCorpusAgainstCatalog()
                        if (pruned > 0) {
                            Log.d(TAG, "FULL corpus reconcile removed $pruned stale tracks")
                            DiagnosticLog.d(TAG, "corpus reconcile pruned=$pruned")
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "corpus reconcile: ${e.message}")
                    }
                }
                // Search corpus = densified `tracks` (ADR-0085), not only album-tracks.
                val finalTrackCount = try {
                    trackDao.trackCountAll()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    metadataDao.cachedTrackCount()
                }
                // N6: `tracks=` was trackCountAll() — the corpus, not this run.
                // In the export it read as "fetched 30 674 tracks in 94 s".
                DiagnosticLog.d(
                    TAG,
                    "phase=tracks fetched=${drain.fetchedTracks} corpus=$finalTrackCount",
                )
                // Phase-4: FTS rebuild after populate (enrich is async — ADR-0085)
                try {
                    searchIndexRebuilder?.rebuildAll()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "FTS rebuild: ${e.message}")
                }
                // ADR-0139 / 1A: refresh already-imported playlists before async enrich.
                try {
                    _status.value = _status.value.copy(phase = "playlists")
                    playlistRepository?.refreshImportedPlaylists()
                    DiagnosticLog.d(TAG, "phase=playlists")
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "playlist inbound refresh: ${e.message}")
                }
                if (abortIfCellularPolicyViolated()) return@syncJob
                // Defer MB/Last.fm/getArtistInfo2 — do not block sync UI / watermarks.
                try {
                    metadataEnrichRunner?.enqueue()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "enrich enqueue: ${e.message}")
                }
                // ADR-0129: mark Desired rows that now exist in library (keep rows).
                try {
                    desiredRepository.reconcileAgainstLibrary()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "desired reconcile: ${e.message}")
                }
                // ADR-0171: promote external-import pending rows into playlists.
                try {
                    playlistRepository?.reconcilePendingEntries()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "playlist pending reconcile: ${e.message}")
                }
                // ADR-0166: first-setup listen seed from Subsonic aggregates.
                if (resolvedMode == LibrarySyncMode.FULL) {
                    try {
                        seedListenHistoryIfNeeded(fullDrainComplete = tracksDrainComplete)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "listen history seed: ${e.message}")
                    }
                } else {
                    pendingServerPlayStats.clear()
                }
                val current = _status.value
                // ADR-0068: watermarks only on full track-drain success.
                // Soft-stop keeps phase != error (ADR-0139) but must not advance
                // last_full/delta cadence or weekly heal is skipped.
                if (current.phase != "error") {
                    // drainComplete set atomically with phase=complete (exit gate SoT).
                    _status.value = current.copy(
                        albums = albumCount, albumsTotal = albumCount,
                        artists = artistCount, artistsTotal = artistCount,
                        trackCount = finalTrackCount,
                        genres = genreCount, genresTotal = genreCount,
                        phase = "complete", isRunning = false,
                        elapsedMs = System.currentTimeMillis() - startMs,
                        drainComplete = tracksDrainComplete,
                        runId = current.runId,
                    )
                    val durationMs = System.currentTimeMillis() - startMs
                    val now = System.currentTimeMillis()
                    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val priorStreak = prefs.getInt(PREF_SOFT_STOP_STREAK, 0)
                    val editor = prefs.edit()
                        .putLong(PREF_LAST_METADATA_SYNC_MS, now)
                        .putLong(PREF_METADATA_SYNC_DURATION_MS, durationMs)
                        .putString(PREF_LAST_SYNC_MODE, resolvedMode.name)
                        .putString(PREF_LAST_SYNC_SKIP_REASON, "")
                        .putString(
                            PREF_LAST_SYNC_OUTCOME,
                            if (tracksDrainComplete) {
                                SYNC_OUTCOME_COMPLETE
                            } else {
                                SYNC_OUTCOME_SOFT_STOPPED
                            },
                        )
                        .putInt(
                            PREF_SOFT_STOP_STREAK,
                            if (tracksDrainComplete) 0 else priorStreak + 1,
                        )
                    if (tracksDrainComplete) {
                        // Schema refetch ledger + cadence only on full drain —
                        // soft-stop must not clear METADATA_VERSION force-resync.
                        editor.putInt("metadata_version", METADATA_VERSION)
                        editor.putLong(PREF_LAST_DRAIN_COMPLETE_MS, now)
                        if (resolvedMode == LibrarySyncMode.FULL) {
                            editor.putLong(PREF_LAST_FULL_SYNC_MS, now)
                        } else {
                            editor.putLong(PREF_LAST_DELTA_SYNC_MS, now)
                        }
                    } else {
                        Log.w(
                            TAG,
                            "Soft-stopped track drain — skipping cadence watermark " +
                                "and metadata_version stamp (mode=$resolvedMode)",
                        )
                        DiagnosticLog.d(
                            TAG,
                            "sync watermark skip cadence=true metadataVersion=true reason=soft-stop",
                        )
                    }
                    editor.apply()
                }
            } catch (e: CancellationException) {
                // Cancel after album replace / drain leaves a torn catalog —
                // stamp ERROR so LibraryDrainState FULL-heals and SyncingScreen
                // sees a terminal phase. Pre-mutation cancel keeps prior outcome.
                cancelledWithoutCooldown = true
                if (catalogMutated) {
                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                        .putString(PREF_LAST_SYNC_OUTCOME, SYNC_OUTCOME_ERROR)
                        .apply()
                    _status.value = _status.value.copy(
                        isRunning = false,
                        phase = "error",
                        drainComplete = false,
                        elapsedMs = System.currentTimeMillis() - startMs,
                    )
                } else {
                    _status.value = _status.value.copy(
                        isRunning = false,
                        drainComplete = false,
                        elapsedMs = System.currentTimeMillis() - startMs,
                    )
                }
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Metadata sync failed: ${e.message}")
                val jsonParse = generateSequence(e as Throwable?) { it?.cause }
                    .filterNotNull()
                    .any {
                        it is com.google.gson.JsonSyntaxException ||
                            it is com.google.gson.stream.MalformedJsonException ||
                            (it.message?.contains("MalformedJson", ignoreCase = true) == true)
                    }
                if (jsonParse) {
                    DiagnosticLog.e(
                        TAG,
                        "sync failed json-parse: ${e.message} (see ftpmusic-http non-json rest body)",
                        e,
                    )
                } else {
                    DiagnosticLog.e(TAG, "sync failed: ${e.message}", e)
                }
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putString(PREF_LAST_SYNC_OUTCOME, SYNC_OUTCOME_ERROR)
                    .apply()
                _status.value = _status.value.copy(
                    isRunning = false,
                    phase = "error",
                    elapsedMs = System.currentTimeMillis() - startMs,
                    drainComplete = false,
                )
            } finally {
                // Cancel must not start the 5-minute cooldown — user/timeout
                // should be able to FULL-heal immediately.
                if (!cancelledWithoutCooldown) {
                    lastSyncFinishMs = System.currentTimeMillis()
                }
                isSyncing.set(false)
                syncJobs.remove(coroutineContext[kotlinx.coroutines.Job]!!)
                com.lucasdss.ftpmusic.app.data.sync.LibrarySyncService.stop(context)
                val phase = _status.value.phase
                val drain = lastTrackDrain
                DiagnosticLog.d(
                    TAG,
                    "sync end phase=$phase drain=${if (drain.complete) "complete" else "soft-stopped"} " +
                        "drainFailed=${drain.failed} drainAttempted=${drain.pending} " +
                        "elapsed=${System.currentTimeMillis() - startMs}ms " +
                        "albums=${_status.value.albums} artists=${_status.value.artists} " +
                        "tracks=${_status.value.trackCount}",
                )
            }
        }
        syncJobs.add(job)
        return job
    }

    @Suppress("ThrowsCount")
    internal suspend fun syncAlbums(
        mode: LibrarySyncMode = LibrarySyncMode.FULL,
        onCatalogMutated: (() -> Unit)? = null,
    ) {
        val username = SubsonicCredentials.username
        val password = SubsonicCredentials.password
        if (username.isEmpty() || password.isEmpty()) return

        changedAlbumIds.clear()
        val params = authHelper.buildAuthParams(username, password)

        val listType = if (mode == LibrarySyncMode.DELTA) "newest" else "alphabeticalByName"

        val allAlbums = mutableListOf<CachedAlbumEntity>()
        val seenAlbumIds = mutableSetOf<String>()
        var offset = 0
        var page = 0
        var listIncomplete = false
        // ADR-0139: walk until short page; safety max + zero-new-ids guard (offset-ignore).
        while (page < ALBUM_LIST_MAX_PAGES) {
            val response = api.getAlbumList2(
                type = listType,
                size = PAGE_SIZE,
                offset = offset,
                auth = params,
            )
            val sr = response["subsonic-response"] as? Map<*, *>
            if (sr?.get("status") as? String == "failed") {
                // Auth / API error — not a truncated walk. Fail-closed with typed error.
                val errMap = sr["error"] as? Map<*, *>
                val code = errMap?.get("code")
                val msg = authHelper.getResponseError(response)
                DiagnosticLog.e(TAG, "album list API failed: $msg")
                throw SubsonicApiException(msg, code)
            }
            val albumList = sr?.get("albumList2") as? Map<*, *>
            val albums = albumList?.get("album") as? List<*>
            if (albums.isNullOrEmpty()) break

            var newOnPage = 0
            albums.forEach { a ->
                val m = a as? Map<*, *> ?: return@forEach
                val parsed = parseAlbumMap(m) ?: return@forEach
                if (seenAlbumIds.add(parsed.id)) {
                    allAlbums.add(parsed)
                    newOnPage++
                }
            }
            page++
            // Home first-login banner: live “N albums so far” (total unknown until walk ends).
            _status.value = _status.value.copy(
                phase = "albums",
                albums = allAlbums.size,
                albumsTotal = 0,
                isRunning = true,
            )
            if (albums.size < PAGE_SIZE) break
            if (newOnPage == 0) {
                // Offset-ignoring / looping servers: partial walk must not FULL-diff-delete.
                Log.w(TAG, "Album list page=$page yielded 0 new ids — fail-closed (offset ignored?)")
                listIncomplete = true
                break
            }
            offset += PAGE_SIZE
            delay(100L) // throttle between paginated API calls
        }
        if (page >= ALBUM_LIST_MAX_PAGES) {
            Log.w(TAG, "Album list hit safety max pages=$ALBUM_LIST_MAX_PAGES — fail-closed")
            listIncomplete = true
        }

        if (listIncomplete) {
            // ADR-0068: abort whole sync so watermarks stay honest (catch → phase=error).
            // Also covers zero-new-id / max-pages stops — never replace from a truncated walk.
            Log.w(TAG, "Album list incomplete (truncated walk) — keeping cached albums")
            throw AlbumListIncompleteException()
        }

        // 1A: collapse duplicate Subsonic ids within the fetched batch.
        val uniqueAlbums = allAlbums.distinctBy { it.id }

        if (uniqueAlbums.isNotEmpty()) {
            // Incremental staleness detection: albums whose metadata
            // changed on the server need their tracks re-fetched.
            changedAlbumIds.clear()
            try {
                val cached = metadataDao.getAllAlbums().associateBy { it.id }
                val coverArtsToInvalidate = linkedSetOf<String>()
                for (album in uniqueAlbums) {
                    val old = cached[album.id] ?: continue // new album — uncached path handles it
                    val metaChanged = old.songCount != album.songCount || old.duration != album.duration ||
                        old.name != album.name || old.artist != album.artist ||
                        old.year != album.year || old.genre != album.genre ||
                        old.coverArt != album.coverArt
                    if (metaChanged) {
                        changedAlbumIds.add(album.id)
                        // Cover id changed → drop old slot; any meta churn → revalidate current id
                        // (same-id byte upgrades when other fields moved). ADR-0090.
                        if (old.coverArt != null && old.coverArt != album.coverArt) {
                            coverArtsToInvalidate.add(old.coverArt)
                        }
                        album.coverArt?.let { coverArtsToInvalidate.add(it) }
                    }
                }
                if (coverArtsToInvalidate.isNotEmpty()) {
                    try {
                        coverArtFallback.invalidateNavidromeArts(coverArtsToInvalidate)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Cover art invalidate failed: ${e.message}")
                    }
                }
                if (changedAlbumIds.isNotEmpty()) {
                    Log.d(TAG, "Detected ${changedAlbumIds.size} albums with changed metadata")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Change detection failed: ${e.message}")
            }
        }
        if (uniqueAlbums.isEmpty() && metadataDao.albumCount() > 0) {
            // A failed/partial page must never wipe the cached library or the
            // cover-art cache. Keep what we have; the next sync retries.
            Log.w(TAG, "Album sync returned no rows for a populated library — keeping cached albums")
            return
        }

        if (mode == LibrarySyncMode.DELTA) {
            // Upsert only — do not wipe albums outside the newest window.
            // Preserve enrich columns (notes/MBID) — ADR-0085.
            if (uniqueAlbums.isNotEmpty()) {
                metadataDao.upsertAlbumsPreserveEnrich(uniqueAlbums)
                onCatalogMutated?.invoke()
                try {
                    metadataDao.insertNewAlbumsToLedger()
                    metadataDao.refreshAlbumLedgerMetadata()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Album ledger upsert failed: ${e.message}")
                }
            }
            Log.d(TAG, "DELTA upserted ${uniqueAlbums.size} newest albums")
        } else {
            // Diff-replace — delete missing ids, upsert-preserve enrich (ADR-0085).
            // Empty list with empty cache is a legitimate no-op.
            metadataDao.replaceAlbumsDiffPreserveEnrich(uniqueAlbums)
            onCatalogMutated?.invoke()
            // Repopulate the albums ledger (favorites table) — ON CONFLICT DO
            // UPDATE preserves starred_at/user_rating/is_disliked/disliked_at across wipes.
            try {
                metadataDao.syncAlbumLedger()
                metadataDao.pruneAlbumLedger()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Album ledger sync failed: ${e.message}")
            }
            // Clean up tracks for albums deleted from the server
            try {
                val orphans = metadataDao.deleteOrphanedAlbumTracks()
                if (orphans > 0) Log.d(TAG, "Removed $orphans orphaned album tracks")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
            // Clean up orphaned navidrome cover art files for deleted albums
            try {
                coverArtFallback.cleanOrphanedNavidromeArt(uniqueAlbums.mapNotNull { it.coverArt }.toSet())
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
            Log.d(TAG, "FULL cached ${uniqueAlbums.size} albums")
        }
        try {
            refreshHomeRecentAfterAlbumSync(mode, uniqueAlbums, params)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Home recent snapshot: ${e.message}")
        }
        _status.value = _status.value.copy(
            albums = metadataDao.albumCount(),
            albumsTotal = metadataDao.albumCount(),
        )
    }

    /**
     * ADR-0109: keep Home Recently Added warm from sync.
     * DELTA reuses newest pages; FULL fetches newest-10 (alpha list is not newest).
     */
    @VisibleForTesting
    internal suspend fun refreshHomeRecentAfterAlbumSync(
        mode: LibrarySyncMode,
        uniqueAlbums: List<CachedAlbumEntity>,
        params: Map<String, String>,
    ) {
        val recent: List<CachedAlbumEntity> = if (
            mode == LibrarySyncMode.DELTA && uniqueAlbums.isNotEmpty()
        ) {
            uniqueAlbums.take(HomeRecentCache.HOME_RECENT_LIMIT)
        } else {
            fetchNewestAlbums(params, HomeRecentCache.HOME_RECENT_LIMIT)
        }
        if (recent.isEmpty()) {
            // Stamp TTL so empty newest does not leave Home re-hitting on every open.
            touchHomeRecentFetched()
            return
        }
        if (mode == LibrarySyncMode.FULL) {
            metadataDao.upsertAlbumsPreserveEnrich(recent)
            try {
                metadataDao.insertNewAlbumsToLedger()
                metadataDao.refreshAlbumLedgerMetadata()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
        writeHomeRecentSnapshot(recent.map { it.id })
    }

    private suspend fun fetchNewestAlbums(params: Map<String, String>, size: Int): List<CachedAlbumEntity> {
        val response = api.getAlbumList2(
            type = "newest",
            size = size,
            offset = 0,
            auth = params,
        )
        val sr = response["subsonic-response"] as? Map<*, *> ?: return emptyList()
        if (sr["status"] as? String == "failed") return emptyList()
        val albumList = sr["albumList2"] as? Map<*, *> ?: return emptyList()
        val albums = albumList["album"] as? List<*> ?: return emptyList()
        return albums.mapNotNull { a ->
            val m = a as? Map<*, *> ?: return@mapNotNull null
            parseAlbumMap(m)
        }.distinctBy { it.id }.take(size)
    }

    fun writeHomeRecentSnapshot(orderedIds: List<String>) {
        HomeRecentCache.writeSnapshot(HomeRecentCache.prefs(context), orderedIds)
        _homeRecentRevision.update { it + 1 }
    }

    /** Backoff Home newest poll after timeout/empty without wiping snapshot ids (ADR-0112). */
    fun touchHomeRecentFetched(result: String = HomeRecentCache.RESULT_EMPTY) {
        HomeRecentCache.touchFetchedMs(HomeRecentCache.prefs(context), result = result)
        // Do not bump homeRecentRevision — timeout/empty must not force Room repaint.
    }

    fun homeRecentIds(): List<String> = HomeRecentCache.readIds(HomeRecentCache.prefs(context))

    fun homeRecentFetchedMs(): Long = HomeRecentCache.readFetchedMs(HomeRecentCache.prefs(context))

    fun lastWmAttemptMs(): Long = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getLong(PREF_LAST_WM_ATTEMPT_MS, 0L)

    fun lastWmSkipReason(): String = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(PREF_LAST_WM_SKIP_REASON, "") ?: ""

    fun recordWmAttempt(skipReason: String = "", nowMs: Long = System.currentTimeMillis()) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong(PREF_LAST_WM_ATTEMPT_MS, nowMs)
            .putString(PREF_LAST_WM_SKIP_REASON, skipReason)
            .apply()
    }

    private fun parseAlbumMap(m: Map<*, *>): CachedAlbumEntity? {
        val id = m["id"] as? String ?: return null
        return CachedAlbumEntity(
            id = id,
            name = m["name"] as? String ?: "",
            artist = m["artist"] as? String,
            artistId = m["artistId"] as? String,
            year = (m["year"] as? Number)?.toInt(),
            coverArt = m["coverArt"] as? String,
            songCount = (m["songCount"] as? Number)?.toInt(),
            duration = (m["duration"] as? Number)?.toInt(),
            genre = m["genre"] as? String,
        )
    }

    internal suspend fun syncArtists() {
        val username = SubsonicCredentials.username
        val password = SubsonicCredentials.password
        if (username.isEmpty() || password.isEmpty()) return

        val params = authHelper.buildAuthParams(username, password)
        val response = api.getArtists(params)
        val sr = response["subsonic-response"] as? Map<*, *>
        if (sr?.get("status") as? String == "failed") return
        val artistsData = sr?.get("artists") as? Map<*, *>
        val indexList = artistsData?.get("index") as? List<*>

        val allArtists = mutableListOf<CachedArtistEntity>()
        indexList?.forEach { idx ->
            val m = idx as? Map<*, *> ?: return@forEach
            val artistList = m["artist"] as? List<*>
            artistList?.forEach { a ->
                val am = a as? Map<*, *> ?: return@forEach
                val id = am["id"] as? String ?: return@forEach
                allArtists.add(
                    CachedArtistEntity(
                        id = id,
                        name = am["name"] as? String ?: "",
                        coverArt = am["coverArt"] as? String,
                        albumCount = (am["albumCount"] as? Number)?.toInt(),
                    ),
                )
            }
        }

        if (allArtists.isNotEmpty()) {
            // Invalidate cover disk when artist coverArt id changes (ADR-0090).
            try {
                val cached = metadataDao.getAllArtists().associateBy { it.id }
                val coverArtsToInvalidate = linkedSetOf<String>()
                for (artist in allArtists) {
                    val old = cached[artist.id] ?: continue
                    if (old.coverArt != artist.coverArt) {
                        old.coverArt?.let { coverArtsToInvalidate.add(it) }
                        artist.coverArt?.let { coverArtsToInvalidate.add(it) }
                    }
                }
                if (coverArtsToInvalidate.isNotEmpty()) {
                    coverArtFallback.invalidateNavidromeArts(coverArtsToInvalidate)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Artist cover art invalidate failed: ${e.message}")
            }
            // Diff-replace preserves biography/aliases/tags/MBID (ADR-0085).
            metadataDao.replaceArtistsDiffPreserveEnrich(allArtists)
            Log.d(TAG, "Cached ${allArtists.size} artists")
        }
        // Repopulate the artists ledger (favorites table) — ON CONFLICT DO
        // UPDATE preserves starred_at/is_disliked/disliked_at across wipes.
        try {
            metadataDao.syncArtistLedger()
            metadataDao.pruneArtistLedger()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Artist ledger sync failed: ${e.message}")
        }
        // NOTE: updateArtistAlbumCounts() is deliberately NOT called here — it
        // must run AFTER the tracks phase (cached_album_tracks populated) so
        // track-artist attribution is included. See syncNowAsync.
    }

    internal suspend fun syncGenres() {
        val username = SubsonicCredentials.username
        val password = SubsonicCredentials.password
        if (username.isEmpty()) return
        val params = authHelper.buildAuthParams(username, password)

        // 1. Fetch all genres
        val response = api.getGenres(params)
        val sr = response["subsonic-response"] as? Map<*, *> ?: return
        val genresData = sr["genres"] as? Map<*, *> ?: return
        val genreList = genresData["genre"] as? List<*> ?: return

        val genres = genreList.mapNotNull { g ->
            val m = g as? Map<*, *> ?: return@mapNotNull null
            CachedGenreEntity(
                name = (m["value"] ?: m["name"]) as? String ?: return@mapNotNull null,
                songCount = (m["songCount"] as? Number)?.toInt() ?: 0,
                albumCount = (m["albumCount"] as? Number)?.toInt() ?: 0,
            )
        }
        genreMixDao.replaceGenres(genres)

        // 2. Fetch songs for Custom Daily Mix genres UNION top-N by song_count
        // for local search corpus density (singles / never-played). Cap at
        // SEARCH_INDEX_WARM_GENRE_COUNT + mix names (deduped).
        val mixGenres = try {
            if (dailyMixRepository.hasMixes()) {
                dailyMixRepository.allMixGenreNames()
            } else {
                emptyList()
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
        val warmGenres = genres.sortedByDescending { it.songCount }
            .take(SEARCH_INDEX_WARM_GENRE_COUNT)
            .map { it.name }
        val selectedGenres = (mixGenres + warmGenres).distinct()
        for (genre in selectedGenres) {
            try {
                delay(GENRE_FETCH_DELAY_MS) // rate limit between genre calls
                val songsResp = api.getSongsByGenre(params, genre, GENRE_SONG_FETCH_COUNT)
                val songsSr = songsResp["subsonic-response"] as? Map<*, *>
                val songsData = songsSr?.get("songsByGenre") as? Map<*, *>
                val songList = songsData?.get("song") as? List<*>
                if (songList != null) {
                    val songs = songList.mapNotNull { s ->
                        val sm = s as? Map<*, *> ?: return@mapNotNull null
                        CachedGenreSongEntity(
                            id = sm["id"] as? String ?: return@mapNotNull null,
                            genre = genre,
                            title = sm["title"] as? String ?: "",
                            artist = sm["artist"] as? String,
                            albumId = sm["albumId"] as? String,
                            artistId = sm["artistId"] as? String,
                            duration = (sm["duration"] as? Number)?.toInt(),
                            trackNumber = (sm["track"] as? Number)?.toInt(),
                            coverArt = sm["coverArt"] as? String,
                            suffix = sm["suffix"] as? String,
                            contentType = sm["contentType"] as? String,
                        )
                    }
                    if (songs.isNotEmpty() || genreMixDao.countSongsForGenre(genre) == 0) {
                        genreMixDao.replaceSongs(genre, songs)
                    } else {
                        // Empty response for a genre that has cached songs: keep
                        // the cache (wiping it leaves Daily Mix covers blank).
                        Log.w(TAG, "Genre '$genre' returned no songs — keeping cached rows")
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                /* skip failed genre */
            }
        }
    }

    /**
     * Densify album-less / deep-genre songs into `tracks` without requiring
     * `cached_albums` rows (ADR-0085 / plan 2B).
     *
     * 1. Genre offset continuation when server songCount > local cache.
     * 2. getRandomSongs rounds to surface singles / undersampled tracks.
     */
    @VisibleForTesting
    internal suspend fun syncOrphanSongs(force: Boolean = false, mode: LibrarySyncMode = LibrarySyncMode.DELTA) {
        val username = SubsonicCredentials.username
        val password = SubsonicCredentials.password
        if (username.isEmpty()) return
        val params = authHelper.buildAuthParams(username, password)
        // force/mode retained for call-site API; densify is uncapped (ADR-0139).
        if (force) Log.d(TAG, "Orphan densify force=$force mode=$mode")

        val genres = try {
            genreMixDao.getTopGenres()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
        // ADR-0139: genre offset runs until each genre is caught up (no page budget).
        for (genre in genres) {
            val localCount = try {
                genreMixDao.countSongsForGenre(genre.name)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                0
            }
            if (genre.songCount <= localCount) continue
            var offset = localCount
            while (offset < genre.songCount) {
                try {
                    delay(GENRE_FETCH_DELAY_MS)
                    val songsResp = api.getSongsByGenre(
                        params,
                        genre.name,
                        GENRE_SONG_FETCH_COUNT,
                        offset,
                    )
                    val songsSr = songsResp["subsonic-response"] as? Map<*, *>
                    val songsData = songsSr?.get("songsByGenre") as? Map<*, *>
                    val songList = songsData?.get("song") as? List<*>
                    if (songList.isNullOrEmpty()) break
                    val songs = parseGenreSongs(songList, genre.name)
                    if (songs.isNotEmpty()) {
                        genreMixDao.upsertSongs(songs)
                        // Prefer full song maps (includes OpenSubsonic replayGain) over genre stubs.
                        val trackRows = songList.mapNotNull { s ->
                            parseSongMapToTrack(s as? Map<*, *> ?: return@mapNotNull null)
                        }.distinctBy { it.id }
                        if (trackRows.isNotEmpty()) {
                            trackDao.upsertTracksPreserveCache(trackRows)
                        }
                    }
                    if (songList.size < GENRE_SONG_FETCH_COUNT) break
                    offset += songList.size
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    break
                }
            }
        }

        // ADR-0139: random rounds until a round yields no new track ids (safety max).
        val randomBatch = mutableListOf<TrackEntity>()
        val seenIds = mutableSetOf<String>()
        var round = 0
        while (round < ORPHAN_RANDOM_ROUNDS_MAX) {
            try {
                delay(GENRE_FETCH_DELAY_MS)
                val response = api.getRandomSongs(params, size = ORPHAN_RANDOM_SONG_SIZE)
                val sr = response["subsonic-response"] as? Map<*, *> ?: break
                if (sr["status"] as? String == "failed") break
                val randomSongs = sr["randomSongs"] as? Map<*, *> ?: break
                val songList = randomSongs["song"] as? List<*> ?: break
                var newInRound = 0
                for (s in songList) {
                    val m = s as? Map<*, *> ?: continue
                    val track = parseSongMapToTrack(m) ?: continue
                    if (track.id in seenIds) continue
                    seenIds.add(track.id)
                    randomBatch.add(track)
                    newInRound++
                }
                Log.d(TAG, "Orphan densify random round=$round size=${songList.size} new=$newInRound")
                if (newInRound == 0) break
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "getRandomSongs round failed: ${e.message}")
                break
            }
            round++
        }
        if (randomBatch.isNotEmpty()) {
            trackDao.upsertTracksPreserveCache(randomBatch.distinctBy { it.id })
        }
        try {
            _status.value = _status.value.copy(trackCount = trackDao.trackCountAll())
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
    }

    private fun parseGenreSongs(songList: List<*>, genre: String): List<CachedGenreSongEntity> =
        songList.mapNotNull { s ->
            val sm = s as? Map<*, *> ?: return@mapNotNull null
            CachedGenreSongEntity(
                id = sm["id"] as? String ?: return@mapNotNull null,
                genre = genre,
                title = sm["title"] as? String ?: "",
                artist = sm["artist"] as? String,
                albumId = sm["albumId"] as? String,
                artistId = sm["artistId"] as? String,
                duration = (sm["duration"] as? Number)?.toInt(),
                trackNumber = (sm["track"] as? Number)?.toInt(),
                coverArt = sm["coverArt"] as? String,
                suffix = sm["suffix"] as? String,
                contentType = sm["contentType"] as? String,
            )
        }

    private fun parseSongMapToTrack(m: Map<*, *>): TrackEntity? {
        val id = m["id"] as? String ?: return null
        rememberServerPlayStats(id, m)
        val rg = com.lucasdss.ftpmusic.app.data.model.ReplayGainParse.fromSongMap(m)
        return TrackEntity(
            id = id,
            title = m["title"] as? String ?: "",
            artist = m["artist"] as? String,
            album = m["album"] as? String,
            albumId = m["albumId"] as? String,
            artistId = m["artistId"] as? String,
            genre = m["genre"] as? String,
            durationSeconds = (m["duration"] as? Number)?.toInt(),
            trackNumber = (m["track"] as? Number)?.toInt(),
            discNumber = (m["discNumber"] as? Number)?.toInt(),
            coverArtUrl = m["coverArt"] as? String,
            suffix = m["suffix"] as? String,
            contentType = m["contentType"] as? String,
            bitrate = (m["bitRate"] as? Number)?.toInt(),
            path = m["path"] as? String,
            rgTrackGain = rg.trackGain,
            rgAlbumGain = rg.albumGain,
            rgTrackPeak = rg.trackPeak,
            rgAlbumPeak = rg.albumPeak,
        )
    }

    @VisibleForTesting
    internal fun rememberServerPlayStats(trackId: String, m: Map<*, *>) {
        val playCount = (m["playCount"] as? Number)?.toInt() ?: return
        if (playCount <= 0) return
        val playDate = parsePlayDateMs(m["playDate"])
        val prior = pendingServerPlayStats[trackId]
        if (prior == null || playCount > prior.playCount) {
            pendingServerPlayStats[trackId] = ServerPlayStats(
                playCount = playCount,
                playDateMs = playDate ?: prior?.playDateMs,
                durationSeconds = (m["duration"] as? Number)?.toInt()
                    ?: prior?.durationSeconds,
                title = (m["title"] as? String) ?: prior?.title,
                artist = (m["artist"] as? String) ?: prior?.artist,
                artistId = (m["artistId"] as? String) ?: prior?.artistId,
                albumId = (m["albumId"] as? String) ?: prior?.albumId,
                album = (m["album"] as? String) ?: prior?.album,
                genre = (m["genre"] as? String) ?: prior?.genre,
            )
        }
    }

    /**
     * ADR-0166: one-shot seed of local play_count / backfill listen_events from
     * Subsonic aggregates collected during this FULL sync.
     */
    @VisibleForTesting
    internal suspend fun seedListenHistoryIfNeeded(fullDrainComplete: Boolean) {
        if (!fullDrainComplete) return
        val eventsDao = listenEventDao ?: return
        val secure = storage ?: return
        if (secure.get(
                com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_LISTEN_HISTORY_SEEDED,
            ) == "true"
        ) {
            pendingServerPlayStats.clear()
            return
        }
        // Upgrade mid-listen: do not invent seed over honest local history.
        if (eventsDao.countHonestEvents() > 0) {
            secure.put(
                com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_LISTEN_HISTORY_SEEDED,
                "true",
            )
            pendingServerPlayStats.clear()
            DiagnosticLog.d(TAG, "listen seed skip reason=honest_events_exist")
            return
        }
        val snapshot = pendingServerPlayStats.toMap()
        pendingServerPlayStats.clear()
        var seededTracks = 0
        var seededEvents = 0
        for ((trackId, stats) in snapshot) {
            if (stats.playCount <= 0) continue
            trackDao.mergeServerPlayStats(trackId, stats.playCount, stats.playDateMs)
            if (eventsDao.countEventsForTrack(trackId) > 0) continue
            val eventCount = stats.playCount.coerceAtMost(SEED_EVENT_CAP)
            val listenedAt = stats.playDateMs ?: 0L
            val seconds = (stats.durationSeconds ?: 1).coerceAtLeast(1)
            val batch = List(eventCount) {
                ListenEventEntity(
                    trackId = trackId,
                    listenedAt = listenedAt,
                    listenedSeconds = seconds,
                    artistId = stats.artistId,
                    artistName = stats.artist,
                    albumId = stats.albumId,
                    albumName = stats.album,
                    genre = stats.genre,
                    trackTitle = stats.title ?: trackId,
                    isBackfill = true,
                    serverSyncedAt = listenedAt,
                    syncAttempts = 0,
                )
            }
            eventsDao.insertAll(batch)
            seededTracks++
            seededEvents += eventCount
        }
        secure.put(
            com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_LISTEN_HISTORY_SEEDED,
            "true",
        )
        DiagnosticLog.d(
            TAG,
            "listen seed done tracks=$seededTracks events=$seededEvents seen=${snapshot.size}",
        )
        Log.d(TAG, "Listen history seed tracks=$seededTracks events=$seededEvents")
    }

    private data class ServerPlayStats(
        val playCount: Int,
        val playDateMs: Long?,
        val durationSeconds: Int?,
        val title: String?,
        val artist: String?,
        val artistId: String?,
        val albumId: String?,
        val album: String?,
        val genre: String?,
    )

    /**
     * Sync starred tracks, albums, artists and ratings from the Navidrome server.
     * Calls getStarred2, then mirrors server state to the local tables:
     * - tracks: star + rating (track-level)
     * - albums ledger: star + rating
     * - artists ledger: star
     * The ledger tables are populated by syncAlbumLedger/syncArtistLedger during
     * the albums/artists phases, which run BEFORE this phase in syncNowAsync.
     *
     * Local-first intent (ADR 0020):
     * - Stars set locally while offline (newer than [syncStartMs]) are pushed
     *   back to the server best-effort (chunked, comma-joined ids) and excluded
     *   from the clear-non-starred sweep.
     * - Stars the user REMOVED locally (disliked, or pending_unstar_at set)
     *   are never re-starred from the server, and the unstar is pushed back for
     *   rows the server still lists. Markers clear once the server confirms.
     */
    internal suspend fun syncStarredAndRatings() {
        try {
            val username = SubsonicCredentials.username
            val password = SubsonicCredentials.password
            if (username.isEmpty() || password.isEmpty()) return

            val params = authHelper.buildAuthParams(username, password)
            val syncStartMs = System.currentTimeMillis()
            val response = api.getStarred2(params)
            val sr = response["subsonic-response"] as? Map<*, *> ?: return
            val starred = sr["starred2"] as? Map<*, *> ?: return

            val now = System.currentTimeMillis()

            // Tracks: upsert metadata into Room (singles / never-played) then star + rating
            val songList = starred["song"] as? List<*> ?: emptyList<Any>()
            val starredTrackIds = mutableListOf<String>()
            val starredEntities = mutableListOf<TrackEntity>()
            for (s in songList) {
                val m = s as? Map<*, *> ?: continue
                val id = m["id"] as? String ?: continue
                rememberServerPlayStats(id, m)
                starredTrackIds.add(id)
                val rg = com.lucasdss.ftpmusic.app.data.model.ReplayGainParse.fromSongMap(m)
                starredEntities.add(
                    TrackEntity(
                        id = id,
                        title = m["title"] as? String ?: id,
                        artist = m["artist"] as? String,
                        album = m["album"] as? String,
                        albumId = m["albumId"] as? String,
                        artistId = m["artistId"] as? String,
                        genre = m["genre"] as? String,
                        durationSeconds = (m["duration"] as? Number)?.toInt(),
                        trackNumber = (m["track"] as? Number)?.toInt(),
                        discNumber = (m["discNumber"] as? Number)?.toInt(),
                        coverArtUrl = m["coverArt"] as? String,
                        suffix = m["suffix"] as? String,
                        contentType = m["contentType"] as? String,
                        path = m["path"] as? String,
                        rgTrackGain = rg.trackGain,
                        rgAlbumGain = rg.albumGain,
                        rgTrackPeak = rg.trackPeak,
                        rgAlbumPeak = rg.albumPeak,
                    ),
                )
                val rating = (m["userRating"] as? Number)?.toInt() ?: 0
                if (rating > 0) trackDao.setRating(id, rating)
            }
            if (starredEntities.isNotEmpty()) {
                // Preserve local weight (play_count / last_played_at / star / cache)
                // — bare upsertAll(REPLACE) would zero them (ADR-0128 / Fix 0).
                trackDao.upsertTracksPreserveCache(starredEntities)
            }
            val localTrackIds = trackDao.getStarredIds().map { it.id }.toSet()
            val pendingUnstarTracks = trackDao.getPendingUnstarIds().toSet()
            val dislikedTracks = trackDao.getDislikedIds().toSet()
            // Server stars pushed for local-only likes; never re-star rows the
            // user removed locally.
            val pushTrackIds = (localTrackIds - starredTrackIds.toSet()).toList()
            pushIdsBestEffort(params, pushTrackIds, StarPushKind.STAR, idKind = "id")
            val skipRestarTracks = pendingUnstarTracks + dislikedTracks
            val restarTrackIds = starredTrackIds.filter { it !in skipRestarTracks }
            if (restarTrackIds.isNotEmpty()) trackDao.setStarredAtBulk(restarTrackIds, now)
            // Unstar push-back for locally-removed rows the server still lists.
            val unstarPushTracks = (pendingUnstarTracks + dislikedTracks).filter { it in starredTrackIds }
            pushIdsBestEffort(params, unstarPushTracks, StarPushKind.UNSTAR, idKind = "id")
            // Marker lifecycle: cleared when the server confirms (absent next
            // mirror) or the unstar push succeeded this run.
            val confirmedUnstarTracks = pendingUnstarTracks.filter { it !in starredTrackIds }
            if (confirmedUnstarTracks.isNotEmpty()) trackDao.clearPendingUnstar(confirmedUnstarTracks)
            val protectedTracks = starredTrackIds + pushTrackIds
            if (protectedTracks.isNotEmpty()) trackDao.clearNonStarred(protectedTracks, syncStartMs)

            // Albums: star + rating
            val albumList = starred["album"] as? List<*> ?: emptyList<Any>()
            val starredAlbumIds = mutableListOf<String>()
            for (a in albumList) {
                val m = a as? Map<*, *> ?: continue
                val id = m["id"] as? String ?: continue
                starredAlbumIds.add(id)
                val rating = (m["userRating"] as? Number)?.toInt() ?: 0
                if (rating > 0) metadataDao.setAlbumRating(id, rating)
            }
            val localAlbumIds = metadataDao.getStarredAlbumIds().toSet()
            val pendingUnstarAlbums = metadataDao.getPendingUnstarAlbumIds().toSet()
            val dislikedAlbums = metadataDao.getDislikedAlbumIds().toSet()
            val pushAlbumIds = (localAlbumIds - starredAlbumIds.toSet()).toList()
            pushIdsBestEffort(params, pushAlbumIds, StarPushKind.STAR, idKind = "albumId")
            val skipRestarAlbums = pendingUnstarAlbums + dislikedAlbums
            val restarAlbumIds = starredAlbumIds.filter { it !in skipRestarAlbums }
            if (restarAlbumIds.isNotEmpty()) metadataDao.setAlbumStarredAtBulk(restarAlbumIds, now)
            val unstarPushAlbums = (pendingUnstarAlbums + dislikedAlbums).filter { it in starredAlbumIds }
            pushIdsBestEffort(params, unstarPushAlbums, StarPushKind.UNSTAR, idKind = "albumId")
            val confirmedUnstarAlbums = pendingUnstarAlbums.filter { it !in starredAlbumIds }
            if (confirmedUnstarAlbums.isNotEmpty()) metadataDao.clearPendingUnstarAlbums(confirmedUnstarAlbums)
            val protectedAlbums = starredAlbumIds + pushAlbumIds
            if (protectedAlbums.isNotEmpty()) metadataDao.clearNonStarredAlbums(protectedAlbums, syncStartMs)

            // Artists: star
            val artistList = starred["artist"] as? List<*> ?: emptyList<Any>()
            val starredArtistIds = mutableListOf<String>()
            for (ar in artistList) {
                val m = ar as? Map<*, *> ?: continue
                val id = m["id"] as? String ?: continue
                starredArtistIds.add(id)
            }
            val localArtistIds = metadataDao.getStarredArtistIds().toSet()
            val pendingUnstarArtists = metadataDao.getPendingUnstarArtistIds().toSet()
            val dislikedArtists = metadataDao.getDislikedArtistIds().toSet()
            val pushArtistIds = (localArtistIds - starredArtistIds.toSet()).toList()
            pushIdsBestEffort(params, pushArtistIds, StarPushKind.STAR, idKind = "artistId")
            val skipRestarArtists = pendingUnstarArtists + dislikedArtists
            val restarArtistIds = starredArtistIds.filter { it !in skipRestarArtists }
            if (restarArtistIds.isNotEmpty()) metadataDao.setArtistStarredAtBulk(restarArtistIds, now)
            val unstarPushArtists = (pendingUnstarArtists + dislikedArtists).filter { it in starredArtistIds }
            pushIdsBestEffort(params, unstarPushArtists, StarPushKind.UNSTAR, idKind = "artistId")
            val confirmedUnstarArtists = pendingUnstarArtists.filter { it !in starredArtistIds }
            if (confirmedUnstarArtists.isNotEmpty()) metadataDao.clearPendingUnstarArtists(confirmedUnstarArtists)
            val protectedArtists = starredArtistIds + pushArtistIds
            if (protectedArtists.isNotEmpty()) metadataDao.clearNonStarredArtists(protectedArtists, syncStartMs)

            Log.d(
                TAG,
                "Starred sync: ${starredTrackIds.size} tracks, " +
                    "${starredAlbumIds.size} albums, ${starredArtistIds.size} artists " +
                    "(pushed ${pushTrackIds.size}/${pushAlbumIds.size}/${pushArtistIds.size} local-only stars, " +
                    "${unstarPushTracks.size}/${unstarPushAlbums.size}/${unstarPushArtists.size} unstars)",
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Starred/ratings sync failed: ${e.message}")
        }
    }

    private enum class StarPushKind { STAR, UNSTAR }

    /** Best-effort star/unstar push in chunks (URL-length safety), one call per
     *  chunk with comma-joined ids — Subsonic accepts comma-separated ids.
     *  Never throws; failures are retried on the next sync. */
    private suspend fun pushIdsBestEffort(
        params: Map<String, String>,
        ids: List<String>,
        kind: StarPushKind,
        idKind: String,
    ) {
        if (ids.isEmpty()) return
        ids.chunked(50).forEach { chunk ->
            val joined = chunk.joinToString(",")
            try {
                when (kind) {
                    StarPushKind.STAR -> when (idKind) {
                        "albumId" -> api.star(params, albumId = joined)
                        "artistId" -> api.star(params, artistId = joined)
                        else -> api.star(params, id = joined)
                    }

                    StarPushKind.UNSTAR -> when (idKind) {
                        "albumId" -> api.unstar(params, albumId = joined)
                        "artistId" -> api.unstar(params, artistId = joined)
                        else -> api.unstar(params, id = joined)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Star ${kind.name.lowercase()} push-back deferred (retried next sync): ${e.message}")
            }
        }
    }

    /**
     * Background-sync album tracks with adaptive parallel batching.
     * Skips albums that already have cached tracks, EXCEPT:
     * - albums whose metadata changed on the server (incremental staleness)
     * - albums in the durable skip queue (ADR-0139 retry-on-skip)
     * - all albums when [force] is set (Resync Library button)
     * - all albums when METADATA_VERSION was bumped (schema change)
     * - exhausted skip rows when [retryExhausted] (scheduled FULL heal)
     * Falls back to lazy caching if the user opens an album before
     * the background sync reaches it.
     *
     * @return `true` when the full pending set was processed; `false` when
     * soft-stopped early (caller must not advance cadence watermarks).
     */
    internal suspend fun syncAlbumTracks(force: Boolean = false, retryExhausted: Boolean = false): Boolean {
        val username = SubsonicCredentials.username
        val password = SubsonicCredentials.password
        if (username.isEmpty() || password.isEmpty()) return true

        // Conservative default: if this run throws, the completion block must not
        // read the previous run's "complete" report.
        lastTrackDrain = TrackDrainReport(complete = false)

        // WifiLock scoped per network batch only (not across Room writes / delays).
        val wifiManager = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager

        val params = authHelper.buildAuthParams(username, password)
        val albums = metadataDao.getAllAlbums()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val storedVersion = prefs.getInt("metadata_version", 0)
        val forceResync = force || storedVersion < METADATA_VERSION
        val skipIds = try {
            syncSkipAlbumDao?.getRetryableIds()?.toSet() ?: emptySet()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptySet()
        }
        val exhaustedIds = try {
            syncSkipAlbumDao?.getExhaustedIds()?.toSet() ?: emptySet()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptySet()
        }

        // Pre-filter: only albums that actually need syncing.
        // Exhausted poison rows stay in DB; excluded on DELTA unless force /
        // retryExhausted (FULL) so server-side repairs can heal weekly.
        val pendingAlbumsAll = albums.filter { album ->
            if (forceResync) return@filter true
            if (album.id in exhaustedIds) return@filter retryExhausted
            if (album.id in skipIds) return@filter true
            val existing = metadataDao.getAlbumTracks(album.id)
            !(existing.isNotEmpty() && album.id !in changedAlbumIds)
        }
        // ADR-0139: prioritize durable skip-queue albums; drain full pending set (no cap).
        val (retryFirst, rest) = pendingAlbumsAll.partition { it.id in skipIds }
        val pendingAlbums = retryFirst + rest
        val pendingTotal = pendingAlbums.size
        _status.value = _status.value.copy(
            phase = "tracks",
            albumTracksProgressTotal = pendingTotal,
            isRunning = true,
        )

        if (pendingAlbums.isEmpty()) {
            lastTrackDrain = TrackDrainReport(complete = true, pending = 0)
            return true
        }

            val count = AtomicInteger(0)
            val totalTracks = AtomicInteger(0)
            val failedCount = AtomicInteger(0)
            val consecutiveFailures = AtomicInteger(0)
            val firstFailedAlbumId = java.util.concurrent.atomic.AtomicReference<String?>(null)
            val softStopStreak = AtomicInteger(0)
            val softStopped = AtomicBoolean(false)

            // Helper: fetch one album's tracks (called from parallel coroutines).
            // Pure network — DB writes are batched per chunk below so a full
            // resync issues a few large transactions instead of thousands of
            // tiny ones (Room readers stay responsive).
            // Also builds TrackEntity rows with OpenSubsonic replayGain so loudness
            // tags land in `tracks` (CachedAlbumTrackEntity has no rg_* columns).
            suspend fun fetchAlbumTracks(album: CachedAlbumEntity): Pair<List<CachedAlbumTrackEntity>, List<TrackEntity>>? {
                try {
                    val response = api.getAlbum(id = album.id, auth = params)
                    if (!authHelper.checkResponseStatus(response)) return null
                    val sr = response["subsonic-response"] as? Map<*, *> ?: run {
                        Log.w(TAG, "Malformed getAlbum response for ${album.id}")
                        return null
                    }
                    val albumData = sr["album"] as? Map<*, *>
                    val songs = albumData?.get("song") as? List<*>
                    if (songs == null) return null
                    // Empty song[]: legit only when catalog songCount is explicitly 0.
                    // Null songCount = unknown → fail (do not clear cached tracks).
                    if (songs.isEmpty()) {
                        val expected = album.songCount
                        if (expected == null || expected > 0) return null
                        return emptyList<CachedAlbumTrackEntity>() to emptyList()
                    }

                    val cached = ArrayList<CachedAlbumTrackEntity>(songs.size)
                    val trackRows = ArrayList<TrackEntity>(songs.size)
                    for (s in songs) {
                        val m = s as? Map<*, *> ?: continue
                        val tid = m["id"] as? String ?: continue
                        cached.add(
                            CachedAlbumTrackEntity(
                                id = tid, albumId = album.id,
                                title = m["title"] as? String ?: "",
                                artist = m["artist"] as? String,
                                genre = m["genre"] as? String,
                                year = (m["year"] as? Number)?.toInt(),
                                artistId = m["artistId"] as? String,
                                discNumber = (m["discNumber"] as? Number)?.toInt(),
                                duration = (m["duration"] as? Number)?.toInt(),
                                trackNumber = (m["track"] as? Number)?.toInt(),
                                bitrate = (m["bitRate"] as? Number)?.toInt(),
                                size = (m["size"] as? Number)?.toLong(),
                                coverArt = m["coverArt"] as? String,
                                suffix = m["suffix"] as? String,
                                contentType = m["contentType"] as? String,
                            ),
                        )
                        parseSongMapToTrack(m)?.let { trackRows.add(it) }
                    }
                    return cached to trackRows
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Failed to sync tracks for ${album.id}: ${e.message}")
                    return null
                }
            }

            // Process in adaptive batches for controlled concurrency + memory; each
            // batch's fetched tracks are written in ONE transaction (ADR-0045).
            var index = 0
            while (index < pendingAlbums.size && !softStopped.get()) {
                val batchSize = trackLimiter.concurrency
                val end = minOf(index + batchSize, pendingAlbums.size)
                val chunk = pendingAlbums.subList(index, end).toList()
                index = end
                val batchFailures = AtomicInteger(0)
                val batchLock = wifiManager?.createWifiLock(
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                    "ftpmusic:tracksync",
                )
                batchLock?.acquire()
                val fetched = try {
                    coroutineScope {
                        chunk.map { album ->
                            async {
                                val result = fetchAlbumTracks(album)
                                if (result == null) {
                                    failedCount.incrementAndGet()
                                    batchFailures.incrementAndGet()
                                    firstFailedAlbumId.compareAndSet(null, album.id)
                                    val streak = consecutiveFailures.incrementAndGet()
                                    try {
                                        val fails = syncSkipAlbumDao?.recordFailure(
                                            albumId = album.id,
                                            reason = "get_album_null",
                                        ) ?: 1
                                        if (fails >= SyncSkipAlbumDao.MAX_FAIL_COUNT) {
                                            // Keep row — getExhaustedIds excludes from pending.
                                            Log.w(
                                                TAG,
                                                "Skip album ${album.id} exhausted after $fails failures",
                                            )
                                        }
                                    } catch (e: Exception) {
                                        if (e is CancellationException) throw e
                                    }
                                    if (streak >= TRACK_CONSECUTIVE_FAIL_SOFT_STOP) {
                                        softStopped.set(true)
                                        softStopStreak.set(streak)
                                        Log.w(
                                            TAG,
                                            "Soft-stopping track drain after $streak consecutive failures",
                                        )
                                        // N4: the export's last word on this run used to be
                                        // "complete". Record the cause at the trip, not only
                                        // in logcat.
                                        DiagnosticLog.w(
                                            TAG,
                                            "sync soft-stop trackDrain streak=$streak " +
                                                "albumId=${album.id} reason=get_album_null " +
                                                "drainFailed=${failedCount.get()} drainAttempted=$pendingTotal " +
                                                "fetched=${count.get()}",
                                        )
                                    }
                                    emptyList<CachedAlbumTrackEntity>() to emptyList<TrackEntity>()
                                } else {
                                    consecutiveFailures.set(0)
                                    try {
                                        syncSkipAlbumDao?.delete(album.id)
                                    } catch (e: Exception) {
                                        if (e is CancellationException) throw e
                                    }
                                    val (cachedTracks, _) = result
                                    // Legit empty album: clear any stale cached tracks.
                                    if (cachedTracks.isEmpty()) {
                                        try {
                                            metadataDao.replaceAlbumTracks(album.id, emptyList())
                                            metadataDao.setAlbumSongCount(album.id, 0)
                                        } catch (e: Exception) {
                                            if (e is CancellationException) throw e
                                        }
                                    }
                                    result
                                }
                            }
                        }.awaitAll()
                    }
                } finally {
                    if (batchLock?.isHeld == true) batchLock.release()
                }
                if (batchFailures.get() > 0) {
                    trackLimiter.onBatchFailure()
                } else {
                    trackLimiter.onBatchSuccess()
                }
                val allCached = fetched.flatMap { it.first }
                val allLoudnessRows = fetched.flatMap { it.second }
                if (allCached.isNotEmpty()) {
                    metadataDao.replaceAlbumTracksBatch(allCached)
                    // Honest song_count from fetched list (ADR-0085).
                    for ((albumId, tracks) in allCached.groupBy { it.albumId }) {
                        try {
                            metadataDao.setAlbumSongCount(albumId, tracks.size)
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                        }
                    }
                }
                if (allLoudnessRows.isNotEmpty()) {
                    try {
                        trackDao.upsertTracksPreserveCache(allLoudnessRows)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "RG track upsert failed: ${e.message}")
                    }
                }
                val ok = fetched.count { it.first.isNotEmpty() }
                count.addAndGet(ok)
                totalTracks.addAndGet(allCached.size)
                val corpusCount = try {
                    trackDao.trackCountAll()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    totalTracks.get()
                }
                _status.value = _status.value.copy(
                    albumTracksProgress = count.get(),
                    trackCount = corpusCount,
                )
                if (!softStopped.get() && index < pendingAlbums.size) {
                    delay(trackLimiter.batchDelayMs)
                }
            }

            // ADR-0139: residual skip-queue rows retry next sync — do not fail the run
            // with phase=error; soft-stop returns false so cadence watermarks hold.
            val f = failedCount.get()
            if (f > 0) {
                Log.w(
                    TAG,
                    "Album track sync deferred $f failures of $pendingTotal " +
                        "(softStopped=${softStopped.get()})",
                )
            }
            val corpusCount = try {
                trackDao.trackCountAll()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                totalTracks.get()
            }
            _status.value = _status.value.copy(albumTracksProgress = count.get(), trackCount = corpusCount)
            if (count.get() > 0) Log.d(TAG, "Background-synced tracks for ${count.get()} albums")
            lastTrackDrain = TrackDrainReport(
                complete = !softStopped.get(),
                failed = f,
                pending = pendingTotal,
                fetchedTracks = totalTracks.get(),
                softStopStreak = softStopStreak.get(),
                firstFailedAlbumId = firstFailedAlbumId.get(),
                lastFailReason = if (f > 0) "get_album_null" else null,
            )
        changedAlbumIds.clear()
        return !softStopped.get()
    }
}
