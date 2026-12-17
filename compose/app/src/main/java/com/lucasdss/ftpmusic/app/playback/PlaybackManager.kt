package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.MediaItem
import com.google.gson.Gson
import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.QueueJournalDao
import com.lucasdss.ftpmusic.app.data.db.QueueJournalEntity
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.party.PartyActiveFence
import com.lucasdss.ftpmusic.app.party.PartyApplyPolicy
import com.lucasdss.ftpmusic.app.party.PartyHostCommander
import com.lucasdss.ftpmusic.app.party.PartySessionMirror
import com.lucasdss.ftpmusic.app.util.MimeTypeResolver
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * CP-7: cap on autoplay-stamped CONTEXT rows in the merged queue. CP bursts are
 * 10–20 tracks, so 50 keeps 2–3 bursts of headroom while bounding Room writes,
 * restore time, and Up Next noise (ADR-0053 amendment).
 */
internal const val CONTINUOUS_PLAY_AUTOPLAY_CAP = 50

/**
 * Merged indices of autoplay rows to evict so that
 * `existingAutoplay + incoming <= cap`. Ascending (oldest first) so callers can
 * remove descending without index drift. The currently playing row is never
 * evicted: [protectedEntryId] wins, then [protectedIndex] for legacy rows
 * without a stamped id, then [protectedMediaId]. Index precedence avoids
 * protecting the wrong copy when the same media id appears twice.
 */
internal fun autoplayEvictionIndices(
    merged: List<MediaItem>,
    incoming: Int,
    protectedEntryId: Int,
    protectedMediaId: String?,
    protectedIndex: Int = -1,
    cap: Int = CONTINUOUS_PLAY_AUTOPLAY_CAP,
): List<Int> {
    if (cap <= 0) return emptyList()
    val autoplayIndices = merged.indices.filter { merged[it].isAutoplay() }
    var overflow = autoplayIndices.size + incoming - cap
    if (overflow <= 0) return emptyList()
    val evictions = ArrayList<Int>(overflow)
    for (index in autoplayIndices) {
        if (overflow == 0) break
        val item = merged[index]
        val isProtected = when {
            protectedEntryId > 0 -> item.queueEntryId() == protectedEntryId
            protectedIndex >= 0 -> index == protectedIndex
            protectedMediaId != null -> item.mediaId == protectedMediaId
            else -> false
        }
        if (isProtected) continue
        evictions.add(index)
        overflow--
    }
    return evictions
}

/**
 * Centralizes playback commands: play album, shuffle album, play single track, add to queue.
 * Builds MediaItems from Track objects + pre-built stream URLs,
 * delegates to QueueManager.
 */
