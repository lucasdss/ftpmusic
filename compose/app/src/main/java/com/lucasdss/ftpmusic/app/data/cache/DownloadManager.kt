@file:Suppress("EXPERIMENTAL_API_USAGE", "EXPERIMENTAL_IS_NOT_ENABLED")

package com.lucasdss.ftpmusic.app.data.cache

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import com.lucasdss.ftpmusic.app.data.db.CacheQueueDao
import com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import okio.Buffer

@Singleton
class DownloadManager @Inject constructor(
    private val cacheQueueDao: CacheQueueDao,
    private val cacheService: CacheService,
    private val offlineModeManager: OfflineModeManager,
    @ApplicationContext private val context: Context,
    private val trackDao: TrackDao,
    private val storage: SecureStorage,
    private val authHelper: SubsonicAuthHelper,
) {
    /** Outcome of [requestDownload] — drives the PlaybackViewModel toast. */
    enum class RequestResult {
        /** Already a completed download (or auto-cache promoted without re-fetch). */
        PROMOTED,

        /** New download or re-fetch queued. */
        QUEUED,
    }

    /** Current global download quality ceiling (ADR-0197). */
    fun currentQuality(): DownloadQuality =
        DownloadQuality.fromKey(storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY))

    companion object {
        /**
         * Legacy mirror for AUTO_CACHE vs restricted modes.
         * Prefer [NetworkPolicyState.allowsDownloadPriority]; kept for residual callers/tests.
         */
        @Volatile var allowMobileData: Boolean = true

        /** Non-audio Content-Type reject — sticky for prefetch (ADR-0117). */
        const val STATUS_FAILED_CT = "failed_ct"

        /** Retry-exhausted / generic fail — requeueable for non-download enqueue. */
        const val STATUS_FAILED = "failed"

        const val MAX_RETRIES = 3
    }
    private var scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var isRunning = false
    private val downloadSemaphore = Semaphore(2)
    /** Conflated wake so empty-queue wait does not spin every 1s. */
    private val workSignal = kotlinx.coroutines.channels.Channel<Unit>(
        kotlinx.coroutines.channels.Channel.CONFLATED,
    )
    private val connectivity by lazy { context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager }

    /** Wake the worker when pending work was created or requeued. */
    internal fun signalWork() {
        workSignal.trySend(Unit)
    }

    private val downloadClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .addInterceptor(com.lucasdss.ftpmusic.app.data.network.RequestTraceInterceptor())
            .addInterceptor(com.lucasdss.ftpmusic.app.data.network.CustomHeadersInterceptor())
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            .connectionPool(okhttp3.ConnectionPool(2, 30, TimeUnit.SECONDS))
            .build()
    }

    fun start() {
        if (isRunning) return
        // stop() cancels the scope permanently — recreate it so restart works
        if (!scope.isActive) scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        isRunning = true
        // Reset stuck "processing" items to "pending" from previous unclean stop
        scope.launch {
            try {
                cacheQueueDao.resetProcessingToPending()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-download", "Failed: " + e.message)
            }
            sweepStaleTempFiles()
        }
        scope.launch { workerLoop() }
    }

    /** Delete *.tmp files older than 1 hour left behind by crashed downloads. */
    private fun sweepStaleTempFiles() {
        try {
            val cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1)
            cacheService.tempDirectory.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".tmp") && file.lastModified() < cutoff) {
                    android.util.Log.d("ftpmusic-download", "[sweep] deleting stale temp file ${file.name}")
                    file.delete()
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-download", "Sweep failed: " + e.message)
        }
    }

    fun stop() {
        isRunning = false
        scope.cancel()
    }

    /**
     * Sticky terminal for mix/prefetch skip: CT rejects ([STATUS_FAILED_CT]) and legacy
     * `failed` rows that never exhausted retries (retryCount below [MAX_RETRIES]).
     * Retry-exhausted `failed` is requeueable so flaky networks do not permanently
     * opt tracks out of prefetch.
     */
    suspend fun isTerminalFailed(trackId: String): Boolean {
        val row = cacheQueueDao.getByTrackId(trackId) ?: return false
        return when (row.status) {
            STATUS_FAILED_CT -> true
            STATUS_FAILED -> row.retryCount < MAX_RETRIES
            else -> false
        }
    }

    /**
     * Play-queue sticky CT only ([STATUS_FAILED_CT]). Unlike [isTerminalFailed], does
     * **not** treat legacy sticky `failed` as removable from the live timeline.
     */
    suspend fun isStickyCt(trackId: String): Boolean {
        val row = cacheQueueDao.getByTrackId(trackId) ?: return false
        return row.status == STATUS_FAILED_CT
    }

    /**
     * Idempotent play-path / worker mark for non-audio / confirmed CT poison.
     * Upserts a cache-queue row when playback hits sticky unplayable with no prior enqueue.
     */
    suspend fun markFailedCt(trackId: String, reason: String = "playback_sticky") {
        if (trackId.isBlank()) return
        StickyUnplayableRegistry.mark(trackId)
        val existing = cacheQueueDao.getByTrackId(trackId)
        if (existing != null) {
            if (existing.status != STATUS_FAILED_CT) {
                cacheQueueDao.updateStatus(existing.id, STATUS_FAILED_CT)
            }
        } else {
            cacheQueueDao.insertIgnore(
                CacheQueueItemEntity(
                    trackId = trackId,
                    remoteUrl = "",
                    priority = 2,
                    status = STATUS_FAILED_CT,
                    isDownload = false,
                ),
            )
            // Race: another writer inserted first — force CT if needed.
            cacheQueueDao.getByTrackId(trackId)?.let { row ->
                if (row.status != STATUS_FAILED_CT) {
                    cacheQueueDao.updateStatus(row.id, STATUS_FAILED_CT)
                }
            }
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
            "ftpmusic-download",
            "markFailedCt trackId=$trackId reason=$reason",
        )
    }

    /** Enqueue with dedup. Priority: 0=play-queue (urgent), 1=download, 2=cache-warming.
     *
     *  Atomicity: the insert uses INSERT OR IGNORE on the unique track_id index,
     *  so two concurrent enqueues for the same track can never produce two rows
     *  (which previously caused two workers to write the same temp file).
     *
     *  Completed rows that are still stored in the cache are never reset to
     *  "pending" — re-enqueueing a cached track (e.g. the play-queue prefetch
     *  firing on every track advance) must not trigger a re-download.
     *
     *  [isDownload] defaults to `(priority == 1)` so explicit user Download call
     *  sites stay unchanged. Play-queue remainder also uses priority 1 for
     *  constraint gating (ADR-0022) but must pass `isDownload = false` so
     *  terminal CT failures are not resurrected as `retry_user` every transition.
     */
    suspend fun enqueue(
        trackId: String,
        url: String,
        priority: Int = 2,
        isDownload: Boolean = (priority == 1),
        requestedQuality: String? = null,
    ) {
        val quality = requestedQuality ?: if (isDownload) currentQuality().key else DownloadQuality.HIGH.key
        return enqueueInternal(
            trackId = trackId,
            url = url,
            priority = priority,
            isDownload = isDownload,
            requestedQuality = quality,
            allowRefetch = false,
        )
    }

    /**
     * Internal enqueue. [allowRefetch] = true only via [requestDownload]: a
     * completed explicit download (or a completed auto-cache span that does not
     * satisfy [requestedQuality]) is reset to pending at the new level; the
     * old playable span stays until the worker swaps it in.
     */
    private suspend fun enqueueInternal(
        trackId: String,
        url: String,
        priority: Int,
        isDownload: Boolean,
        requestedQuality: String,
        allowRefetch: Boolean,
    ) {
        val quality = requestedQuality
        // ADR-0197: prefetch/stream lanes never replace a healthy explicit
        // download. The queue row can be absent (clearCompleted/clearAll,
        // legacy imports), so guard on the tracks row + actual span, not only
        // on a completed queue row below.
        if (!isDownload) {
            val track = try {
                trackDao.getTrack(trackId)
            } catch (_: Exception) {
                null
            }
            if (track?.isDownloaded == true && cacheService.hasHealthySpan(trackId)) {
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-download",
                    "enqueue trackId=$trackId priority=$priority isDownload=false result=download_preserved",
                )
                return
            }
        }
        val existing = cacheQueueDao.getByTrackId(trackId)
        if (existing != null && existing.status in listOf("pending", "processing")) {
            // Upgrade priority if new request is higher
            var upgraded = false
            if (priority < existing.priority) {
                cacheQueueDao.updatePriority(existing.id, priority)
                upgraded = true
            }
            // Upgrade to download / re-pin at a different level. The URL must
            // move with the quality: a prefetch row carries the 320 stream URL.
            if (isDownload && (!existing.isDownload || existing.requestedQuality != quality)) {
                if (!existing.isDownload) cacheQueueDao.markAsDownload(existing.id)
                cacheQueueDao.updateRequestedQuality(existing.id, quality)
                cacheQueueDao.updateRemoteUrl(existing.id, url)
                upgraded = true
            }
            if (upgraded) {
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-download",
                    "enqueue trackId=$trackId priority=$priority isDownload=$isDownload result=dedup_upgrade",
                )
                signalWork()
            }
            return
        }
        // Re-enqueue failed/completed items by resetting status
        if (existing != null) {
            // Idempotent: already a completed download with playable bytes.
            if (isDownload && existing.status == "completed" && existing.isDownload &&
                cacheService.isPlayableCached(trackId)
            ) {
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-download",
                    "enqueue trackId=$trackId priority=$priority isDownload=$isDownload result=already_download",
                )
                return
            }
            // Completed as auto-cache and now requested as download → promote
            // in place when the stored span satisfies the requested ceiling.
            // When it does not (or refetch is allowed on a completed download),
            // fall through to reset the row and re-fetch at the requested level.
            if (isDownload && existing.status == "completed") {
                val stored = try {
                    trackDao.getTrack(trackId)
                } catch (_: Exception) {
                    null
                }
                val requestedLevel = DownloadQuality.fromKeyOrNull(quality) ?: DownloadQuality.HIGH
                // Missing/unknown stored level is the stream baseline (High), not
                // "satisfies everything": Original must still re-fetch.
                val storedLevel = stored?.let {
                    DownloadQuality.fromKeyOrNull(it.downloadQuality)
                } ?: DownloadQuality.HIGH
                val satisfies = (existing.isDownload && !allowRefetch) ||
                    (stored != null && stored.isDownloaded.not() && storedLevel.rank >= requestedLevel.rank)
                if (satisfies && cacheService.promoteToDownload(trackId, level = quality)) {
                    cacheQueueDao.markAsDownload(existing.id)
                    cacheQueueDao.updateRequestedQuality(existing.id, quality)
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-download",
                        "enqueue trackId=$trackId priority=$priority isDownload=$isDownload result=promoted",
                    )
                    return
                }
                if (allowRefetch) {
                    cacheQueueDao.resetForDownload(
                        existing.id,
                        1,
                        quality,
                        url,
                        System.currentTimeMillis(),
                    )
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-download",
                        "enqueue trackId=$trackId priority=$priority isDownload=true result=refetch",
                    )
                    signalWork()
                    return
                }
            }
            // Completed and still on disk → no-op. The play-queue prefetch fires
            // on every track advance; without this guard every cached queue track
            // would be fully re-downloaded on each advance (cache thrash).
            if (existing.status == "completed" && !isDownload &&
                cacheService.isPlayableCached(trackId)
            ) {
                if (priority < existing.priority) {
                    cacheQueueDao.updatePriority(existing.id, priority)
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-download",
                        "enqueue trackId=$trackId priority=$priority isDownload=$isDownload result=cached_skip_upgrade",
                    )
                }
                return
            }
            // CT / sticky terminal (ADR-0117): do NOT resurrect for prefetch.
            // Retry-exhausted `failed` may requeue for play-queue/mix so transient
            // HTTP/IO blips are not permanent. User Download always retries.
            if (existing.status == STATUS_FAILED || existing.status == STATUS_FAILED_CT) {
                val stickyCt = existing.status == STATUS_FAILED_CT ||
                    (existing.status == STATUS_FAILED && existing.retryCount < MAX_RETRIES)
                if (isDownload) {
                    cacheQueueDao.updateStatus(existing.id, "pending")
                    cacheQueueDao.updateRetryCount(existing.id, 0)
                    if (priority < existing.priority) {
                        cacheQueueDao.updatePriority(existing.id, priority)
                    }
                    if (!existing.isDownload) {
                        cacheQueueDao.markAsDownload(existing.id)
                    }
                    if (existing.requestedQuality != quality) {
                        cacheQueueDao.updateRequestedQuality(existing.id, quality)
                    }
                    cacheQueueDao.updateRemoteUrl(existing.id, url)
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-download",
                        "enqueue trackId=$trackId priority=$priority isDownload=true result=retry_user",
                    )
                    signalWork()
                    return
                }
                if (!stickyCt) {
                    cacheQueueDao.updateStatus(existing.id, "pending")
                    cacheQueueDao.updateRetryCount(existing.id, 0)
                    if (priority < existing.priority) {
                        cacheQueueDao.updatePriority(existing.id, priority)
                    }
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-download",
                        "enqueue trackId=$trackId priority=$priority isDownload=$isDownload result=retry_transient",
                    )
                    signalWork()
                    return
                }
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-download",
                    "enqueue trackId=$trackId priority=$priority isDownload=$isDownload result=failed_terminal",
                )
                return
            }
            cacheQueueDao.updateStatus(existing.id, "pending")
            if (priority < existing.priority) {
                cacheQueueDao.updatePriority(existing.id, priority)
            }
            if (isDownload && !existing.isDownload) {
                cacheQueueDao.markAsDownload(existing.id)
            }
            if (isDownload) {
                cacheQueueDao.updateRequestedQuality(existing.id, quality)
                cacheQueueDao.updateRemoteUrl(existing.id, url)
            }
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-download",
                "enqueue trackId=$trackId priority=$priority isDownload=$isDownload result=requeued",
            )
            signalWork()
            return
        }
        val inserted = cacheQueueDao.insertIgnore(
            CacheQueueItemEntity(
                trackId = trackId,
                remoteUrl = url,
                priority = priority,
                isDownload = isDownload,
                requestedQuality = quality,
            ),
        )
        if (inserted == -1L) {
            // A concurrent enqueue won the race — apply our upgrades to that row.
            cacheQueueDao.getByTrackId(trackId)?.let { winner ->
                if (priority < winner.priority) cacheQueueDao.updatePriority(winner.id, priority)
                if (isDownload && !winner.isDownload) cacheQueueDao.markAsDownload(winner.id)
                if (isDownload && winner.requestedQuality != quality) {
                    cacheQueueDao.updateRequestedQuality(winner.id, quality)
                }
                if (isDownload) cacheQueueDao.updateRemoteUrl(winner.id, url)
            }
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-download",
                "enqueue trackId=$trackId priority=$priority isDownload=$isDownload result=dedup",
            )
            signalWork()
        } else {
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-download",
                "enqueue trackId=$trackId priority=$priority isDownload=$isDownload result=inserted",
            )
            signalWork()
        }
    }

    /**
     * Single explicit-download primitive (ADR-0197): promote a satisfying cached
     * span in place, else queue a download at [quality] (ceiling URL).
     *
     * Satisfying rule: a completed auto-cache span with a recorded level
     * `stored.rank >= quality.rank` is promoted; a stream-only span
     * (`download_quality = null`) counts as the stream baseline HIGH. An
     * Original request therefore re-fetches stream-only spans.
     */
    suspend fun requestDownload(
        trackId: String,
        url: String,
        quality: DownloadQuality = currentQuality(),
    ): RequestResult {
        val track = trackDao.getTrack(trackId)
        if (track?.isDownloaded == true && cacheService.isPlayableCached(trackId)) {
            // A failed re-download keeps the old pin playable. Retry must
            // re-queue without deleting that file; a completed pin stays a no-op.
            val failedRow = try {
                cacheQueueDao.getByTrackId(trackId)
            } catch (_: Exception) {
                null
            }
            if (failedRow != null &&
                failedRow.isDownload &&
                (failedRow.status == STATUS_FAILED || failedRow.status == STATUS_FAILED_CT)
            ) {
                enqueueInternal(
                    trackId = trackId,
                    url = url,
                    priority = 1,
                    isDownload = true,
                    requestedQuality = quality.key,
                    allowRefetch = true,
                )
                DiagnosticLog.d(
                    "ftpmusic-download",
                    "metric=download_promote trackId=$trackId stored=${track.downloadQuality ?: "unknown"} " +
                        "requested=${quality.key} result=retry_failed",
                )
                return RequestResult.QUEUED
            }
            DiagnosticLog.d("ftpmusic-download", "metric=download_promote trackId=$trackId stored=${track.downloadQuality ?: "unknown"} requested=${quality.key} result=already")
            return RequestResult.PROMOTED
        }
        if (track != null && !track.isDownloaded) {
            // ADR-0197: stream spans written by ExoPlayer don't touch Room, so
            // isAutoCached is false for them. Any complete playable span is a
            // promote candidate with the stream baseline (unknown = High).
            val streamSpan = if (track.isAutoCached) false else cacheService.isPlayableCached(trackId)
            if (track.isAutoCached || streamSpan) {
                val stored = DownloadQuality.fromKeyOrNull(track.downloadQuality)
                val storedLevel = stored ?: DownloadQuality.HIGH
                val satisfies = storedLevel.rank >= quality.rank
                if (satisfies && cacheService.promoteToDownload(trackId, level = quality.key)) {
                    cacheQueueDao.getByTrackId(trackId)?.let {
                        cacheQueueDao.markAsDownload(it.id)
                        cacheQueueDao.updateRequestedQuality(it.id, quality.key)
                    }
                    DiagnosticLog.d(
                        "ftpmusic-download",
                        "metric=download_promote trackId=$trackId stored=${stored?.key ?: "unknown"} requested=${quality.key} result=promoted",
                    )
                    return RequestResult.PROMOTED
                }
                // Below the requested ceiling → re-fetch at the requested level.
                enqueueInternal(
                    trackId = trackId,
                    url = url,
                    priority = 1,
                    isDownload = true,
                    requestedQuality = quality.key,
                    allowRefetch = true,
                )
                DiagnosticLog.d(
                    "ftpmusic-download",
                    "metric=download_promote trackId=$trackId stored=${stored?.key ?: "unknown"} requested=${quality.key} result=refetch",
                )
                return RequestResult.QUEUED
            }
        }
        enqueueInternal(
            trackId = trackId,
            url = url,
            priority = 1,
            isDownload = true,
            requestedQuality = quality.key,
            allowRefetch = true,
        )
        // A completed download below/above the requested level (or a stale
        // completed row with no playable span) reset the row to pending; a
        // completed download that already matches stays terminal.
        val row = cacheQueueDao.getByTrackId(trackId)
        return if (track?.isDownloaded == true && row?.status == "completed") {
            RequestResult.PROMOTED
        } else {
            RequestResult.QUEUED
        }
    }

    /**
     * Re-download an existing download at [quality] (ADR-0197 Q2). The tracks
     * row is left untouched so the old file stays playable until the worker's
     * importIntoCache succeeds (a playing span returns LOCKED/BUSY → retry).
     */
    suspend fun redownload(trackId: String, url: String, quality: DownloadQuality) {
        val existing = cacheQueueDao.getByTrackId(trackId)
        if (existing != null) {
            cacheQueueDao.resetForDownload(
                id = existing.id,
                priority = 1,
                quality = quality.key,
                url = url,
                now = System.currentTimeMillis(),
            )
        } else {
            val inserted = cacheQueueDao.insertIgnore(
                CacheQueueItemEntity(
                    trackId = trackId,
                    remoteUrl = url,
                    priority = 1,
                    isDownload = true,
                    requestedQuality = quality.key,
                ),
            )
            if (inserted == -1L) {
                // Concurrent enqueue won the race — apply the re-download to that row.
                cacheQueueDao.getByTrackId(trackId)?.let { winner ->
                    cacheQueueDao.resetForDownload(
                        id = winner.id,
                        priority = 1,
                        quality = quality.key,
                        url = url,
                        now = System.currentTimeMillis(),
                    )
                    if (!winner.isDownload) cacheQueueDao.markAsDownload(winner.id)
                }
            }
        }
        DiagnosticLog.d(
            "ftpmusic-download",
            "metric=download_redownload trackId=$trackId requested=${quality.key}",
        )
        signalWork()
    }

    /** Re-download the given ids at [quality] (Settings → Download quality). */
    suspend fun redownloadAll(trackIds: List<String>, quality: DownloadQuality) {
        if (trackIds.isEmpty()) return
        val base = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
        val username = storage.get(SecureStorage.KEY_USERNAME) ?: ""
        val password = storage.get(SecureStorage.KEY_PASSWORD) ?: ""
        DiagnosticLog.d(
            "ftpmusic-download",
            "metric=download_redownload started=${trackIds.size} requested=${quality.key}",
        )
        for (id in trackIds) {
            val url = authHelper.buildStreamUrl(
                base,
                id,
                username,
                password,
                maxBitRate = quality.maxBitRate,
            )
            redownload(id, url, quality)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun workerLoop() {
        while (isRunning) {
            // Refresh transport each tick — stale wifiOrEthernet must not leak pri0
            // bytes on cellular LOCAL_ONLY (ADR-0105/0106).
            try {
                NetworkPolicyState.updateTransport(connectivity)
            } catch (_: Exception) {
                // Unit tests / missing ConnectivityManager — keep last snapshot.
            }
            // Offline / cellular LOCAL_ONLY: no download bytes.
            // isOfflineEnabled is mock-friendly (isQueueEnabled aliases it on the real class).
            if (offlineModeManager.isOfflineEnabled() || NetworkPolicyState.isCellularHardLocal()) {
                delay(1000)
                continue
            }
            // Priority 0 (play-queue urgent) — OK on cellular MINIMAL/AUTO_CACHE.
            var item = if (NetworkPolicyState.allowsDownloadPriority(0)) {
                cacheQueueDao.getNextPendingByPriority(0)
            } else {
                null
            }
            // Pri 1/2 need battery + transport constraints + cellular policy.
            if (item == null && checkConstraints()) {
                if (NetworkPolicyState.allowsDownloadPriority(1)) {
                    item = cacheQueueDao.getNextPendingByPriority(1)
                }
                if (item == null && NetworkPolicyState.allowsDownloadPriority(2)) {
                    item = cacheQueueDao.getNextPendingByPriority(2)
                }
            }
            if (item == null) {
                // ADR-0165: constraint-/policy-blocked with pending pri1/2 work
                // polls at 1s so clearing battery/Wi‑Fi wakes without waiting
                // the empty-queue 60s signal. Truly empty queue keeps the long wait.
                val pendingPri12 = cacheQueueDao.getNextPendingByPriority(1) != null ||
                    cacheQueueDao.getNextPendingByPriority(2) != null
                if (pendingPri12) {
                    delay(1000)
                } else {
                    withTimeoutOrNull(60_000L) { workSignal.receive() }
                }
                continue
            }

            cacheQueueDao.updateStatus(item.id, "processing")
            // Capture the value: the loop variable is reassigned on the next
            // iteration — launching with `item!!` would let a fast loop hand
            // coroutines the WRONG row (stale or advanced item).
            val itemToDownload = item
            scope.launch {
                downloadSemaphore.acquire()
                try {
                    downloadItem(itemToDownload)
                } finally {
                    downloadSemaphore.release()
                }
            }
        }
    }

    private fun checkConstraints(): Boolean {
        // Software offline mode blocks all downloads — local-first contract.
        if (offlineModeManager.isOfflineEnabled()) return false
        if (NetworkPolicyState.isCellularHardLocal()) return false
        try {
            val net = connectivity.activeNetwork ?: return false
            val caps = connectivity.getNetworkCapabilities(net) ?: return false
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
            val onWifiOrEth = NetworkTransportPolicy.isWifiOrEthernet(caps)
            // Cellular pri1/2 only when AUTO_CACHE (MINIMAL/LOCAL_ONLY blocked upstream).
            if (!onWifiOrEth && NetworkPolicyState.cellularMediaPolicy != CellularMediaPolicy.AUTO_CACHE) {
                return false
            }
            if (!allowMobileData && !onWifiOrEth) {
                return false
            }
        } catch (_: Exception) {
            return false
        }
        // Battery check
        try {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (level < 20 && !bm.isCharging) return false
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-download", "Failed: " + e.message)
        }
        return true
    }

    /**
     * Pure metric classifier (ADR-0197 §2.7): `redownload` replaces a completed
     * download, `refetch` replaces an auto-cached span, else `download`.
     */
    internal fun classifyDownloadPath(isDownload: Boolean, wasDownloaded: Boolean, wasAutoCached: Boolean): String = when {
        isDownload && wasDownloaded -> "redownload"
        isDownload && !wasDownloaded && wasAutoCached -> "refetch"
        else -> "download"
    }

    private suspend fun downloadItem(item: CacheQueueItemEntity) {
        // Row id in the temp name: even though track_id is unique, two retries
        // of the same row must never share a file mid-write.
        val tmpFile = java.io.File(cacheService.tempDirectory, "${item.trackId}.${item.id}.tmp")
        val trackBefore = try {
            trackDao.getTrack(item.trackId)
        } catch (_: Exception) {
            null
        }
        // Idempotent per-row: the resolved level is captured at item start so a
        // mid-flight settings change does not alter this transfer's level.
        // 2.10.2 in-flight downloads queued at the 320 stream ceiling. A null
        // requested_quality is that High baseline, not the live Original default.
        val requestedLevel = item.requestedQuality ?: DownloadQuality.HIGH.key
        val requestedPath = classifyDownloadPath(
            isDownload = item.isDownload || trackBefore?.isDownloaded == true,
            wasDownloaded = trackBefore?.isDownloaded == true,
            wasAutoCached = trackBefore?.isAutoCached == true && trackBefore.isDownloaded.not(),
        )
        try {
            val request = okhttp3.Request.Builder().url(item.remoteUrl).build()
            downloadClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    failOrRetarget(item, "http_${response.code}", requestedLevel, requestedPath)
                    return
                }
                val body = response.body
                if (body == null) {
                    // Don't leave the item stuck in "processing"
                    failOrRetarget(item, "empty_body", requestedLevel, requestedPath)
                    return
                }
                val contentType = response.header("Content-Type")
                if (!AudioCacheValidation.isAcceptableStreamContentType(contentType)) {
                    // ADR-0117: JSON/XML/error CT is sticky server-side — no short retry.
                    val err = summarizeSubsonicError(body)
                    android.util.Log.w(
                        "ftpmusic-download",
                        "[worker] reject Content-Type=$contentType code=${response.code} for ${item.trackId}",
                    )
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                        "ftpmusic-download",
                        "worker reject trackId=${item.trackId} contentType=$contentType " +
                            "code=${response.code} errCode=${err.first} errMsg=${err.second}",
                    )
                    failOrRetarget(
                        item,
                        "non_audio_content_type",
                        requestedLevel,
                        requestedPath,
                        terminal = true,
                    )
                    return
                }
                val totalLen = body.contentLength()
                cacheQueueDao.updateProgress(item.id, 0, totalLen)

                var downloaded = 0L
                java.io.FileOutputStream(tmpFile).use { out ->
                    val source = body.source()
                    val buf = Buffer()
                    while (source.read(buf, 8192) != -1L) {
                        val chunk = buf.readByteArray()
                        out.write(chunk)
                        downloaded += chunk.size
                        if (downloaded % (256 * 1024) < 8192) {
                            cacheQueueDao.updateProgress(item.id, downloaded, totalLen)
                        }
                    }
                }
                cacheQueueDao.updateProgress(item.id, downloaded, totalLen)
                // The row may have been upgraded/re-pinned while this transfer
                // was in flight (e.g. prefetch → Original download). Never import
                // bytes fetched for the old request as the new request's result.
                val currentRow = cacheQueueDao.getByTrackId(item.trackId)
                if (currentRow != null && requestChanged(currentRow, item)) {
                    requeueRetarget(item)
                    return
                }
                // Re-read isDownload — user may have tapped Download while transfer was in flight
                val isDownloadNow = item.isDownload || (currentRow?.isDownload ?: false)
                val storedFormat = AudioCacheValidation.codecOf(tmpFile)
                val outcome = cacheService.writeCachedTrackFromFileDetailed(
                    item.trackId,
                    tmpFile,
                    isDownload = isDownloadNow,
                    requestedQuality = requestedLevel,
                )
                if (outcome.isSuccess()) {
                    // Compare-and-set: a re-pin during or after import must not
                    // mark the new request completed with the old transfer.
                    val afterImport = cacheQueueDao.getByTrackId(item.trackId)
                    if (afterImport != null && !transferMatches(afterImport, item)) {
                        requeueRetarget(item)
                        return
                    }
                    cacheQueueDao.updateStatus(item.id, "completed")
                    android.util.Log.d("ftpmusic-download", "[worker] completed: ${item.trackId} (${downloaded}B)")
                    val durationMs = (System.currentTimeMillis() - item.createdAt).coerceAtLeast(0L)
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-download",
                        "metric=download_completed trackId=${item.trackId} requested=$requestedLevel " +
                            "stored=${storedFormat ?: "unknown"} bytes=$downloaded durationMs=$durationMs path=$requestedPath",
                    )
                } else {
                    android.util.Log.w(
                        "ftpmusic-download",
                        "[worker] cache write failed for ${item.trackId} (${outcome.reason()}) — will retry",
                    )
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                        "ftpmusic-download",
                        "worker write fail trackId=${item.trackId} priority=${item.priority} " +
                            "reason=${outcome.reason()} bytes=$downloaded attempt=${item.retryCount + 1}/$MAX_RETRIES",
                    )
                    failOrRetarget(item, outcome.reason(), requestedLevel, requestedPath)
                }
            }
        } catch (e: Exception) {
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-download",
                "worker fail trackId=${item.trackId} err=${e.javaClass.simpleName}",
                e,
            )
            failOrRetarget(item, "exception_${e.javaClass.simpleName}", requestedLevel, requestedPath)
        } finally {
            // writeCachedTrackFromFile consumes the file on success — anything
            // left behind here is a failed/partial download
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    /**
     * Peek Subsonic/Navidrome error fields only — no raw JSON paths in Share
     * diagnostics (ADR-0117 amendment). Returns (errCode, errMsg).
     */
    internal fun summarizeSubsonicError(body: okhttp3.ResponseBody): Pair<String, String> = try {
        val peek = body.source().peek()
        val raw = peek.readByteString(512).utf8()
        summarizeSubsonicErrorText(raw)
    } catch (_: Exception) {
        "unreadable" to "unreadable"
    }

    /** Pure parser for unit tests. */
    internal fun summarizeSubsonicErrorText(raw: String): Pair<String, String> {
        val sample = raw.replace('\n', ' ').replace('\r', ' ').trim()
        if (sample.isEmpty()) return "empty" to "empty"
        val code = Regex(""""code"\s*:\s*(\d+)""").find(sample)?.groupValues?.get(1)
            ?: Regex("""code=["']?(\d+)""").find(sample)?.groupValues?.get(1)
            ?: "unknown"
        val msg = Regex(""""message"\s*:\s*"([^"]{1,80})""")
            .find(sample)?.groupValues?.get(1)
            ?: Regex("""message=["']([^"']{1,80})""")
                .find(sample)?.groupValues?.get(1)
            ?: "non_audio"
        val scrubbed = msg.replace(Regex("""https?://\S+""", RegexOption.IGNORE_CASE), "<url>")
        return code to scrubbed
    }

    /** True when the queue row now points at a different transfer than [item]. */
    private fun requestChanged(row: CacheQueueItemEntity, item: CacheQueueItemEntity): Boolean =
        row.status == "processing" && !transferMatches(row, item)

    /** URL + requested quality still describe the in-flight transfer. */
    private fun transferMatches(row: CacheQueueItemEntity, item: CacheQueueItemEntity): Boolean =
        row.remoteUrl == item.remoteUrl &&
            (row.requestedQuality ?: "") == (item.requestedQuality ?: "")

    private suspend fun requeueRetarget(item: CacheQueueItemEntity) {
        cacheQueueDao.updateStatus(item.id, "pending")
        DiagnosticLog.d(
            "ftpmusic-download",
            "worker retarget trackId=${item.trackId} result=requeue",
        )
        signalWork()
    }

    /**
     * Every [downloadItem] exit re-reads the row. A mid-flight re-pin keeps the
     * new request pending instead of applying the stale transfer's failure.
     */
    private suspend fun failOrRetarget(
        item: CacheQueueItemEntity,
        reason: String,
        requested: String,
        path: String,
        terminal: Boolean = false,
    ) {
        val current = try {
            cacheQueueDao.getByTrackId(item.trackId)
        } catch (_: Exception) {
            null
        }
        if (current != null && requestChanged(current, item)) {
            requeueRetarget(item)
            return
        }
        if (terminal) {
            failTerminal(item, requested, path)
        } else {
            handleRetry(item, reason, requested, path)
        }
    }

    private suspend fun failTerminal(item: CacheQueueItemEntity, requested: String = "unknown", path: String = "download") {
        cacheQueueDao.updateStatus(item.id, STATUS_FAILED_CT)
        StickyUnplayableRegistry.mark(item.trackId)
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
            "ftpmusic-download",
            "worker terminal trackId=${item.trackId} priority=${item.priority} " +
                "requested=$requested path=$path reason=non_audio_content_type",
        )
    }

    private suspend fun handleRetry(
        item: CacheQueueItemEntity,
        reason: String,
        requested: String = item.requestedQuality ?: "unknown",
        path: String = "download",
    ) {
        val nextRetry = item.retryCount + 1
        cacheQueueDao.updateRetryCount(item.id, nextRetry)
        if (nextRetry < MAX_RETRIES) {
            // Exponential backoff: 1s, 2s, 4s max
            if (nextRetry > 0) {
                delay(minOf(1000L * (1 shl (nextRetry - 1)), 8000L))
            }
            // Reset to pending — wake idle waiter (or next 60s timeout).
            cacheQueueDao.updateStatus(item.id, "pending")
            signalWork()
        } else {
            cacheQueueDao.updateStatus(item.id, STATUS_FAILED)
            // N3: exhaustion used to be silent. The row is terminal and invisible
            // (failed rows re-arm only while retryCount < MAX_RETRIES).
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-download",
                "worker terminal trackId=${item.trackId} priority=${item.priority} " +
                    "requested=$requested path=$path " +
                    "reason=retry_exhausted attempts=$MAX_RETRIES last=$reason",
            )
        }
    }
}