@Singleton
class PlaybackManager @Inject constructor(
    private val queueManager: QueueManager,
    private val persistenceManager: QueuePersistenceManager,
    private val offlineModeManager: OfflineModeManager,
    private val downloadManager: DownloadManager,
    private val castPreferences: CastPreferences,
    private val appContext: android.app.Application,
    private val queueJournalDao: QueueJournalDao,
    private val dualQueue: DualQueueManager,
    private val optimist: OptimisticQueueDelegate,
    private val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage? = null,
    private val partyFence: PartyActiveFence = PartyActiveFence(),
    private val partyCommander: PartyHostCommander? = null,
    private val partyMirror: PartySessionMirror? = null,
) {
    // Secondary constructor without scope (for tests that don't need custom scope)
    constructor(
        queueManager: QueueManager,
        persistenceManager: QueuePersistenceManager,
        offlineModeManager: OfflineModeManager,
        downloadManager: DownloadManager,
        castPreferences: CastPreferences,
        appContext: android.app.Application,
        queueJournalDao: QueueJournalDao,
    ) : this(
        queueManager,
        persistenceManager,
        offlineModeManager,
        downloadManager,
        castPreferences,
        appContext,
        queueJournalDao,
        newDualQueuePair(),
    )

    // Secondary constructor with scope — defaults to IO
    constructor(
        queueManager: QueueManager,
        persistenceManager: QueuePersistenceManager,
        offlineModeManager: OfflineModeManager,
        downloadManager: DownloadManager,
        castPreferences: CastPreferences,
        appContext: android.app.Application,
        queueJournalDao: QueueJournalDao,
        scope: CoroutineScope,
    ) : this(
        queueManager,
        persistenceManager,
        offlineModeManager,
        downloadManager,
        castPreferences,
        appContext,
        queueJournalDao,
        newDualQueuePair(),
    ) {
        this.scope = scope
    }

    /**
     * Test constructors must pair the [dualQueue] and [optimist] on ONE
     * [DualQueueManager] instance — a separate instance per field would make
     * `optimist` mutate a queue the manager never reads, silently dropping
     * priority-queue mutations (addToQueue) in every test-built manager.
     */
    private constructor(
        queueManager: QueueManager,
        persistenceManager: QueuePersistenceManager,
        offlineModeManager: OfflineModeManager,
        downloadManager: DownloadManager,
        castPreferences: CastPreferences,
        appContext: android.app.Application,
        queueJournalDao: QueueJournalDao,
        queuePair: Pair<DualQueueManager, OptimisticQueueDelegate>,
    ) : this(
        queueManager, persistenceManager, offlineModeManager,
        downloadManager, castPreferences, appContext, queueJournalDao,
        queuePair.first, queuePair.second,
    )

    private companion object {
        const val LOCAL_QUEUE_ADOPT_SUPPRESS_MS = 1_000L
        const val PREFETCH_COALESCE_MS = 2_000L

        fun newDualQueuePair(): Pair<DualQueueManager, OptimisticQueueDelegate> {
            val dualQueue = DualQueueManager()
            return dualQueue to OptimisticQueueDelegate(dualQueue)
        }
    }

    private var scope = CoroutineScope(Dispatchers.IO)

    /**
     * F2: coalesce the explicit warm pass (`playAlbum`/`shuffleAlbum`/
     * `restoreQueue`) with the `onMediaItemTransition` re-warm. Without this the
     * same queue start runs the prefetch loop twice (23 enqueue calls for 13
     * tracks in the 2026-10-31 diagnostics export).
     */
    private val prefetchLock = Any()

    /** False until the first pass, so a key that hashes to 0 still warms. */
    @Volatile private var hasWarmed: Boolean = false

    @Volatile private var lastWarmKey: Int = 0

    @Volatile private var lastWarmAtMs: Long = 0L

    @Volatile
    var journalCap: Int = 100
        private set

    /**
     * Suppress Auto Dual-adopt after local Dual→player sync (ADR-0132).
     * Prevents PLAYLIST_CHANGED mid-setMediaItems from wiping PRIORITY/LATE.
     */
    @Volatile
    private var suppressExternalAdoptUntilElapsedMs: Long = 0L

    /** Elapsed realtime for adopt suppress — injectable for unit tests. */
    @Volatile
    internal var elapsedRealtimeMs: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    private val _continuousPlayEnabled = MutableStateFlow(true)

    /** Reactive Continuous Play flag for UI (settings master). */
    val continuousPlayEnabledFlow: StateFlow<Boolean> = _continuousPlayEnabled.asStateFlow()
    val continuousPlayEnabled: Boolean
        get() = _continuousPlayEnabled.value

    /**
     * Per-context Autoplay (Queue / Now Playing kill switch). Re-inits from
     * master on each new album/playlist/shuffle/mix start. Does not rewrite
     * [continuousPlayEnabled].
     */
    private val _sessionAutoplayEnabled = MutableStateFlow(true)
    val sessionAutoplayEnabledFlow: StateFlow<Boolean> = _sessionAutoplayEnabled.asStateFlow()
    val sessionAutoplayEnabled: Boolean
        get() = _sessionAutoplayEnabled.value

    /**
     * Bumped when session/master Autoplay is disabled so in-flight CP loads
     * drop their append on Main.
     */
    @Volatile
    var continuousPlayEpoch: Int = 0
        private set

    private val gson = Gson()

    /** Callback for bi-directional sync: local queue changes → Cast receiver during Cast. */
    @Volatile
    var castQueueListener: ((CastQueueAction) -> Unit)? = null

    /**
     * Receiver `currentItemId` while casting. Null reads CastSession media status.
     * Tests stub this so a canonical −1 playhead can still map to a Dual index.
     * Return null or [com.google.android.gms.cast.MediaQueueItem.INVALID_ITEM_ID]
     * when the receiver playhead is unknown.
     */
    @Volatile
    var castReceiverItemId: (() -> Int?)? = null

    /**
     * Dual [queueEntryId] for a receiver-assigned itemId after insert-without-
     * itemId (`customData.entryId`). MediaService wires MediaQueue lookup;
     * tests stub the hint directly.
     */
    @Volatile
    var castEntryIdHint: ((receiverItemId: Int) -> Int?)? = null

    /**
     * Cast receiver approximate stream position while casting. MediaService
     * wires RemoteMediaClient; without it, Exo position is used (not CastPlayer).
     */
    @Volatile
    var castApproxPositionMs: (() -> Long?)? = null

    /** Canonical queue size — reads directly from Player. */
    val queueSize: Int get() = PlayerHolder.player?.mediaItemCount ?: 0

    /** Size of the priority queue (Play Next + manual_end Add to Queue). */
    val priorityQueueSize: Int get() = dualQueue.prioritySize

    /** Size of the LATE band (session_end Add to Queue). */
    val lateQueueSize: Int get() = dualQueue.lateSize

    /** Size of the context queue (the album/playlist/mix being played). */
    val contextSize: Int get() = dualQueue.contextSize

    /** Human label for the context (album / playlist / mix name), if set. */
    val contextSource: String? get() = dualQueue.contextSource

    /**
     * Per-merged-index user-queue flags (PRIORITY or LATE) for Room / Clear.
     * Sheet sectioning uses [isLateFlags] to split Next in Queue vs Queued later.
     */
    fun isPriorityFlags(): List<Boolean> = dualQueue.isUserQueueFlags()

    /** Per-merged-index LATE flags (ADR-0135 session_end Add to Queue). */
    fun isLateFlags(): List<Boolean> = dualQueue.isLateFlags()

    /** Current Add to Queue placement from user setting (default MANUAL_END). */
    fun addToQueuePlacement(): AddToQueuePlacement = AddToQueuePlacement.fromKey(
        storage?.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_ADD_TO_QUEUE_PLACEMENT),
    )

    fun entryIds(): List<Int> = dualQueue.entryIds()

    fun peekNextEntryId(): Int = dualQueue.peekNextEntryId()

    /** Merged DualQueue size (context + priority) — authoritative phone queue length. */
    val dualQueueSize: Int get() = dualQueue.size

    /** Canonical Dual index of the active track (Cast-safe). ADR-0095. */
    fun currentQueueIndex(): Int = currentCanonicalIndex()

    /** Media ids currently in Dual — for CP de-dupe while CastPlayer timeline is stale. */
    fun currentQueueMediaIds(): Set<String> = dualQueue.getMerged().mapNotNull { it.mediaId }.toSet()

    /** Merged Dual MediaItems (entry ids intact) for Auto queue-track seek (ADR-0138). */
    fun mergedMediaItems(): List<MediaItem> = dualQueue.getMerged()

    fun indexOfQueueEntry(entryId: Int): Int = dualQueue.getMerged().indexOfFirst { it.queueEntryId() == entryId }

    /**
     * Up-Next snapshot for Auto browse Queue (ADR-0138). Call on main.
     * Rows are merge indices strictly after [currentQueueIndex].
     */
    fun autoQueueBrowseSnapshot(): AutoQueueBrowseSnapshot {
        val merged = dualQueue.getMerged()
        val current = currentCanonicalIndex()
        val priorityFlags = dualQueue.isUserQueueFlags()
        val lateFlags = dualQueue.isLateFlags()
        val rows = merged.mapIndexedNotNull { index, item ->
            if (index <= current) return@mapIndexedNotNull null
            val isLate = lateFlags.getOrElse(index) { false }
            val isPriority = priorityFlags.getOrElse(index) { false } && !isLate
            item.toAutoQueueBrowseRow(
                isPriority = isPriority,
                isLate = isLate,
                isAutoplay = item.isAutoplay(),
            )
        }
        return AutoQueueBrowseSnapshot(
            revision = QueueRevisionTracker.revision.value,
            currentIndex = current,
            rows = rows,
        )
    }

    // ── Journal coverage (CP-1) ──────────────────────────────────────────────

    // Journal-only context metadata. Passing this records a queue_journal row
    // without the Priority-clearing side effect of sourceType on playAlbum /
    // shuffleAlbum (CP-12). sourceName keeps its display role.
    data class JournalSource(val type: String, val id: String, val name: String? = null)

    /** Explicit [journalSource] wins; legacy `sourceType`/`sourceId` still journal. */
    private fun resolveJournalSource(
        sourceType: String?,
        sourceId: String?,
        sourceName: String?,
        journalSource: JournalSource?,
    ): JournalSource? {
        journalSource?.takeIf { it.type.isNotBlank() && it.id.isNotBlank() }?.let { return it }
        return if (!sourceType.isNullOrBlank() && !sourceId.isNullOrBlank()) {
            JournalSource(sourceType, sourceId, sourceName)
        } else {
            null
        }
    }

    // ── Overwrite protection ─────────────────────────────────────────────────
    data class PendingPlayback(
        val tracks: List<Track>,
        val urls: List<String>,
        val startIndex: Int = 0,
        val sourceType: String? = null,
        val sourceId: String? = null,
        val sourceName: String? = null,
        val shuffled: Boolean = false,
    )

    @Volatile
    var pendingPlayback: PendingPlayback? = null
        private set

    /** Current overwrite behavior from user setting (default ASK). */
    fun overwriteBehavior(): OverwriteBehavior = OverwriteBehavior.fromKey(
        storage?.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_QUEUE_OVERWRITE_BEHAVIOR),
    )

    /** Check if priority queue has items to protect. Returns true if start was immediate, false if blocked. */
    fun tryStartContext(
        tracks: List<Track>,
        urls: List<String>,
        startIndex: Int = 0,
        sourceType: String? = null,
        sourceId: String? = null,
        sourceName: String? = null,
    ): Boolean {
        val hasPriority = dualQueue.userQueueSize > 0
        when (overwriteBehavior()) {
            // CLEAN: never ask — always clear priority and play the new context.
            OverwriteBehavior.CLEAN -> {
                dualQueue.clearPriority()
                playAlbum(
                    tracks,
                    urls,
                    startIndex,
                    sourceType = sourceType,
                    sourceId = sourceId,
                    sourceName = sourceName,
                )
                return true
            }

            // PUSH: play the new context FIRST, preserve the old queue AFTER it.
            OverwriteBehavior.PUSH -> {
                pushContext(tracks, urls, startIndex, sourceType, sourceId, sourceName)
                return true
            }

            // ASK (default): block when priority has items so the user can choose.
            OverwriteBehavior.ASK -> {
                if (hasPriority) {
                    pendingPlayback = PendingPlayback(tracks, urls, startIndex, sourceType, sourceId, sourceName)
                    return false
                }
                playAlbum(
                    tracks,
                    urls,
                    startIndex,
                    sourceType = sourceType,
                    sourceId = sourceId,
                    sourceName = sourceName,
                )
                return true
            }
        }
    }

    /**
     * Shuffle variant of [tryStartContext]: same Ask/Clean/Push semantics, but
     * the new context plays in shuffled order.
     */
    fun tryShuffleContext(
        tracks: List<Track>,
        urls: List<String>,
        sourceType: String? = null,
        sourceId: String? = null,
        sourceName: String? = null,
    ): Boolean {
        val hasPriority = dualQueue.userQueueSize > 0
        when (overwriteBehavior()) {
            OverwriteBehavior.CLEAN -> {
                dualQueue.clearPriority()
                shuffleAlbum(tracks, urls, sourceType = sourceType, sourceId = sourceId, sourceName = sourceName)
                return true
            }

            OverwriteBehavior.PUSH -> {
                pushContext(tracks, urls, 0, sourceType, sourceId, sourceName, shuffled = true)
                return true
            }

            OverwriteBehavior.ASK -> {
                if (hasPriority) {
                    pendingPlayback =
                        PendingPlayback(tracks, urls, 0, sourceType, sourceId, sourceName, shuffled = true)
                    return false
                }
                shuffleAlbum(tracks, urls, sourceType = sourceType, sourceId = sourceId, sourceName = sourceName)
                return true
            }
        }
    }

    /**
     * PUSH behavior: the new context becomes the queue head, and the CURRENT
     * merged queue (old context + priority) is preserved and plays AFTER it.
     * Tracks already present in the new context are deduplicated (by id) so a
     * repeated "Push" of the same album does not grow the queue unboundedly.
     * When [shuffled] is true the pushed context is randomized first.
     */
    fun pushContext(
        tracks: List<Track>,
        urls: List<String>,
        startIndex: Int = 0,
        sourceType: String? = null,
        sourceId: String? = null,
        sourceName: String? = null,
        shuffled: Boolean = false,
    ) {
        val (alignedTracks, alignedUrls) = alignedTracksAndUrls(tracks, urls, "pushContext")
        if (alignedTracks.isEmpty()) return
        resetSessionAutoplayFromMaster()
        val existingMerged = dualQueue.getMerged()
        val existingIds = existingMerged.mapNotNull { it.mediaId.takeIf { id -> id.isNotEmpty() } }.toSet()
        var items = buildMediaItems(alignedTracks, alignedUrls)
        if (shuffled) items = items.shuffled()
        val si = startIndex.coerceIn(0, alignedTracks.lastIndex)

        optimist.snapshot()
        // New context = the pushed tracks (dedup against existing queue by id).
        val dedupedItems = items.filter { it.mediaId !in existingIds }
        dualQueue.setContextWithSource(
            if (dedupedItems.isEmpty()) items else dedupedItems,
            sourceName ?: "this queue",
        )
        // Preserve the old merged queue AFTER the new context (as priority).
        dualQueue.clearPriority()
        existingMerged.forEach { dualQueue.addToQueue(it) }
        val merged = dualQueue.getMerged()
        playMergedQueue(merged, if (si < dualQueue.contextSize) si else 0)
        updateLoudnessAlbumContext(sourceType)
        if (sourceType != null && sourceId != null) {
            journalQueue(sourceType, sourceId, sourceName, alignedTracks.map { it.id }, si)
        }
        emitClearAndPlayOrCommit(merged, si)
    }

    /** Resolve a blocked context start: clear priority and play, or keep priority and discard. */
    fun resolveOverwrite(clearAndPlay: Boolean) {
        val pending = pendingPlayback ?: return
        pendingPlayback = null
        if (clearAndPlay) {
            dualQueue.clearPriority()
        }
        // If user chose to keep the queue, don't start the new context — just discard
        if (!clearAndPlay) return
        if (pending.shuffled) {
            shuffleAlbum(
                pending.tracks,
                pending.urls,
                sourceType = pending.sourceType,
                sourceId = pending.sourceId,
                sourceName = pending.sourceName,
            )
        } else {
            playAlbum(
                pending.tracks,
                pending.urls,
                pending.startIndex,
                sourceType = pending.sourceType,
                sourceId = pending.sourceId,
                sourceName = pending.sourceName,
            )
        }
    }

    @Volatile
    var onOverwriteRequired: ((String) -> Unit)? = null

    fun setJournalCap(cap: Int) {
        journalCap = cap.coerceIn(10, 500)
    }

    fun setContinuousPlayEnabled(enabled: Boolean) {
        _continuousPlayEnabled.value = enabled
        if (!enabled) {
            setSessionAutoplayEnabled(false)
        }
    }

    /**
     * Queue kill switch for the current context. Master OFF blocks enabling.
     * Turning OFF clears the Autoplay tail and invalidates in-flight CP loads.
     */
    fun setSessionAutoplayEnabled(enabled: Boolean) {
        val next = if (enabled) _continuousPlayEnabled.value else false
        if (_sessionAutoplayEnabled.value == next) {
            persistSessionAutoplay(next)
            return
        }
        _sessionAutoplayEnabled.value = next
        continuousPlayEpoch++
        persistSessionAutoplay(next)
        if (!next) clearAutoplayQueue()
    }

    /**
     * New album/playlist/shuffle/mix — session follows Settings master (market ON default).
     * Always bumps [continuousPlayEpoch] so in-flight CP loads cannot append onto the
     * replaced queue even when the session flag value is unchanged (C2).
     */
    fun resetSessionAutoplayFromMaster() {
        continuousPlayEpoch++
        val master = _continuousPlayEnabled.value
        _sessionAutoplayEnabled.value = master
        persistSessionAutoplay(master)
    }

    /** True when Party fence blocks Dual mutations (host CAS / SSE apply only). */
    fun blocksNativeQueueMutation(): Boolean = partyBlocksNative()

    /** Restore session flag after process death (before/with queue restore). */
    fun hydrateSessionAutoplay(enabled: Boolean) {
        val next = if (enabled) _continuousPlayEnabled.value else false
        _sessionAutoplayEnabled.value = next
    }

    private fun persistSessionAutoplay(enabled: Boolean) {
        storage?.put(
            com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_SESSION_AUTOPLAY_ENABLED,
            enabled.toString(),
        )
    }

    // Maps trackId → original server URL for queue URL swapping when Cast connects/disconnects
    private val trackInfoMap = mutableMapOf<String, TrackInfo>()

    /** True while URL-only swap is happening — suppress onMediaItemTransition side effects. */
    @Volatile
    var isUrlSwapInProgress = false

    /** Lightweight cached track metadata — available even when Cast device doesn't report it. */
    data class TrackInfo(
        val url: String,
        val localUrl: String,
        val castUrl: String,
        val title: String,
        val artist: String?,
        val album: String?,
        val mimeType: String = "audio/mpeg",
    )

    private fun logWarn(tag: String, msg: String) {
        android.util.Log.w("ftpmusic-playback", "[$tag] $msg")
    }

    private fun requestPlaybackForeground() {
        MediaServiceStartRequest.foregroundRequested = true
        val intent = android.content.Intent(appContext, MediaService::class.java)
        intent.action = MediaServiceStartRequest.ACTION_PLAYBACK
        // minSdk is 26 — startForegroundService is always available
        try {
            appContext.startForegroundService(intent)
        } catch (e: Exception) {
            MediaServiceStartRequest.foregroundRequested = false
            // ForegroundServiceStartNotAllowedException (API 31+) when a
            // play action fires while the app is backgrounded — the service
            // will start on the next foreground resume instead.
            android.util.Log.w(
                "ftpmusic-playback",
                "[ensureForeground] startForegroundService failed: ${e.message}",
            )
        }
    }

    /**
     * ADR-0019: user playback must deliver ACTION_PLAYBACK even when a warm
     * PlayerHolder already exists — otherwise a demoted MediaService can be
     * torn down during setMediaItems without FGS reassert. Quiet restore keeps
     * [ensurePlayer] so browsing does not claim idle FGS.
     */
    private fun ensureForegroundForUserPlayback(
        nowMs: Long = android.os.SystemClock.elapsedRealtime(),
    ) {
        // Never coalesce when the player is missing — service must (re)start.
        if (PlayerHolder.player != null &&
            shouldCoalesceUserPlaybackPromote(
                foregroundLive = MediaServiceStartRequest.foregroundLive,
                lastAssertAtMs = MediaServiceStartRequest.lastForegroundAssertAtMs,
                nowMs = nowMs,
            )
        ) {
            return
        }
        requestPlaybackForeground()
    }

    private fun ensurePlayer() {
        if (PlayerHolder.player == null) {
            requestPlaybackForeground()
            // Don't block main thread — service will be ready on next call
        }
    }

    /** Native queue edits are blocked while Web Jam party CAS is SoT. */
    private fun partyBlocksNative(): Boolean = !partyFence.allowNativeMutation()

    private fun toastPartyReplaceBlocked() {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(
                appContext,
                appContext.getString(R.string.player_party_use_spa_queue),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun partyEntryIdAt(index: Int): String? {
        val mirror = partyMirror ?: return null
        val ids = dualQueue.getMerged().map { it.mediaId }
        return mirror.entryIdAtDualIndex(ids, index)
    }

    fun playAlbum(
        tracks: List<Track>,
        streamUrls: List<String>,
        startIndex: Int = 0,
        skipPersistence: Boolean = false,
        sourceType: String? = null,
        sourceId: String? = null,
        sourceName: String? = null,
        journalSource: JournalSource? = null,
    ) {
        if (partyBlocksNative()) {
            toastPartyReplaceBlocked()
            return
        }
        // Promote before Dual/playAll mutate (FGS race with Media3 stop).
        ensureForegroundForUserPlayback()
        val (alignedTracks, alignedUrls) = alignedTracksAndUrls(tracks, streamUrls, "playAlbum")
        if (alignedTracks.isEmpty()) return
        resetSessionAutoplayFromMaster()
        val items = buildMediaItems(alignedTracks, alignedUrls)
        val si = startIndex.coerceIn(0, alignedTracks.lastIndex)

        optimist.snapshot()
        // Dual-queue: set context at startIndex so PRIORITY sits after current (industry).
        if (sourceType != null) dualQueue.clearPriority()
        if (sourceName != null) {
            dualQueue.setContextWithSource(items, sourceName, si)
        } else {
            dualQueue.setContext(items, si)
        }
        val merged = dualQueue.getMerged()
        playMergedQueue(merged, si)
        enqueuePlayQueue(alignedTracks, alignedUrls, si, src = "playAlbum")
        if (!skipPersistence) persistenceSave(alignedTracks, alignedUrls, si, src = "playAlbum")

        val resolved = resolveJournalSource(sourceType, sourceId, sourceName, journalSource)
        updateLoudnessAlbumContext(resolved?.type ?: sourceType)
        resolved?.let { js ->
            journalQueue(js.type, js.id, js.name, alignedTracks.map { it.id }, si)
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "contextStart sourceType=${resolved?.type ?: sourceType ?: "-"} " +
                "sourceId=${resolved?.id ?: sourceId ?: "-"} " +
                "count=${alignedTracks.size} startIdx=$si",
        )

        emitClearAndPlayOrCommit(merged, si)
    }

    /**
     * Restore a persisted queue into the DUAL queue (industry layout).
     * Origin SoT is [isPriorityFlags]. [contextSize] is ignored.
     * Missing flags: treat all CONTEXT; Dual stamps fresh ids.
     *
     * @return true when the dual/Exo queue was rebuilt; false on empty/no-op
     * (callers that skipped a follow-up seek must fall back).
     */
    fun restoreQueue(
        tracks: List<Track>,
        streamUrls: List<String>,
        startIndex: Int = 0,
        @Suppress("UNUSED_PARAMETER") contextSize: Int = -1,
        isPriorityFlags: List<Boolean>? = null,
        entryIds: List<Int>? = null,
        nextEntryId: Int = 0,
        positionMs: Long = 0L,
        isAutoplayFlags: List<Boolean>? = null,
        isLateFlags: List<Boolean>? = null,
        playWhenReady: Boolean = true,
    ): Boolean {
        ensurePlayer()
        val (alignedTracks, alignedUrls) = alignedTracksAndUrls(tracks, streamUrls, "restoreQueue")
        if (alignedTracks.isEmpty()) return false
        val n = alignedTracks.size
        var items = buildMediaItems(alignedTracks, alignedUrls)
        // Prefix-align parallel arrays when tracks/urls were coerced shorter.
        val ids = alignParallelList(entryIds, n, tracks.size)
        if (ids != null) {
            items = items.mapIndexed { i, item ->
                if (ids[i] > 0) item.withQueueEntryId(ids[i]) else item
            }
        }
        val autoplay = alignParallelList(isAutoplayFlags, n, tracks.size)
        if (autoplay != null) {
            items = items.mapIndexed { i, item ->
                if (autoplay[i]) item.withAutoplay(true) else item
            }
        }
        val flags = alignParallelList(isPriorityFlags, n, tracks.size)
        val late = alignParallelList(isLateFlags, n, tracks.size)
            ?: List(n) { false }
        if (flags != null) {
            dualQueue.restoreEntries(
                items.mapIndexed { i, item ->
                    val isPri = flags[i]
                    val isLate = late[i]
                    DualQueueManager.SnapshotEntry(
                        item = item,
                        isContext = !isPri && !isLate,
                        isLate = isLate,
                    )
                },
            )
            dualQueue.alignAnchorToMergedIndex(startIndex.coerceIn(0, items.lastIndex))
        } else {
            dualQueue.setContext(items, startIndex.coerceIn(0, items.lastIndex.coerceAtLeast(0)))
        }
        if (nextEntryId > 0) dualQueue.adoptNextEntryId(nextEntryId)
        val merged = dualQueue.getMerged()
        val requestedIndex = startIndex.coerceIn(0, merged.lastIndex.coerceAtLeast(0))
        // CP-7: older builds persisted an unbounded autoplay tail. Trim on
        // restore so a legacy snapshot can never keep more than the cap in Dual
        // (and, below, in Room). The playing row is protected and remapped by
        // entry id because removals before it shift merged indices.
        val protectedItem = merged.getOrNull(requestedIndex)
        val protectedEntryId = protectedItem?.queueEntryId() ?: 0
        val evictions = autoplayEvictionIndices(
            merged = merged,
            incoming = 0,
            protectedEntryId = protectedEntryId,
            protectedMediaId = protectedItem?.mediaId,
            protectedIndex = requestedIndex,
        )
        for (index in evictions.asReversed()) {
            dualQueue.remove(index)
        }
        val restoredMerged = dualQueue.getMerged()
        val restoredIndex = if (protectedEntryId > 0) {
            restoredMerged.indexOfFirst { it.queueEntryId() == protectedEntryId }
                .takeIf { it >= 0 }
                ?: requestedIndex.coerceIn(0, restoredMerged.lastIndex.coerceAtLeast(0))
        } else {
            requestedIndex.coerceIn(0, restoredMerged.lastIndex.coerceAtLeast(0))
        }
        queueManager.playAll(restoredMerged, restoredIndex, positionMs, playWhenReady = playWhenReady)
        if (evictions.isNotEmpty()) {
            val (trimmedTracks, trimmedUrls) = buildQueueStateFromDual()
            enqueuePlayQueue(trimmedTracks, trimmedUrls, restoredIndex, src = "restoreQueue")
            persistenceSave(trimmedTracks, trimmedUrls, restoredIndex, src = "restoreTrim")
        } else {
            enqueuePlayQueue(alignedTracks, alignedUrls, restoredIndex, src = "restoreQueue")
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "restoreSeat idx=$restoredIndex pos=$positionMs count=${restoredMerged.size}",
        )
        // Session kill switch persisted across death: drop Autoplay if session OFF.
        if (!sessionAutoplayEnabled && isAutoplayFlags().any { it }) {
            clearAutoplayQueue()
        }
        return true
    }

    fun shuffleAlbum(
        tracks: List<Track>,
        streamUrls: List<String>,
        sourceType: String? = null,
        sourceId: String? = null,
        sourceName: String? = null,
        journalSource: JournalSource? = null,
    ) {
        if (partyBlocksNative()) {
            toastPartyReplaceBlocked()
            return
        }
        ensureForegroundForUserPlayback()
        val (alignedTracks, alignedUrls) = alignedTracksAndUrls(tracks, streamUrls, "shuffleAlbum")
        if (alignedTracks.isEmpty()) return
        resetSessionAutoplayFromMaster()
        val items = buildMediaItems(alignedTracks, alignedUrls)
        val shuffled = items.shuffled()

        optimist.snapshot()
        // Dual-queue: set context (shuffled). Clear priority on explicit user-initiated context starts.
        if (sourceType != null) dualQueue.clearPriority()
        if (sourceName != null) {
            dualQueue.setContextWithSource(shuffled, sourceName)
        } else {
            dualQueue.setContext(shuffled)
        }
        val merged = dualQueue.getMerged()
        playMergedQueue(merged, 0)
        enqueuePlayQueue(alignedTracks, alignedUrls, 0, src = "shuffleAlbum")
        persistenceSave(alignedTracks, alignedUrls, 0, src = "shuffleAlbum")

        val resolved = resolveJournalSource(sourceType, sourceId, sourceName, journalSource)
        updateLoudnessAlbumContext(resolved?.type ?: sourceType)
        resolved?.let { js ->
            journalQueue(js.type, js.id, js.name, alignedTracks.map { it.id }, 0)
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "contextStart sourceType=${resolved?.type ?: sourceType ?: "-"} " +
                "sourceId=${resolved?.id ?: sourceId ?: "-"} " +
                "count=${alignedTracks.size} startIdx=0",
        )

        emitClearAndPlayOrCommit(merged, 0)
    }

    fun playSingleTrack(
        track: Track,
        streamUrl: String,
        sourceType: String? = null,
        sourceId: String? = null,
        sourceName: String? = null,
        journalSource: JournalSource? = null,
    ) {
        if (partyBlocksNative()) {
            toastPartyReplaceBlocked()
            return
        }
        ensureForegroundForUserPlayback()
        resetSessionAutoplayFromMaster()
        val mimeType = MimeTypeResolver.resolve(track.contentType, track.suffix)
        val item = queueManager.buildMediaItem(
            id = track.id, title = track.title, url = resolveStreamUrl(track.id, streamUrl),
            artist = track.artist, album = track.album,
            durationMs = (track.duration ?: 0) * 1000L, coverArt = track.coverArt,
            artistId = track.artistId, albumId = track.albumId,
            mimeType = mimeType,
            rgTrackGain = track.rgTrackGain, rgAlbumGain = track.rgAlbumGain,
            rgTrackPeak = track.rgTrackPeak, rgAlbumPeak = track.rgAlbumPeak,
            rgLocalGain = track.rgLocalGain, rgLocalPeak = track.rgLocalPeak,
            hasLocalAudio = track.hasLocalAudio,
        )
        optimist.snapshot()
        dualQueue.setSingleContextWithSource(item, sourceName ?: track.title)
        val merged = dualQueue.getMerged()
        playMergedQueue(merged, 0)
        persistenceSave(listOf(track), listOf(streamUrl), 0)

        val resolved = resolveJournalSource(sourceType, sourceId, sourceName, journalSource)
        updateLoudnessAlbumContext(resolved?.type ?: sourceType)
        resolved?.let { js ->
            journalQueue(js.type, js.id, js.name, listOf(track.id), 0)
        }

        emitClearAndPlayOrCommit(listOf(item), 0)
    }

    private fun updateLoudnessAlbumContext(sourceType: String?) {
        val album = LoudnessMode.isAlbumContext(sourceType)
        PlayerHolder.loudnessAlbumContext = album
        // Survive process death so Automatic mode keeps album vs track after restore.
        storage?.put(
            com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_LOUDNESS_ALBUM_CONTEXT,
            album.toString(),
        )
    }

    /**
     * Play a live radio stream URL directly — no proxy, no caching.
     * Enters Dual as single-item CONTEXT (keeps PRIORITY), matching [playSingleTrack]
     * market keep-Up-Next semantics (ADR 0067).
     */
    fun playStream(url: String, title: String) {
        if (partyBlocksNative()) {
            toastPartyReplaceBlocked()
            return
        }
        ensureForegroundForUserPlayback()
        val item = queueManager.buildMediaItem(
            id = "radio:${url.hashCode()}",
            title = title,
            url = url,
            durationMs = 0L,
            mediaType = "radio",
        ).ensureEntryId()
        optimist.snapshot()
        dualQueue.setSingleContextWithSource(item, title)
        val merged = dualQueue.getMerged()
        playMergedQueue(merged, 0)
        // Radio is never an album journal context — clear Automatic album-gain sticky.
        updateLoudnessAlbumContext(null)
        val (tracks, urls) = buildQueueStateFromDual()
        if (tracks.isEmpty()) {
            scope.launch { persistenceManager.clear() }
        } else {
            persistenceSave(tracks, urls, 0)
        }
        emitClearAndPlayOrCommit(merged, 0)
    }

    fun playNext(track: Track, streamUrl: String) {
        if (partyBlocksNative()) {
            partyCommander?.queueAdd(track.id, band = "PRIORITY")
            return
        }
        val mimeType = MimeTypeResolver.resolve(track.contentType, track.suffix)
        val item = queueManager.buildMediaItem(
            id = track.id, title = track.title, url = resolveStreamUrl(track.id, streamUrl),
            artist = track.artist, album = track.album,
            durationMs = (track.duration ?: 0) * 1000L, coverArt = track.coverArt,
            artistId = track.artistId, albumId = track.albumId,
            mimeType = mimeType,
            rgTrackGain = track.rgTrackGain, rgAlbumGain = track.rgAlbumGain,
            rgTrackPeak = track.rgTrackPeak, rgAlbumPeak = track.rgAlbumPeak,
            rgLocalGain = track.rgLocalGain, rgLocalPeak = track.rgLocalPeak,
            hasLocalAudio = track.hasLocalAudio,
        ).ensureEntryId()
        // Align PRIORITY splice to live playhead before insert (not on every AUTO —
        // that would skip unplayed PRIORITY). Then insert at Dual index.
        val currentIndex = alignAnchorToPlayhead()
        optimist.playNextOptimistic(item, currentIndex.takeIf { it >= 0 })
        val inserted = dualQueue.getMerged().firstOrNull { it.queueEntryId() == item.queueEntryId() } ?: item
        val insertIndex = dualQueue.getMerged().indexOfFirst { it.queueEntryId() == item.queueEntryId() }
            .coerceAtLeast(0)
        if (!PlayerHolder.isCasting) {
            PlayerHolder.player?.addMediaItem(insertIndex, inserted)
        } else {
            syncDualQueueToPlayer()
        }
        // Persist Dual SoT (ADR 0067) — Player is projection only.
        val (tracks, urls) = buildQueueStateFromDual()
        persistenceSave(tracks, urls, currentCanonicalIndex().coerceAtLeast(0))
        PlayerHolder.player?.let { updateNextTrackPreview(it) }
        // Cast: insert before the post-mutation neighbor of the new entry.
        emitCastOrCommit {
            val beforeEntryId = dualQueue.getMerged().getOrNull(insertIndex + 1)?.queueEntryId()
                ?.takeIf { it > 0 }
            CastQueueAction.Add(inserted, beforeEntryId)
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "queueEdit action=playNext trackId=${track.id} casting=${PlayerHolder.isCasting} " +
                "size=${dualQueue.size} afterIndex=$currentIndex insertIndex=$insertIndex " +
                "priSize=${dualQueue.prioritySize} contextSize=${dualQueue.contextSize}",
        )
    }

    fun addAllToQueue(tracks: List<Track>, urls: List<String>) {
        val items = buildMediaItems(tracks, urls).map { it.ensureEntryId() }
        if (items.isEmpty()) return
        alignAnchorToPlayhead()
        val sessionEnd = addToQueuePlacement() == AddToQueuePlacement.SESSION_END
        optimist.snapshot()
        if (sessionEnd) dualQueue.addAllToLate(items) else dualQueue.addAllToQueue(items)
        // Local: insert at Dual index (PRIORITY tail or LATE), not Exo append.
        val firstId = items.first().queueEntryId()
        val insertIndex = dualQueue.getMerged().indexOfFirst { it.queueEntryId() == firstId }
            .coerceAtLeast(0)
        if (!PlayerHolder.isCasting) {
            PlayerHolder.player?.addMediaItems(insertIndex, items)
        } else {
            syncDualQueueToPlayer()
        }
        val (allTracks, allUrls) = buildQueueStateFromDual()
        persistenceSave(allTracks, allUrls, currentCanonicalIndex().coerceAtLeast(0))
        val beforeEntryId = dualQueue.getMerged().getOrNull(insertIndex + items.size)?.queueEntryId()
            ?.takeIf { it > 0 }
        emitCastAddsOrCommit(items, beforeEntryId)
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "queueEdit action=addAll count=${items.size} casting=${PlayerHolder.isCasting} " +
                "size=${dualQueue.size} insertIndex=$insertIndex sessionEnd=$sessionEnd",
        )
    }

    /**
     * Append tracks to the END of the CONTEXT queue — the continuous-play
     * continuation path. Unlike [addToQueue] (user-added priority), these
     * extend the current mix, so the context/priority split (contextSize)
     * stays correct across a Cast disconnect (a continuation is context, not
     * user-added priority).
     *
     * @param asAutoplay when true, stamps [IS_AUTOPLAY_EXTRA] so Queue UI can
     *   render an Autoplay section separate from Continue Playing (ADR-0053).
     * @return first appended media index after eviction (for CP idle resume),
     *   or -1 when nothing was appended.
     */
    fun appendToContext(tracks: List<Track>, streamUrls: List<String>, asAutoplay: Boolean = false): Int {
        if (partyBlocksNative()) return -1
        val (alignedTracks, alignedUrls) = alignedTracksAndUrls(tracks, streamUrls, "appendToContext")
        if (alignedTracks.isEmpty()) return -1
        // CP-7: evict the oldest autoplay rows before appending so the tail can
        // never exceed the cap. The playing row is protected; pre-append merged
        // indices stay valid when removed descending.
        val mergedBefore = dualQueue.getMerged()
        val currentIndexBefore = currentCanonicalIndex()
        val currentItem = mergedBefore.getOrNull(currentIndexBefore)
        val protectedEntryId = currentItem?.queueEntryId() ?: 0
        val maxAppend = if (currentItem?.isAutoplay() == true) {
            (CONTINUOUS_PLAY_AUTOPLAY_CAP - 1).coerceAtLeast(1)
        } else {
            CONTINUOUS_PLAY_AUTOPLAY_CAP
        }
        var built = buildMediaItems(alignedTracks, alignedUrls)
        if (asAutoplay && built.size > maxAppend) {
            // Defensive: no current CP burst exceeds the cap (10–20), but never
            // let a single oversized append persist more than the cap.
            built = built.takeLast(maxAppend)
        }
        val items = built
            .map { it.ensureEntryId() }
            .map { if (asAutoplay) it.withAutoplay(true) else it }
        val evictions = if (asAutoplay) {
            autoplayEvictionIndices(
                merged = mergedBefore,
                incoming = items.size,
                protectedEntryId = protectedEntryId,
                protectedMediaId = currentItem?.mediaId,
                protectedIndex = currentIndexBefore,
            )
        } else {
            emptyList()
        }
        val evictedEntryIds = evictions.mapNotNull { index ->
            mergedBefore.getOrNull(index)?.queueEntryId()?.takeIf { it > 0 }
        }
        val contextBefore = dualQueue.contextSize
        optimist.snapshot()
        for (index in evictions.asReversed()) {
            dualQueue.remove(index)
        }
        if (!PlayerHolder.isCasting && evictions.isNotEmpty()) {
            val player = PlayerHolder.player
            if (player != null) {
                for (index in evictions.asReversed()) {
                    if (index in 0 until player.mediaItemCount) player.removeMediaItem(index)
                }
            }
        }
        dualQueue.addAllToContext(items)
        if (!PlayerHolder.isCasting) {
            PlayerHolder.player?.addMediaItems(items)
        } else {
            syncDualQueueToPlayer()
        }
        // After eviction + append, first new index is count_after - appended
        // (equals N - E). Do not use pre-append count: at autoplay cap, net
        // count may be unchanged so "before" sits past the end (ADR-0164).
        val countAfter = PlayerHolder.player?.mediaItemCount ?: dualQueue.getMerged().size
        val firstNewIndex = (countAfter - items.size).coerceAtLeast(0)
        // D2: appends after the current item emit no media-item transition, so
        // this is the only place the growth is observable (see report §5).
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "appendToContext asAutoplay=$asAutoplay adding=${items.size} " +
                "evicted=${evictions.size} cap=$CONTINUOUS_PLAY_AUTOPLAY_CAP " +
                "contextBefore=$contextBefore contextAfter=${dualQueue.contextSize} " +
                "firstNew=$firstNewIndex playerItems=$countAfter",
        )
        val player = PlayerHolder.player ?: return firstNewIndex
        // Persist the DUAL queue (authoritative, captures the grown contextSize).
        val (allTracks, allUrls) = buildQueueStateFromDual()
        persistenceSave(allTracks, allUrls, currentCanonicalIndex())
        // Bi-directional sync during Cast — prune+append as one optimistic
        // revision (RemoveThenAddAll). Separate RemoveAll→AddAll would commit
        // on the first ack and leave the second unable to roll back. Absent
        // receiver ids are filtered at execute time (receiver already trimmed
        // behind the playhead); an empty remove still holds the snapshot until
        // the insert acks.
        if (evictedEntryIds.isNotEmpty()) {
            emitCastOrCommit {
                CastQueueAction.RemoveThenAddAll(evictedEntryIds, items)
            }
        } else {
            emitCastAddsOrCommit(items)
        }
        return firstNewIndex
    }

    /** Per merged index: Continuous Play autoplay-tail rows. */
    fun isAutoplayFlags(): List<Boolean> = dualQueue.getMerged().map { it.isAutoplay() }

    /**
     * Remove only Autoplay-stamped CONTEXT rows (Keep Queue + Continue Playing).
     */
    fun clearAutoplayQueue() {
        val merged = dualQueue.getMerged()
        val removeIndices = merged.mapIndexedNotNull { i, item ->
            if (item.isAutoplay()) i else null
        }.asReversed()
        if (removeIndices.isEmpty()) return
        optimist.snapshot()
        for (i in removeIndices) {
            dualQueue.remove(i)
        }
        if (!PlayerHolder.isCasting) {
            val player = PlayerHolder.player
            if (player != null) {
                for (i in removeIndices) {
                    if (i in 0 until player.mediaItemCount) player.removeMediaItem(i)
                }
            }
        } else {
            syncDualQueueToPlayer()
        }
        val (tracks, urls) = buildQueueStateFromDual()
        if (tracks.isEmpty()) {
            scope.launch { persistenceManager.clear() }
        } else {
            persistenceSave(tracks, urls, currentCanonicalIndex().coerceAtLeast(0))
        }
        emitClearAndPlayOrCommit(dualQueue.getMerged(), currentCanonicalIndex().coerceAtLeast(0))
    }

    fun addToQueue(track: Track, streamUrl: String) {
        if (partyBlocksNative()) {
            partyCommander?.queueAdd(track.id, band = "CONTEXT")
            return
        }
        val mimeType = MimeTypeResolver.resolve(track.contentType, track.suffix)
        val item = queueManager.buildMediaItem(
            id = track.id, title = track.title, url = resolveStreamUrl(track.id, streamUrl),
            artist = track.artist, album = track.album,
            durationMs = (track.duration ?: 0) * 1000L, coverArt = track.coverArt,
            artistId = track.artistId, albumId = track.albumId,
            mimeType = mimeType,
            rgTrackGain = track.rgTrackGain, rgAlbumGain = track.rgAlbumGain,
            rgTrackPeak = track.rgTrackPeak, rgAlbumPeak = track.rgAlbumPeak,
            rgLocalGain = track.rgLocalGain, rgLocalPeak = track.rgLocalPeak,
            hasLocalAudio = track.hasLocalAudio,
        ).ensureEntryId()
        alignAnchorToPlayhead()
        val sessionEnd = addToQueuePlacement() == AddToQueuePlacement.SESSION_END
        optimist.addToQueueOptimistic(item, sessionEnd = sessionEnd)
        val inserted = dualQueue.getMerged().firstOrNull { it.queueEntryId() == item.queueEntryId() } ?: item
        val insertIndex = dualQueue.getMerged().indexOfFirst { it.queueEntryId() == item.queueEntryId() }
            .coerceAtLeast(0)
        // Local: insert at Dual PRIORITY-tail or LATE (not Exo append → Dual≠Exo drift).
        if (!PlayerHolder.isCasting) {
            PlayerHolder.player?.addMediaItem(insertIndex, inserted)
        } else {
            syncDualQueueToPlayer()
        }
        val (allTracks, allUrls) = buildQueueStateFromDual()
        persistenceSave(allTracks, allUrls, currentCanonicalIndex().coerceAtLeast(0))
        PlayerHolder.player?.let { updateNextTrackPreview(it) }
        emitCastOrCommit {
            val beforeEntryId = dualQueue.getMerged().getOrNull(insertIndex + 1)?.queueEntryId()
                ?.takeIf { it > 0 }
            CastQueueAction.Add(inserted, beforeEntryId)
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "queueEdit action=add trackId=${track.id} casting=${PlayerHolder.isCasting} " +
                "size=${dualQueue.size} insertIndex=$insertIndex sessionEnd=$sessionEnd",
        )
    }

    fun playQueueItem(
        index: Int,
        playWhenReady: Boolean = true,
        startPositionMs: Long = 0L,
    ) {
        if (partyBlocksNative()) {
            val entryId = partyEntryIdAt(index)
            if (entryId != null) {
                partyCommander?.playEntry(entryId, positionMs = startPositionMs.coerceAtLeast(0L))
            } else {
                toastPartyReplaceBlocked()
            }
            return
        }
        if (PlayerHolder.isCasting) {
            val entryId = dualQueue.getMerged().getOrNull(index)?.queueEntryId()?.takeIf { it > 0 } ?: return
            castQueueListener?.invoke(
                CastQueueAction.JumpTo(entryId, positionMs = startPositionMs.coerceAtLeast(0L)),
            )
            val player = PlayerHolder.player
            if (player != null && !playWhenReady) {
                player.pause()
            }
        } else {
            queueManager.playFromIndex(index, playWhenReady = playWhenReady)
            if (startPositionMs > 0L) {
                PlayerHolder.player?.seekTo(startPositionMs)
            }
        }
    }

    /**
     * Web Jam party queue projection: replace Dual CONTEXT + seat Exo without
     * Room persistence or session-autoplay prefs writes. Prefer incremental
     * [Player.addMediaItem] for single-track inserts so the current period is
     * not torn down (SPA Play Next / Append hiccup fix). Cast uses Add or
     * ClearAndPlay; seating prefers live playhead when the current entry is
     * unchanged.
     */
    fun applyPartyQueue(
        tracks: List<Track>,
        streamUrls: List<String>,
        startIndex: Int,
        positionMs: Long,
        playWhenReady: Boolean,
        prevEntryIds: List<String>? = null,
        nextEntryIds: List<String>? = null,
        prevTrackIds: List<String>? = null,
        /**
         * Session queue bands parallel to [tracks] (`PRIORITY` / `LATE` / else
         * CONTEXT). When present, Dual PRIORITY/LATE flags are restored so Up
         * Next keeps a Play Next section after party apply.
         */
        bands: List<String>? = null,
    ): Boolean {
        ensurePlayer()
        val (alignedTracks, alignedUrls) = alignedTracksAndUrls(tracks, streamUrls, "applyPartyQueue")
        if (alignedTracks.isEmpty()) {
            clearPartyPlayback()
            return false
        }
        // Party queue is never an album journal context — drop Automatic album sticky.
        updateLoudnessAlbumContext(null)
        // Invalidate in-flight Continuous Play commits against the party queue (C2).
        continuousPlayEpoch++
        val items = buildMediaItems(alignedTracks, alignedUrls).map { it.ensureEntryId() }
        val si = startIndex.coerceIn(0, items.lastIndex)
        val newIds = alignedTracks.map { it.id }
        val player = PlayerHolder.player
        val seatTrackId = alignedTracks.getOrNull(si)?.id
        val pos = com.lucasdss.ftpmusic.app.party.PartyQueueDiff.seatPositionMs(
            currentMediaId = player?.currentMediaItem?.mediaId,
            seatTrackId = seatTrackId,
            livePositionMs = player?.currentPosition,
            sessionPositionMs = positionMs,
        )

        val alignedBands = alignParallelList(bands, items.size, tracks.size)
        val hadUserQueue = dualQueue.userQueueSize > 0
        // Snapshot mediaIds before Dual rebuild for single-insert / move diffs.
        val oldItems = dualQueue.getMerged()
        val oldIds = oldItems.map { it.mediaId }
        val insertAt = com.lucasdss.ftpmusic.app.party.PartyQueueDiff.singleInsertIndex(oldIds, newIds)
        // Prefer party entryId move (unique UUIDs) when SSE provides prev/next.
        val entryMove = if (prevEntryIds != null && nextEntryIds != null) {
            com.lucasdss.ftpmusic.app.party.PartyQueueDiff.singleMove(prevEntryIds, nextEntryIds)
        } else {
            null
        }
        val trackMove = com.lucasdss.ftpmusic.app.party.PartyQueueDiff.singleMove(oldIds, newIds)

        if (insertAt != null && oldIds.isNotEmpty()) {
            // Keep receiver-stable entry ids on rows that already exist. Fresh
            // ensureEntryId() stamps would make Cast insert-before miss and append.
            val rebound = rebindPartyInsertEntryIds(oldItems, items, insertAt)
            applyPartyDualFromSession(rebound, si, alignedBands)
            val mergedAfter = dualQueue.getMerged()
            val idsMatch = mergedAfter.map { it.mediaId } == newIds
            if (idsMatch) {
                PlayerHolder.lastTransportAction = "PARTY_QUEUE"
                if (PlayerHolder.isCasting) {
                    // Grow Exo to Dual before Cast Add so onQueueStatusUpdated
                    // does not see remote>exo and force-loadFullQueue (hiccup).
                    syncDualQueueToPlayer()
                    val beforeEntryId = oldItems.getOrNull(insertAt)?.queueEntryId()
                        ?.takeIf { it > 0 }
                    emitCastOrCommit {
                        CastQueueAction.Add(mergedAfter[insertAt], beforeEntryId)
                    }
                    if (!playWhenReady) player?.pause()
                    else if (playWhenReady && player?.isPlaying == false) player.play()
                } else {
                    player?.addMediaItem(insertAt, mergedAfter[insertAt])
                    if (playWhenReady) {
                        if (player?.isPlaying == false) player.play()
                    } else {
                        player?.pause()
                    }
                }
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-playback",
                    "queueEdit action=applyPartyQueueIncremental insertAt=$insertAt " +
                        "size=${mergedAfter.size} idx=$si pos=$pos casting=${PlayerHolder.isCasting} " +
                        "priSize=${dualQueue.prioritySize}",
                )
                enqueuePlayQueue(alignedTracks, alignedUrls, si, src = "applyPartyQueue")
                return true
            }
            // Diff lied or Dual rebuild drifted — fall through to full replace.
        }

        // C7: preserve-in-place single-item reorder — never setMediaItems / Dual restamp.
        val move = entryMove ?: trackMove
        val dualMatchesPrev = prevTrackIds == null || oldIds == prevTrackIds
        if (move != null && oldIds.isNotEmpty()) {
            val (from, to) = move
            val reorderedIds = oldIds.toMutableList().also { list ->
                val movedId = list.removeAt(from)
                list.add(to, movedId)
            }
            if (dualMatchesPrev && reorderedIds == newIds && from in oldItems.indices) {
                val preMoveIntId = oldItems[from].queueEntryId()
                if (dualQueue.move(from, to)) {
                    val mergedAfter = dualQueue.getMerged()
                    PlayerHolder.lastTransportAction = "PARTY_QUEUE"
                    if (PlayerHolder.isCasting) {
                        val beforeEntryId = mergedAfter.getOrNull(to + 1)?.queueEntryId()?.takeIf { it > 0 }
                        emitCastOrCommit {
                            CastQueueAction.Move(preMoveIntId, beforeEntryId)
                        }
                        if (!playWhenReady) player?.pause()
                        else if (playWhenReady && player?.isPlaying == false) player.play()
                    } else {
                        player?.moveMediaItem(from, to)
                        if (playWhenReady) {
                            if (player?.isPlaying == false) player.play()
                        } else {
                            player?.pause()
                        }
                    }
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-playback",
                        "queueEdit action=applyPartyQueueMove from=$from to=$to " +
                            "size=${mergedAfter.size} idx=$si pos=$pos casting=${PlayerHolder.isCasting}",
                    )
                    // Move returns before the full-replace seat. Same live row keeps
                    // its position (no JumpTo, no stale session seek). A startIndex
                    // on a different entry still has to play / JumpTo.
                    seatPartyTransportIfPlayheadMoved(si, playWhenReady)
                    enqueuePlayQueue(alignedTracks, alignedUrls, si, src = "applyPartyQueue")
                    return true
                }
            }
        }

        // Multi-move LCS decompose — local Exo only (ADR-0031/0111: no N Cast Moves
        // per SSE delta). Cast multi still falls through to Full / ClearAndPlay.
        if (!PlayerHolder.isCasting && oldIds.isNotEmpty() && dualMatchesPrev) {
            val multiMoves = if (prevEntryIds != null && nextEntryIds != null) {
                com.lucasdss.ftpmusic.app.party.PartyQueueDiff.decomposeMoves(
                    prevEntryIds,
                    nextEntryIds,
                )
            } else {
                com.lucasdss.ftpmusic.app.party.PartyQueueDiff.decomposeMoves(oldIds, newIds)
            }
            if (multiMoves != null && multiMoves.size > 1) {
                val simulated = oldIds.toMutableList()
                var simOk = true
                for ((from, to) in multiMoves) {
                    if (from !in simulated.indices || to !in 0..simulated.size) {
                        simOk = false
                        break
                    }
                    // After removeAt(from), to must be in 0..size (inclusive for append).
                    val id = simulated.removeAt(from)
                    if (to !in 0..simulated.size) {
                        simOk = false
                        break
                    }
                    simulated.add(to, id)
                }
                if (simOk && simulated == newIds) {
                    var applied = true
                    for ((from, to) in multiMoves) {
                        if (!dualQueue.move(from, to)) {
                            applied = false
                            break
                        }
                        player?.moveMediaItem(from, to)
                    }
                    if (applied) {
                        PlayerHolder.lastTransportAction = "PARTY_QUEUE"
                        if (playWhenReady) {
                            if (player?.isPlaying == false) player.play()
                        } else {
                            player?.pause()
                        }
                        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                            "ftpmusic-playback",
                            "queueEdit action=applyPartyQueueMultiMove moves=${multiMoves.size} " +
                                "size=${dualQueue.getMerged().size} idx=$si pos=$pos casting=false",
                        )
                        enqueuePlayQueue(alignedTracks, alignedUrls, si, src = "applyPartyQueue")
                        return true
                    }
                }
            }
        }

        val fullReason = when {
            oldIds.isEmpty() -> "seed"
            newIds.size < oldIds.size -> "remove"
            entryMove == null && trackMove == null &&
                oldIds.toSet().size != oldIds.size -> "dupes"
            entryMove == null && trackMove == null && oldIds.size == newIds.size -> "multi"
            prevTrackIds != null && oldIds != prevTrackIds -> "dual_desync"
            hadUserQueue -> "priority_leak"
            else -> "idsMismatch"
        }
        PlayerHolder.lastTransportAction = "PARTY_QUEUE"
        applyPartyDualFromSession(items, si, alignedBands)
        val merged = dualQueue.getMerged()
        if (PlayerHolder.isCasting) {
            playMergedQueue(merged, si, pos)
            emitClearAndPlayOrCommit(merged, si, pos)
            if (!playWhenReady) {
                PlayerHolder.player?.pause()
            }
        } else {
            queueManager.playAll(merged, si, pos, playWhenReady = playWhenReady)
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "queueEdit action=applyPartyQueueFull size=${merged.size} idx=$si pos=$pos " +
                "sessionPos=$positionMs casting=${PlayerHolder.isCasting} reason=$fullReason " +
                "priSize=${dualQueue.prioritySize}",
        )
        enqueuePlayQueue(alignedTracks, alignedUrls, si, src = "applyPartyQueue")
        return true
    }

    /**
     * Rebuild Dual from a party session flat queue. PRIORITY/LATE bands are
     * restored only when industry layout equals the flat session order (Play
     * Next FIFO). Otherwise stay flat CONTEXT so a played PRIORITY row is not
     * spliced back in front of the playhead.
     */
    private fun applyPartyDualFromSession(
        items: List<MediaItem>,
        startIndex: Int,
        bands: List<String>?,
    ) {
        val ids = items.map { it.mediaId }
        if (
            bands != null &&
            bands.size == items.size &&
            com.lucasdss.ftpmusic.app.party.PartyQueueDiff.bandsPreserveFlatOrder(ids, bands)
        ) {
            dualQueue.restoreEntries(
                items.mapIndexed { i, item ->
                    val band = bands[i].uppercase()
                    DualQueueManager.SnapshotEntry(
                        item = item,
                        isContext = band != "PRIORITY" && band != "LATE",
                        isLate = band == "LATE",
                    )
                },
            )
            dualQueue.setContextSourceName("Web Jam")
            return
        }
        if (dualQueue.userQueueSize > 0) dualQueue.clearPriority()
        dualQueue.setContextWithSource(items, "Web Jam", startIndex)
    }

    /**
     * Map pre-insert Dual entry ids onto the post-insert list. The new row
     * keeps its fresh id; every other row keeps the id the Cast receiver
     * already has so insert-before resolves.
     */
    private fun rebindPartyInsertEntryIds(
        oldItems: List<MediaItem>,
        newItems: List<MediaItem>,
        insertAt: Int,
    ): List<MediaItem> = newItems.mapIndexed { i, item ->
        val oldIndex = when {
            i < insertAt -> i
            i == insertAt -> -1
            else -> i - 1
        }
        val oldId = oldItems.getOrNull(oldIndex)?.queueEntryId() ?: 0
        if (oldId > 0) item.withQueueEntryId(oldId) else item
    }

    /**
     * Party SSE volume projection — session volume is user level (0..1).
     * Local Exo: update [PlayerHolder.userVolume] then apply ReplayGain (same as SET_VOLUME).
     * Cast: absolute CastPlayer gain (no RG on Cast).
     */
    fun setPartyVolume(volume: Float) {
        val v = volume.coerceIn(0f, 1f)
        if (PlayerHolder.isCasting) {
            val player = PlayerHolder.player ?: return
            if (kotlin.math.abs(player.volume - v) < 0.01f) return
            player.volume = v
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-playback",
                "queueEdit action=setPartyVolume volume=$v casting=true",
            )
            return
        }
        PlayerHolder.userVolume = v
        val exo = PlayerHolder.exoPlayer ?: PlayerHolder.player ?: return
        ReplayGainUtil.applyPlaybackVolume(
            exo = exo,
            userVolume = v,
            item = exo.currentMediaItem,
            levelingOn = PlayerHolder.loudnessLevelingEnabled,
            casting = false,
            allowLocalFill = PlayerHolder.loudnessOfflineLufsEnabled,
        )
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "queueEdit action=setPartyVolume volume=$v casting=false rg=${PlayerHolder.rgMultiplier}",
        )
    }

    /**
     * Web Jam transport projection: jump to index + play/pause/seek without Dual rebuild.
     *
     * @param allowCommandSeek false for SSE welcome/snapshot sync — Shared Speaker
     * phone is SoT and must not seekTo(session.positionMs) to catch up.
     * @return true when an index JumpTo or same-entry seek landed (arm settle).
     */
    fun applyPartyTransport(
        index: Int,
        playing: Boolean,
        positionMs: Long,
        pureSeek: Boolean = false,
        allowCommandSeek: Boolean = true,
    ): Boolean {
        val merged = dualQueue.getMerged()
        if (merged.isEmpty()) return false
        val si = index.coerceIn(0, merged.lastIndex)
        // Canonical −1 while casting means the CastPlayer mediaId is unmapped.
        // Jumping on every −1 thrashes play() (party+Cast silence). If the
        // receiver currentItemId maps to a different Dual index, that playhead
        // is real — emit one JumpTo. An unmapped receiver still skips JumpTo.
        // Play/pause and the 2s seek deadband still apply below.
        val playhead = partyPlayheadIndex()
        val jumped = si != playhead && playhead >= 0
        if (jumped) {
            PlayerHolder.lastTransportAction = "PARTY_TRANSPORT"
            // Carry session position on the JumpTo / playEntry — do not compare
            // the pre-jump item's clock to the destination (2s deadband poison).
            playQueueItem(si, playWhenReady = playing, startPositionMs = positionMs)
        }
        var sought = false
        val player = PlayerHolder.player
        if (player != null) {
            if (playing) {
                if (!player.isPlaying) {
                    player.prepareIfLocalIdle(casting = PlayerHolder.isCasting)
                    player.play()
                }
            } else {
                player.pause()
            }
            // Command seeks only (host CAS scrub / compact SSE guest scrub).
            // After JumpTo the destination seat already carries positionMs.
            val from = player.currentPosition
            if (!jumped &&
                PartyApplyPolicy.shouldSeekPlayer(
                    pureSeek = pureSeek,
                    playerPositionMs = from,
                    sessionPositionMs = positionMs,
                    allowCommandSeek = allowCommandSeek,
                )
            ) {
                PlayerHolder.lastTransportAction = "PARTY_TRANSPORT"
                player.seekTo(positionMs)
                sought = true
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-party",
                    "seek applyCommand from=$from to=$positionMs pure=$pureSeek",
                )
            } else if (!jumped && !allowCommandSeek &&
                kotlin.math.abs(from - positionMs) > 0 && positionMs >= 0
            ) {
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-party",
                    "seek skipSync from=$from to=$positionMs pure=$pureSeek",
                )
            }
        }
        return jumped || sought
    }

    /**
     * Full Dual + Exo/Cast wipe for Web Jam empty queue / party end.
     * Unlike [clearQueue] (trim keep Now Playing), this clears everything.
     * Call from [PartyActiveFence.runAsNode] or host end path.
     *
     * Does **not** clear Room queue persistence — party apply never wrote over the
     * pre-party seed (C1). Pass [restorePersistedQueue]=true on host End so the
     * same-session Dual is reseeded from Room.
     */
    fun clearPartyPlayback(restorePersistedQueue: Boolean = false) {
        ensurePlayer()
        continuousPlayEpoch++
        dualQueue.clear()
        if (PlayerHolder.isCasting) {
            playMergedQueue(emptyList(), 0)
            emitClearAndPlayOrCommit(emptyList(), 0)
            PlayerHolder.player?.pause()
        } else {
            val p = PlayerHolder.player
            p?.pause()
            p?.stop()
            p?.clearMediaItems()
            queueManager.clear()
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "queueEdit action=clearPartyPlayback casting=${PlayerHolder.isCasting} " +
                "size=0 restore=$restorePersistedQueue",
        )
        if (restorePersistedQueue) {
            scope.launch {
                val saved = runCatching { persistenceManager.restore() }.getOrNull()
                if (saved == null || saved.tracks.isEmpty()) return@launch
                withContext(Dispatchers.Main) {
                    restoreQueue(
                        tracks = saved.tracks,
                        streamUrls = saved.urls,
                        startIndex = saved.currentIndex,
                        contextSize = saved.contextSize,
                        isPriorityFlags = saved.isPriorityFlags,
                        entryIds = saved.entryIds,
                        nextEntryId = saved.nextEntryId,
                        positionMs = saved.positionMs,
                        isAutoplayFlags = saved.isAutoplayFlags,
                        isLateFlags = saved.isLateFlags,
                        playWhenReady = false,
                    )
                }
            }
        }
    }

    fun removeFromQueue(index: Int) {
        if (partyBlocksNative()) {
            partyEntryIdAt(index)?.let { partyCommander?.queueRemove(it) }
            return
        }
        val (removed, _) = optimist.removeOptimistic(index)
        if (removed == null) return
        if (!PlayerHolder.isCasting) {
            PlayerHolder.player?.removeMediaItem(index)
        } else {
            syncDualQueueToPlayer()
        }
        val (tracks, urls) = buildQueueStateFromDual()
        if (tracks.isEmpty()) {
            scope.launch { persistenceManager.clear() }
        } else {
            persistenceSave(tracks, urls, currentCanonicalIndex().coerceAtLeast(0))
        }
        emitCastOrCommit {
            CastQueueAction.Remove(removed.queueEntryId())
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "queueEdit action=remove idx=$index trackId=${removed.mediaId} casting=${PlayerHolder.isCasting} size=${dualQueue.size}",
        )
    }

    /** Batch remove with one optimistic snapshot (Cast ACK restores pre-batch). */
    fun removeFromQueueBatch(indices: Collection<Int>) {
        if (partyBlocksNative()) {
            val ids = indices.mapNotNull { partyEntryIdAt(it) }
            partyCommander?.queueRemoveMany(ids)
            return
        }
        if (indices.isEmpty()) return
        val sorted = indices.sortedDescending()
        val (removed, _) = optimist.removeBatchOptimistic(sorted)
        if (removed.isEmpty()) return
        if (!PlayerHolder.isCasting) {
            val player = PlayerHolder.player
            for (index in sorted) {
                player?.removeMediaItem(index)
            }
        } else {
            syncDualQueueToPlayer()
        }
        val (tracks, urls) = buildQueueStateFromDual()
        if (tracks.isEmpty()) {
            scope.launch { persistenceManager.clear() }
        } else {
            persistenceSave(tracks, urls, currentCanonicalIndex().coerceAtLeast(0))
        }
        if (PlayerHolder.isCasting) {
            // Single ClearAndPlay so one ACK covers the whole batch.
            emitClearAndPlayOrCommit(dualQueue.getMerged(), currentCanonicalIndex().coerceAtLeast(0))
        } else {
            optimist.commit()
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "queueEdit action=removeBatch count=${removed.size} casting=${PlayerHolder.isCasting} size=${dualQueue.size}",
        )
    }

    /**
     * Drop later autoplay rows covered by a new dislike. The current row stays
     * until skip moves off it. User-queued rows stay. Party queue is untouched.
     */
    fun removeLaterAutoplayMatches(ban: DislikeBan, banArtistName: String?) {
        val merged = dualQueue.getMerged()
        val current = currentCanonicalIndex()
        val rows = merged.mapIndexed { index, item ->
            val extras = item.mediaMetadata.extras
            QueueDislikeRow(
                index = index,
                mediaId = item.mediaId,
                albumId = extras?.getString("albumId")?.takeIf { it.isNotBlank() },
                artistId = extras?.getString("artistId")?.takeIf { it.isNotBlank() },
                artistName = item.mediaMetadata.artist?.toString()?.takeIf { it.isNotBlank() },
                autoplay = item.isAutoplay(),
            )
        }
        val indices = dislikeTrimIndices(
            partyBlocks = partyBlocksNative(),
            rows = rows,
            currentIndex = current,
            ban = ban,
            banArtistName = banArtistName,
        )
        if (indices.isEmpty()) return
        // Cast batch remove otherwise reloads the receiver at 0:00 and races queueNext.
        if (PlayerHolder.isCasting) {
            removeCastEntriesWithoutReload(indices)
        } else {
            removeFromQueueBatch(indices)
        }
    }

    /** Receiver queueRemoveItems for later rows. Leaves the playhead and position. */
    private fun removeCastEntriesWithoutReload(indices: Collection<Int>) {
        val sorted = indices.sortedDescending()
        val (removed, _) = optimist.removeBatchOptimistic(sorted)
        if (removed.isEmpty()) return
        syncDualQueueToPlayer()
        val (tracks, urls) = buildQueueStateFromDual()
        if (tracks.isEmpty()) {
            scope.launch { persistenceManager.clear() }
        } else {
            persistenceSave(tracks, urls, currentCanonicalIndex().coerceAtLeast(0))
        }
        val entryIds = removed.map { it.queueEntryId() }.filter { it > 0 }
        if (entryIds.isNotEmpty()) {
            castQueueListener?.invoke(CastQueueAction.RemoveAll(entryIds))
        } else {
            optimist.commit()
        }
    }

    /**
     * Trim upcoming items after the current track (keep Now Playing).
     * Cast: ClearAndPlay remaining Dual. Persist Dual (ADR 0067); clear Room only
     * when nothing remains.
     */
    fun clearQueue() {
        if (partyBlocksNative()) {
            // Remove all session entries after current transport entry.
            val session = partyMirror?.sessionOrNull() ?: return
            val current = session.transport.entryId
            val after = session.queue
                .dropWhile { it.entryId != current }
                .drop(1)
                .map { it.entryId }
            partyCommander?.queueRemoveMany(after)
            return
        }
        val player = PlayerHolder.player
        if (player == null) {
            dualQueue.clear()
            scope.launch { persistenceManager.clear() }
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-playback",
                "queueEdit action=clear casting=false size=0 noPlayer=true",
            )
            return
        }
        optimist.snapshot()
        val currentIdx = currentCanonicalIndex()
        if (currentIdx >= 0) {
            val total = dualQueue.size
            for (i in total - 1 downTo currentIdx + 1) {
                dualQueue.remove(i)
                if (!PlayerHolder.isCasting) {
                    player.removeMediaItem(i)
                }
            }
            if (PlayerHolder.isCasting) {
                syncDualQueueToPlayer()
            }
        } else {
            dualQueue.clear()
            if (!PlayerHolder.isCasting) {
                player.stop()
                player.clearMediaItems()
            } else {
                syncDualQueueToPlayer()
            }
        }
        val (tracks, urls) = buildQueueStateFromDual()
        if (tracks.isEmpty()) {
            scope.launch { persistenceManager.clear() }
        } else {
            persistenceSave(tracks, urls, currentCanonicalIndex().coerceAtLeast(0))
        }
        emitClearAndPlayOrCommit(dualQueue.getMerged(), currentCanonicalIndex().coerceAtLeast(0))
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "queueEdit action=clear casting=${PlayerHolder.isCasting} size=${dualQueue.size}",
        )
    }

    private fun journalQueue(
        sourceType: String,
        sourceId: String,
        sourceName: String?,
        trackIds: List<String>,
        position: Int,
    ) {
        scope.launch {
            try {
                val json = gson.toJson(trackIds)
                queueJournalDao.upsert(
                    QueueJournalEntity(
                        sourceType = sourceType,
                        sourceId = sourceId,
                        sourceName = sourceName,
                        trackIdsJson = json,
                        position = position,
                    ),
                )
                queueJournalDao.evictIfNeeded(journalCap)
            } catch (_: Exception) { /* best-effort, never crash */ }
        }
    }

    /** Persists the current queue state from Dual SoT (ADR 0067). */
    fun persistCurrentQueue() {
        val (tracks, urls) = buildQueueStateFromDual()
        if (tracks.isEmpty()) {
            scope.launch { persistenceManager.clear() }
            return
        }
        persistenceSave(tracks, urls, currentCanonicalIndex().coerceAtLeast(0))
    }

    // ── Drag-reorder coalesce (Dual/UI during drag; one Exo move on release) ─
    @Volatile private var reorderDragActive = false
    private var reorderOriginIndex = -1
    private var reorderEntryId = 0
    private var reorderStartMediaId: String? = null
    private var reorderMoved = false

    /**
     * Start of a queue-sheet drag. Captures the Exo/Dual index of the row
     * before mid-drag Dual moves. Call from `draggableHandle(onDragStarted)`.
     */
    fun beginQueueReorder(entryId: Int, fromIndex: Int) {
        reorderDragActive = true
        reorderEntryId = entryId
        reorderOriginIndex = if (entryId > 0) {
            dualQueue.getMerged().indexOfFirst { it.queueEntryId() == entryId }
                .takeIf { it >= 0 } ?: fromIndex
        } else {
            fromIndex
        }
        reorderStartMediaId = dualQueue.getMerged().getOrNull(reorderOriginIndex)?.mediaId
        reorderMoved = false
    }

    /**
     * End of a queue-sheet drag. One `moveMediaItem` (local) or exo-mirror
     * sync (Cast), one persist, one Cast Move. Call from `onDragStopped`.
     */
    fun commitQueueReorder() {
        if (!reorderDragActive) return
        reorderDragActive = false
        if (!reorderMoved || reorderOriginIndex < 0) return
        val finalIndex = when {
            reorderEntryId > 0 ->
                dualQueue.getMerged().indexOfFirst { it.queueEntryId() == reorderEntryId }

            reorderStartMediaId != null ->
                dualQueue.getMerged().indexOfFirst { it.mediaId == reorderStartMediaId }

            else -> -1
        }
        if (finalIndex < 0) return
        val moved = dualQueue.getMerged()[finalIndex]
        if (!PlayerHolder.isCasting) {
            if (finalIndex != reorderOriginIndex) {
                PlayerHolder.player?.moveMediaItem(reorderOriginIndex, finalIndex)
            }
        } else {
            syncDualQueueToPlayer()
        }
        val (tracks, urls) = buildQueueStateFromDual()
        persistenceSave(tracks, urls, currentCanonicalIndex().coerceAtLeast(0))
        emitCastOrCommit {
            val beforeEntryId = dualQueue.getMerged().getOrNull(finalIndex + 1)?.queueEntryId()?.takeIf { it > 0 }
            CastQueueAction.Move(moved.queueEntryId(), beforeEntryId)
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "queueEdit action=reorder from=$reorderOriginIndex to=$finalIndex trackId=${moved.mediaId} casting=${PlayerHolder.isCasting}",
        )
    }

    /**
     * Reorder item in Dual queue. During an active drag ([beginQueueReorder]),
     * only Dual/UI update — Exo/persist/Cast wait for [commitQueueReorder].
     * Immediate (non-drag) callers still apply a gapless local `moveMediaItem`.
     */
    fun moveQueueItem(from: Int, to: Int) {
        if (partyBlocksNative()) {
            partyEntryIdAt(from)?.let { partyCommander?.queueMove(it, to) }
            return
        }
        if (from == to) return
        if (reorderDragActive) {
            if (!reorderMoved) optimist.snapshot()
            if (!dualQueue.move(from, to)) return
            reorderMoved = true
            return
        }
        val moved = dualQueue.getMerged().getOrNull(from) ?: return
        val (ok, _) = optimist.moveOptimistic(from, to)
        if (!ok) return
        if (!PlayerHolder.isCasting) {
            PlayerHolder.player?.moveMediaItem(from, to)
        } else {
            syncDualQueueToPlayer()
        }
        val (tracks, urls) = buildQueueStateFromDual()
        persistenceSave(tracks, urls, currentCanonicalIndex().coerceAtLeast(0))
        emitCastOrCommit {
            val beforeEntryId = dualQueue.getMerged().getOrNull(to + 1)?.queueEntryId()?.takeIf { it > 0 }
            CastQueueAction.Move(moved.queueEntryId(), beforeEntryId)
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "queueEdit action=move from=$from to=$to trackId=${moved.mediaId} casting=${PlayerHolder.isCasting}",
        )
    }

    fun pause() {
        PlayerHolder.player?.pause()
    }

    /**
     * ADR-0088: PlaybackManager is a DI singleton — do not cancel its scope on
     * MediaService destroy (persistence / queue ops must survive service recycle).
     */
    fun destroy() {
        // no-op (intentionally)
    }

    /** Roll back the last optimistic queue mutation if a background operation failed. */
    fun queueRollback(): Boolean {
        val ok = optimist.rollback()
        if (ok) {
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-playback",
                "queueEdit action=rollback size=${dualQueue.size}",
            )
        }
        return ok
    }

    fun onCastCommandAck(revision: Long, success: Boolean) {
        if (success) {
            optimist.commitIf(revision)
            return
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
            "ftpmusic-playback",
            "queueEdit action=castAckFail revision=$revision",
        )
        if (optimist.rollbackIf(revision)) {
            syncDualQueueToPlayer()
            val (tracks, urls) = buildQueueStateFromDual()
            if (tracks.isEmpty()) {
                scope.launch { persistenceManager.clear() }
            } else {
                persistenceSave(tracks, urls, currentCanonicalIndex().coerceAtLeast(0))
            }
        }
    }

    /** Get the last optimistic snapshot for UI state comparison. */
    fun getLastQueueSnapshot(): OptimisticQueueDelegate.Snapshot? = optimist.getLastSnapshot()

    /**
     * Local-first queue caching: upcoming tracks are enqueued so they are
     * progressively cached and playable offline. Indices at or before the
     * current one are skipped (`start = si + 1`) — they were warmed when they
     * were upcoming (see ADR-0022 §6 and F7 in
     * docs/FTPMUSIC_DIAGNOSTICS_20261031_SYNC_PLAYBACK_BEHAVIOR_REPORT.md).
     *
     *  - The next 3 tracks (streaming-continuity window) go at priority 0 —
     *    always downloaded, no Wi-Fi/battery gating, so playback never waits.
     *  - The remainder of the queue goes at priority 1 — gated by the
     *    standard constraints (Wi-Fi/battery/mobile-data) in the worker loop.
     *  - Completed rows that are still on disk are a no-op inside
     *    DownloadManager.enqueue (no re-download on every track advance).
     *
     * [src] identifies the caller (`playAlbum`, `shuffleAlbum`, `restoreQueue`,
     * `transition`) so a diagnostics export can prove a single warm pass.
     */
    fun enqueuePlayQueue(tracks: List<Track>, urls: List<String>, currentIndex: Int, src: String = "unknown") {
        val (alignedTracks, alignedUrls) = alignedTracksAndUrls(tracks, urls, "enqueuePlayQueue")
        if (alignedTracks.isEmpty()) return
        val si = currentIndex.coerceIn(0, alignedTracks.lastIndex)
        val start = si + 1
        val urgentEnd = minOf(start + 3, alignedTracks.size)
        // Order-insensitive id hash: shuffleAlbum passes the pre-shuffle list
        // while the transition hook passes Dual's shuffled projection. Both
        // describe the same installed queue and must produce the same key.
        val warmKey = 31 * alignedTracks.map { it.id }.sorted().hashCode() + si
        val nowMs = elapsedRealtimeMs()
        synchronized(prefetchLock) {
            if (hasWarmed && warmKey == lastWarmKey && nowMs - lastWarmAtMs < PREFETCH_COALESCE_MS) {
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-download",
                    "enqueue-pass skip src=$src key=$warmKey",
                )
                return
            }
            lastWarmKey = warmKey
            lastWarmAtMs = nowMs
            hasWarmed = true
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-download",
            "enqueue-pass src=$src key=$warmKey size=${alignedTracks.size} start=$start",
        )
        scope.launch(kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }) {
            for (i in start until alignedTracks.size) {
                try {
                    trackInfoMap[alignedTracks[i].id] =
                        TrackInfo(
                            url = alignedUrls[i],
                            localUrl = alignedUrls[i],
                            castUrl = alignedUrls[i],
                            title = alignedTracks[i].title,
                            artist = alignedTracks[i].artist,
                            album = alignedTracks[i].album,
                        ) // store for Cast URL swap
                    val priority = if (i < urgentEnd) 0 else 1
                    // ADR-0022 remainder uses pri 1 for constraints only — not user Download.
                    // Explicit isDownload=false stops terminal CT rows from retry_user storms.
                    downloadManager.enqueue(
                        alignedTracks[i].id,
                        alignedUrls[i],
                        priority = priority,
                        isDownload = false,
                    )
                } catch (e: Exception) {
                    logWarn("enqueuePlayQueue", e.message ?: "unknown error")
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                        "ftpmusic-cache",
                        "enqueuePlayQueue fail trackId=${alignedTracks.getOrNull(
                            i,
                        )?.id} priority=${if (i < urgentEnd) 0 else 1}",
                        e,
                    )
                }
            }
        }
    }

    /** Build queue state from ExoPlayer — always has the full queue for both players. */
    fun buildQueueState(): Pair<List<Track>, List<String>> {
        val player = PlayerHolder.exoPlayer ?: PlayerHolder.player ?: return Pair(emptyList(), emptyList())
        return buildQueueStateFromPlayer(player)
    }

    /**
     * Build queue state from the DUAL QUEUE's merged view (context + priority).
     * Sole Room persist SoT for local and Cast (ADR 0067). Player is projection only.
     */
    fun buildQueueStateFromDual(): Pair<List<Track>, List<String>> {
        val tracks = mutableListOf<Track>()
        val urls = mutableListOf<String>()
        for (item in dualQueue.getMerged()) {
            val (track, url) = trackAndUrlFromMediaItem(item)
            tracks.add(track)
            urls.add(url)
        }
        return Pair(tracks, urls)
    }

    internal fun buildQueueStateFromPlayer(player: androidx.media3.common.Player): Pair<List<Track>, List<String>> {
        val tracks = mutableListOf<Track>()
        val urls = mutableListOf<String>()
        for (i in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(i) ?: continue
            val (track, url) = trackAndUrlFromMediaItem(item)
            tracks.add(track)
            urls.add(url)
        }
        return Pair(tracks, urls)
    }

    /** Shared MediaItem → Track+URL mapping for Dual and Exo queue snapshots. */
    internal fun trackAndUrlFromMediaItem(item: MediaItem): Pair<Track, String> {
        val md = item.mediaMetadata
        val extras = md.extras
        val url = item.localConfiguration?.uri?.toString().orEmpty()
        val track = ReplayGainUtil.withReplayGainExtras(
            Track(
                id = item.mediaId,
                title = md.title?.toString().orEmpty(),
                artist = md.artist?.toString(),
                artistId = extras?.getString("artistId"),
                album = md.albumTitle?.toString(),
                albumId = extras?.getString("albumId"),
                coverArt = extractCoverArtId(md),
                duration = extras?.getLong("duration")?.div(1000)?.toInt(),
            ),
            extras,
        )
        return track to url
    }

    private fun updateNextTrackPreview(player: androidx.media3.common.Player) {
        // Next track preview is handled by PlaybackState.fromPlayer
    }

    /** Cached track metadata map — keyed by trackId. For UI fallback when Cast device doesn't report metadata. */
    fun getTrackInfo(trackId: String): TrackInfo? = trackInfoMap[trackId]

    /**
     * Pair tracks with stream URLs at equal length. Mismatched lists used to
     * silently zip-truncate in [buildMediaItems] while [enqueuePlayQueue]
     * still indexed the full tracks list (OOB / wrong URL).
     */
    private fun alignedTracksAndUrls(
        tracks: List<Track>,
        urls: List<String>,
        tag: String,
    ): Pair<List<Track>, List<String>> {
        if (tracks.isEmpty()) return emptyList<Track>() to emptyList()
        if (urls.isEmpty()) {
            android.util.Log.w(
                "ftpmusic-playback",
                "[$tag] empty urls for ${tracks.size} tracks — no-op",
            )
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-playback",
                "queueLengthGuard tag=$tag tracks=${tracks.size} urls=0",
            )
            return emptyList<Track>() to emptyList()
        }
        if (tracks.size == urls.size) return tracks to urls
        val n = minOf(tracks.size, urls.size)
        android.util.Log.w(
            "ftpmusic-playback",
            "[$tag] tracks/urls length mismatch tracks=${tracks.size} urls=${urls.size} — coerce to $n",
        )
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
            "ftpmusic-playback",
            "queueLengthGuard tag=$tag tracks=${tracks.size} urls=${urls.size} coerce=$n",
        )
        return tracks.take(n) to urls.take(n)
    }

    /**
     * Align a parallel restore array to coerced queue length [n].
     * Same length → keep; sized for pre-coerce [originalSize] → prefix [take];
     * otherwise drop (caller falls back).
     */
    private fun <T> alignParallelList(list: List<T>?, n: Int, originalSize: Int): List<T>? {
        if (list == null) return null
        return when {
            list.size == n -> list
            list.size == originalSize && originalSize > n -> list.take(n)
            else -> null
        }
    }

    private fun buildMediaItems(tracks: List<Track>, urls: List<String>): List<androidx.media3.common.MediaItem> =
        tracks.zip(urls).map { (track, url) ->
            val localUrl = buildLocalUrl(track.id, url)
            trackInfoMap[track.id] = TrackInfo(
                url = url,
                localUrl = localUrl,
                castUrl = "",
                title = track.title,
                artist = track.artist,
                album = track.album,
            )
            // Always use proxy URL. SubsonicMediaItemConverter handles Cast URL resolution.
            val mimeType = MimeTypeResolver.resolve(track.contentType, track.suffix)
            queueManager.buildMediaItem(
                id = track.id, title = track.title, url = localUrl,
                artist = track.artist, album = track.album,
                artistId = track.artistId, albumId = track.albumId,
                durationMs = (track.duration ?: 0) * 1000L,
                coverArt = track.coverArt, mimeType = mimeType,
                rgTrackGain = track.rgTrackGain,
                rgAlbumGain = track.rgAlbumGain,
                rgTrackPeak = track.rgTrackPeak,
                rgAlbumPeak = track.rgAlbumPeak,
                rgLocalGain = track.rgLocalGain,
                rgLocalPeak = track.rgLocalPeak,
                hasLocalAudio = track.hasLocalAudio,
            )
        }

    private fun buildLocalUrl(trackId: String, serverUrl: String): String {
        // Handle legacy pipe-separated "localUrl|castUrl" format from old queue persistence
        val cleanUrl = serverUrl.substringBefore("|")
        // Legacy migration: extract embedded remote URL from old proxy-format URLs
        val migrated = if (cleanUrl.contains("127.0.0.1:9000/stream") && cleanUrl.contains("url=")) {
            val urlIdx = cleanUrl.indexOf("url=")
            val encoded = cleanUrl.substring(urlIdx + 4).substringBefore('&')
            try {
                java.net.URLDecoder.decode(encoded, "UTF-8")
            } catch (_: Exception) {
                cleanUrl
            }
        } else {
            cleanUrl
        }
        // mediaId/metadata must agree with stream URI id (cache key + bytes).
        return alignStreamUrlToTrackId(trackId, migrated)
    }

    private fun persistenceSave(
        tracks: List<Track>,
        urls: List<String>,
        index: Int,
        contextSize: Int = dualQueue.contextSize,
        src: String = "queueMutation",
    ) {
        val safeCtx = contextSize.coerceIn(0, tracks.size)
        val flags = dualQueue.isUserQueueFlags()
            .let { f -> if (f.size == tracks.size) f else null }
        val autoplay = isAutoplayFlags().takeIf { it.size == tracks.size }
        val late = isLateFlags().takeIf { it.size == tracks.size }
        val idx = index
        // F3 / D7: sample the generation and position at snapshot time. Reading
        // position inside the coroutine persisted "position at execution", which
        // could pair a later position with an older index/context.
        val generation = persistenceManager.nextGeneration()
        val positionMs = PlayerHolder.player?.currentPosition ?: 0L
        scope.launch(kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }) {
            persistenceManager.save(
                tracks,
                urls,
                idx,
                positionMs,
                safeCtx,
                flags,
                dualQueue.entryIds().takeIf { it.size == tracks.size },
                dualQueue.peekNextEntryId(),
                autoplay,
                late,
                generation = generation,
                src = src,
            )
        }
    }

    /** Clear manual Queue only (Spotify/Apple Clear) — keep Continue Playing. */
    fun clearPriorityQueue() {
        if (partyBlocksNative()) {
            clearQueue() // party: remove upcoming session entries after current
            return
        }
        // Capture PRIORITY indices before Dual clear so local Exo can remove
        // high→low without setMediaItems (preserves currently playing CONTEXT).
        val priorityIndices = dualQueue.originIsContextFlags()
            .mapIndexedNotNull { i, isContext -> if (!isContext) i else null }
            .asReversed()
        optimist.snapshot()
        dualQueue.clearPriority()
        if (!PlayerHolder.isCasting) {
            val player = PlayerHolder.player
            if (player != null) {
                for (i in priorityIndices) {
                    if (i in 0 until player.mediaItemCount) player.removeMediaItem(i)
                }
            }
        } else {
            syncDualQueueToPlayer()
        }
        val (tracks, urls) = buildQueueStateFromDual()
        if (tracks.isEmpty()) {
            scope.launch { persistenceManager.clear() }
        } else {
            persistenceSave(tracks, urls, currentCanonicalIndex().coerceAtLeast(0))
        }
        emitClearAndPlayOrCommit(dualQueue.getMerged(), currentCanonicalIndex().coerceAtLeast(0))
    }

    /**
     * Stamp a unique Dual entry id. Must [DualQueueManager.allocateNextEntryId]
     * (not peek) so batch maps (`appendToContext`, `addAllToQueue`, adopt) never
     * collapse every row onto one id.
     */
    private fun MediaItem.ensureEntryId(): MediaItem =
        if (hasQueueEntryId()) this else withQueueEntryId(dualQueue.allocateNextEntryId())

    private fun emitCastOrCommit(action: () -> CastQueueAction) {
        if (PlayerHolder.isCasting) {
            castQueueListener?.invoke(action())
        } else {
            optimist.commit()
        }
    }

    private fun emitCastAddsOrCommit(items: List<MediaItem>, beforeEntryId: Int? = null) {
        if (PlayerHolder.isCasting) {
            if (items.isEmpty()) return
            // One AddAll → one RMC insert → one castAck (ADR-0111). N× Add shared
            // the same revision and produced castAckFail floods in v1.8.0 logs.
            // beforeEntryId null → receiver append (CP tail); set for mid-queue Add to Queue.
            castQueueListener?.invoke(CastQueueAction.AddAll(items, beforeEntryId))
        } else {
            optimist.commit()
        }
    }

    private fun emitClearAndPlayOrCommit(
        merged: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long = 0L,
    ) {
        if (PlayerHolder.isCasting) {
            castQueueListener?.invoke(
                CastQueueAction.ClearAndPlay(merged, startIndex, startPositionMs),
            )
        } else {
            optimist.commit()
        }
    }

    private fun resolveStreamUrl(trackId: String, serverUrl: String): String {
        return serverUrl // Direct URL — ExoPlayer CacheDataSource reads/writes SimpleCache
    }

    /**
     * Start a replacement queue. During Cast, ExoPlayer is only the paused full
     * queue mirror; the single ClearAndPlay command below owns receiver mutation.
     */
    private fun playMergedQueue(
        merged: List<MediaItem>,
        startIndex: Int,
        positionMs: Long = 0L,
    ) {
        A2dpSpeakerHold.clear()
        if (!PlayerHolder.isCasting) {
            queueManager.playAll(merged, startIndex, positionMs)
            return
        }
        val local = PlayerHolder.exoPlayer ?: return
        if (merged.isEmpty()) {
            local.clearMediaItems()
            return
        }
        local.setMediaItems(
            merged,
            startIndex.coerceIn(0, merged.lastIndex),
            positionMs.coerceAtLeast(0L),
        )
    }

    /**
     * Move Dual [contextAnchor] to the live playhead so PRIORITY splices after
     * the currently playing CONTEXT row (Apple/Spotify Play Next). Call only
     * immediately before Play Next / Add to Queue — not on every AUTO (that
     * reorders PRIORITY behind a suffix playhead and can skip Up Next).
     *
     * @return canonical merged index after align (or -1 if empty / unknown)
     */
    private fun alignAnchorToPlayhead(): Int {
        val beforeIds = dualQueue.entryIds()
        val idx = currentCanonicalIndex()
        if (idx < 0) return -1
        dualQueue.alignAnchorToMergedIndex(idx)
        if (beforeIds != dualQueue.entryIds()) {
            // Align reordered PRIORITY relative to context — resync Exo projection.
            syncDualQueueToPlayer()
        }
        return currentCanonicalIndex()
    }

    /**
     * After a single party move, seat [si] only when it is a different row than
     * the live playhead. Moving the playing row keeps its position: no JumpTo
     * and no seek of a stale session clock.
     */
    private fun seatPartyTransportIfPlayheadMoved(si: Int, playWhenReady: Boolean) {
        val playhead = partyPlayheadIndex()
        if (playhead < 0 || playhead == si) return
        playQueueItem(si, playWhenReady = playWhenReady)
    }

    /**
     * Live Dual playhead for party JumpTo: canonical index, else Cast receiver
     * map (identity / customData entryId hint / unstamped mediaId hash).
     */
    private fun partyPlayheadIndex(): Int {
        val current = currentCanonicalIndex()
        if (current >= 0) return current
        if (!PlayerHolder.isCasting) return -1
        return receiverPlayheadIndex() ?: -1
    }

    /**
     * Dual index of the Cast receiver playhead, or null when unmapped.
     * Identity match on [queueEntryId] (queueLoad stamps itemId = entryId).
     * Insert-without-itemId uses [castEntryIdHint] (`customData.entryId`).
     * Exo mirror is the fallback for unstamped rows; the short CastPlayer
     * timeline is not an index space for party JumpTo.
     */
    private fun receiverPlayheadIndex(): Int? {
        val itemId = resolveCastReceiverItemId() ?: return null
        if (itemId == com.google.android.gms.cast.MediaQueueItem.INVALID_ITEM_ID) return null
        val merged = dualQueue.getMerged()
        val hint = castEntryIdHint?.invoke(itemId)?.takeIf { it > 0 && it != itemId }
        if (hint != null) {
            val byHint = merged.indexOfFirst { it.queueEntryId() == hint }
            if (byHint >= 0) return byHint
        }
        val byEntry = merged.indexOfFirst { it.queueEntryId() == itemId }
        if (byEntry >= 0) return byEntry
        val timeline = PlayerHolder.exoPlayer ?: return null
        return resolveLocalIndexFromReceiverId(timeline, itemId, entryIdHint = hint)
            ?.takeIf { it in merged.indices }
    }

    private fun resolveCastReceiverItemId(): Int? {
        castReceiverItemId?.let { return it.invoke() }
        if (!PlayerHolder.isCasting) return null
        return try {
            com.google.android.gms.cast.framework.CastContext
                .getSharedInstance(appContext)
                .sessionManager
                .currentCastSession
                ?.remoteMediaClient
                ?.mediaStatus
                ?.currentItemId
        } catch (_: Throwable) {
            null
        }
    }

    /** Resolve active item into the canonical full queue. */
    private fun currentCanonicalIndex(): Int {
        val merged = dualQueue.getMerged()
        if (merged.isEmpty()) return -1
        val active = PlayerHolder.player
        val activeItem = active?.currentMediaItem
        // Prefer entryId when duplicates share mediaId (Play Next of same track).
        val activeEntryId = activeItem?.queueEntryId() ?: 0
        if (activeEntryId > 0) {
            val byEntry = merged.indexOfFirst { it.queueEntryId() == activeEntryId }
            if (byEntry >= 0) return byEntry
        }
        val activeId = activeItem?.mediaId
        val byId = activeId?.let { id -> merged.indexOfFirst { it.mediaId == id } } ?: -1
        if (byId >= 0) return byId
        // Casting + mediaId miss: fail closed (−1) — never coerce to 0 (false "not last").
        if (PlayerHolder.isCasting) return -1
        val fallbackIndex = active?.currentMediaItemIndex ?: return -1
        return fallbackIndex.coerceIn(0, merged.lastIndex)
    }

    /**
     * Sync DualQueue into ExoPlayer (or the local active player when not casting).
     * Cast device-switch: CastTransferFilter may have truncated Exo — call before
     * [MediaService.loadFullQueueToReceiver] so the receiver gets the full phone queue.
     */
    fun syncDualQueueToPlayer() {
        // Gate Auto adopt for the duration of setMediaItems + settle window.
        noteLocalQueueMutation()
        val merged = dualQueue.getMerged()
        val active = PlayerHolder.player
        val player = if (PlayerHolder.isCasting) PlayerHolder.exoPlayer else active
        player ?: return
        if (merged.isEmpty()) {
            if (!PlayerHolder.isCasting) player.stop()
            player.clearMediaItems()
            return
        }
        // Prefer entryId — same mediaId can appear twice (Play Next of current).
        val activeItem = active?.currentMediaItem
        val activeEntryId = activeItem?.queueEntryId() ?: 0
        val mappedIndex = when {
            activeEntryId > 0 -> merged.indexOfFirst { it.queueEntryId() == activeEntryId }

            else -> {
                val activeId = activeItem?.mediaId
                activeId?.let { id -> merged.indexOfFirst { it.mediaId == id } } ?: -1
            }
        }
        val currentIdx = when {
            mappedIndex >= 0 -> mappedIndex
            PlayerHolder.isCasting -> receiverPlayheadIndex() ?: player.currentMediaItemIndex
            else -> player.currentMediaItemIndex
        }
        // While casting, CastPlayer.currentPosition is often 0 after the remote
        // delegate switch — use approx stream position or Exo, never CastPlayer.
        val currentPos = if (PlayerHolder.isCasting) {
            castApproxPositionMs?.invoke()?.coerceAtLeast(0L)
                ?: player.currentPosition.coerceAtLeast(0L)
        } else {
            active?.currentPosition ?: player.currentPosition
        }
        player.setMediaItems(merged, currentIdx.coerceIn(0, merged.lastIndex), currentPos)
    }

    /** Mark a local Dual→player sync so [shouldAdoptExternalTimeline] stays false briefly. */
    fun noteLocalQueueMutation(suppressMs: Long = LOCAL_QUEUE_ADOPT_SUPPRESS_MS) {
        suppressExternalAdoptUntilElapsedMs = elapsedRealtimeMs() + suppressMs.coerceAtLeast(0L)
    }

    /**
     * False while a local sync may leave player/Dual mediaId lists briefly unequal.
     * Explicit [adoptPlayerTimelineAsContext] (voice search) does not consult this gate.
     */
    fun shouldAdoptExternalTimeline(): Boolean = elapsedRealtimeMs() >= suppressExternalAdoptUntilElapsedMs

    /**
     * ADR-0132: adopt an external player timeline (Android Auto / voice search)
     * into Dual CONTEXT without re-seating the player. Clears PRIORITY so
     * BT resume / process death persist what the car started.
     */
    fun adoptPlayerTimelineAsContext(
        items: List<MediaItem>,
        startIndex: Int = 0,
        sourceName: String = "Android Auto",
    ) {
        if (items.isEmpty()) return
        optimist.snapshot()
        dualQueue.clearPriority()
        val stamped = items.map { it.ensureEntryId() }
        val si = startIndex.coerceIn(0, stamped.lastIndex)
        dualQueue.setContextWithSource(stamped, sourceName, si)
        val (tracks, urls) = buildQueueStateFromDual()
        if (tracks.isEmpty()) {
            scope.launch { persistenceManager.clear() }
        } else {
            persistenceSave(tracks, urls, si.coerceIn(0, tracks.lastIndex))
        }
        optimist.commit()
        android.util.Log.i(
            "ftpmusic-playback",
            "[adoptPlayerTimelineAsContext] items=${stamped.size} start=$si source=$sourceName",
        )
    }

    /** Ordered Dual media ids — used to detect Auto timeline desync (ADR-0132). */
    fun currentQueueMediaIdList(): List<String> = dualQueue.getMerged().map { it.mediaId }
}
