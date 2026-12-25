package com.lucasdss.ftpmusic.app.playback

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.cache.CacheService
import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.QueueDao
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.export.TrackFileExporter
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository
import com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository
import com.lucasdss.ftpmusic.app.data.repository.ShareCreateResult
import com.lucasdss.ftpmusic.app.data.repository.ShareRepository
import com.lucasdss.ftpmusic.app.data.repository.TrackSharer
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import com.lucasdss.ftpmusic.app.ui.player.CastButtonState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Cached artist About fields. Empty when the library has no row for the id. */
private data class ArtistAboutCache(
    val biography: String? = null,
    val publicRating: Double? = null,
    val publicRatingVotes: Int? = null,
)

@HiltViewModel
class PlaybackViewModel @Inject constructor(
    private val provider: PlaybackStateProvider,
    private val playbackManager: PlaybackManager,
    private val favoriteRepository: FavoriteRepository,
    private val storage: SecureStorage,
    private val trackDao: TrackDao,
    private val queueDao: QueueDao,
    private val playlistRepository: PlaylistRepository,
    private val reactionController: CurrentTrackReactionController,
    private val shareRepository: TrackSharer,
    private val trackFileExporter: TrackFileExporter? = null,
    private val cacheService: CacheService? = null,
    private val downloadManager: DownloadManager? = null,
    private val metadataDao: CachedMetadataDao? = null,
    private val dislikeNoticeBus: DislikeNoticeBus = DislikeNoticeBus(),
) : ViewModel() {

    val dislikeNotices: kotlinx.coroutines.flow.SharedFlow<DislikeNotice> = dislikeNoticeBus.notices
    /** Override in JVM tests so export work stays on the test scheduler. */
    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    /** JVM-unit-test convenience: builds a real controller over the same mocks. */
    constructor(
        provider: PlaybackStateProvider,
        playbackManager: PlaybackManager,
        favoriteRepository: FavoriteRepository,
        storage: SecureStorage,
        trackDao: TrackDao,
        queueDao: QueueDao,
        playlistRepository: PlaylistRepository,
        shareRepository: TrackSharer = ShareRepository.NO_OP,
        trackFileExporter: TrackFileExporter? = null,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        cacheService: CacheService? = null,
        downloadManager: DownloadManager? = null,
        metadataDao: CachedMetadataDao? = null,
        dislikeNoticeBus: DislikeNoticeBus = DislikeNoticeBus(),
    ) : this(
        provider,
        playbackManager,
        favoriteRepository,
        storage,
        trackDao,
        queueDao,
        playlistRepository,
        CurrentTrackReactionController(favoriteRepository, trackDao),
        shareRepository,
        trackFileExporter,
        cacheService,
        downloadManager,
        metadataDao,
        dislikeNoticeBus,
    ) {
        this.ioDispatcher = ioDispatcher
    }

    private val authHelper = SubsonicAuthHelper()

    // Non-player state fields managed locally. Underscores distinguish mutable
    // inputs consumed by the combined public state below.
    @Suppress("ktlint:standard:backing-property-naming")
    private val _isStarred = MutableStateFlow(false)

    @Suppress("ktlint:standard:backing-property-naming")
    private val _isDisliked = MutableStateFlow(false)

    @Suppress("ktlint:standard:backing-property-naming")
    private val _trackRating = MutableStateFlow(0)

    @Suppress("ktlint:standard:backing-property-naming")
    private val _sleepTimerEndMs = MutableStateFlow(0L)

    @Suppress("ktlint:standard:backing-property-naming")
    private data class QueueDownloadMarks(
        val localIds: Set<String> = emptySet(),
        val pinnedIds: Set<String> = emptySet(),
    )

    private val _queueDownloadMarks = MutableStateFlow(QueueDownloadMarks())

    /** User pin for the current track. Not the queue's cached-or-downloaded set. */
    @Suppress("ktlint:standard:backing-property-naming")
    private val _currentTrackDownloaded = MutableStateFlow(false)

    @Suppress("ktlint:standard:backing-property-naming")
    private val _artistAbout = MutableStateFlow(ArtistAboutCache())

    /** Recently played tracks for queue sheet history band (ADR-0075). */
    @Suppress("ktlint:standard:backing-property-naming")
    private val _queueHistory = MutableStateFlow<List<QueueHistoryTrack>>(emptyList())
    val queueHistory: StateFlow<List<QueueHistoryTrack>> = _queueHistory.asStateFlow()

    /** Combined state: provider (Player) state + local non-player state. */
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    /** Navigation-scope state (P1): position stripped so a 200 ms tick never
     *  recomposes NavHost/every screen. Collected by NavHost instead of [state];
     *  position is collected separately via [positionMs] in player scopes.
     *  (Flow operators live here, not in composition — lint
     *  FlowOperatorInvokedInComposition gate.) */
    val stateWithoutPosition: StateFlow<PlaybackState> = state
        .map { it.copy(position = 0L) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlaybackState())

    /** High-frequency position (P1): pass-through from the provider so the UI
     *  collects position in its own scope, independent of [state]. */
    val positionMs: StateFlow<Long> = provider.positionMs

    /**
     * Mutation generation for reaction writes. Track-change loader skips DB apply
     * only while [mutationTrackId] still matches and [mutationGeneration] is live.
     * Overlapping same-track toggles each bump generation; older `finally` must not
     * clear a newer in-flight mutation.
     */
    @Volatile
    private var mutationTrackId: String? = null

    private val mutationGeneration = java.util.concurrent.atomic.AtomicInteger(0)

    private val shareMutex = Mutex()

    @Volatile
    private var shareInFlight = false

    init {
        // Restore sleep timer from queue_state (ADR-0074) — NOT PlayerHolder,
        // which is process-local and empty right after process death. The
        // service re-arms from the same row on restart (MediaService.onCreate).
        viewModelScope.launch {
            val persistedEndMs = queueDao.getState()?.sleepTimerEndMs ?: 0L
            if (persistedEndMs > System.currentTimeMillis()) {
                _sleepTimerEndMs.value = persistedEndMs
                syncExtraState()
                provider.armSleepTimer(persistedEndMs)
            }
        }

        viewModelScope.launch {
            // isStarred/isDisliked/trackRating are already carried by
            // provider.playbackState via updateExtraState — only merge the
            // locally-managed sleep timer, downloads and priority size here.
            combine(
                provider.playbackState,
                _sleepTimerEndMs,
                _queueDownloadMarks,
                _currentTrackDownloaded,
                _artistAbout,
            ) { providerState, sleepTimer, marks, pinned, about ->
                providerState.copy(
                    sleepTimerEndMs = sleepTimer,
                    downloadedTrackIds = marks.localIds,
                    pinnedTrackIds = marks.pinnedIds,
                    isCurrentTrackDownloaded = pinned,
                    artistBiography = about.biography,
                    artistPublicRating = about.publicRating,
                    artistPublicRatingVotes = about.publicRatingVotes,
                    priorityQueueSize = playbackManager.priorityQueueSize,
                    contextSource = playbackManager.contextSource
                        ?.takeIf { it.isNotBlank() }
                        ?: providerState.contextSource,
                )
            }.collect { _state.value = it }
        }
        viewModelScope.launch {
            provider.playbackState
                .map { it.currentTrackId }
                .distinctUntilChanged()
                .collect { trackId ->
                    // Load persisted reaction state (like=starred_at, dislike, rating)
                    // from the local DB on every track change — the previous behavior
                    // reset to false without ever reading the persisted values.
                    var starred = false
                    var disliked = false
                    var rating = 0
                    if (trackId != null) {
                        try {
                            val entity = trackDao.getTrack(trackId)
                            // Skip applying only when THIS track still has an in-flight
                            // mutation — never blanket-skip (would leave next track blank).
                            if (trackId == mutationTrackId && mutationGeneration.get() != 0) return@collect
                            starred = entity?.starredAt != null
                            disliked = entity?.isDisliked == true
                            rating = entity?.userRating ?: 0
                        } catch (_: Exception) {}
                    }
                    _isStarred.value = starred
                    _isDisliked.value = disliked
                    _trackRating.value = rating
                    if (trackId != null) {
                        reactionController.publish(
                            CurrentTrackReactionController.Snapshot(
                                trackId = trackId,
                                isStarred = starred,
                                isDisliked = disliked,
                                trackRating = rating,
                            ),
                        )
                    } else {
                        reactionController.clear()
                    }
                    syncExtraState()
                }
        }
        // Session / notification thumbs → keep NP UI in sync.
        viewModelScope.launch {
            reactionController.reactions.collect { snap ->
                if (snap == null) return@collect
                if (snap.trackId != provider.playbackState.value.currentTrackId) return@collect
                if (mutationTrackId == snap.trackId && mutationGeneration.get() != 0) return@collect
                _isStarred.value = snap.isStarred
                _isDisliked.value = snap.isDisliked
                _trackRating.value = snap.trackRating
                syncExtraState()
            }
        }
        viewModelScope.launch {
            provider.playbackState
                .map { it.currentTrackId }
                .distinctUntilChanged()
                .flatMapLatest { trackId -> watchCurrentTrackDownloaded(trackId) }
                .collect { _currentTrackDownloaded.value = it }
        }
        viewModelScope.launch {
            provider.playbackState
                .map { it.artistId }
                .distinctUntilChanged()
                .flatMapLatest { artistId ->
                    flow {
                        val about = loadArtistAbout(artistId)
                        if (provider.playbackState.value.artistId == artistId) {
                            emit(about)
                        }
                    }
                }
                .collect { _artistAbout.value = it }
        }
    }

    /** Room cache only. A miss or a missing DAO stays empty. No Last.fm call. */
    private suspend fun loadArtistAbout(artistId: String?): ArtistAboutCache {
        if (artistId.isNullOrBlank()) return ArtistAboutCache()
        val dao = metadataDao ?: return ArtistAboutCache()
        val row = try {
            dao.getArtistById(artistId)
        } catch (_: Exception) {
            null
        } ?: return ArtistAboutCache()
        return ArtistAboutCache(
            biography = row.biography,
            publicRating = row.publicRating,
            publicRatingVotes = row.publicRatingVotes,
        )
    }

    /**
     * Pin bit for [trackId]. A missing DAO flow (JVM mocks) stays unpinned
     * instead of failing the collector.
     */
    private fun watchCurrentTrackDownloaded(trackId: String?) = when {
        trackId.isNullOrBlank() -> flowOf(false)
        else -> {
            val watched = try {
                trackDao.watchTracksByIds(listOf(trackId))
            } catch (_: Exception) {
                null
            }
            (watched ?: flowOf(emptyList())).map { rows ->
                rows.any { it.id == trackId && it.isDownloaded }
            }
        }
    }

    /**
     * Pin the current track the way album download does: promote a playable
     * auto-cache, otherwise enqueue at priority 1. A pin that is already
     * recorded does nothing. Unpin stays on Downloads.
     */
    fun downloadCurrentTrack(context: android.content.Context? = null) {
        val trackId = provider.playbackState.value.currentTrackId ?: return
        if (_currentTrackDownloaded.value) return
        downloadTrack(trackId, context)
    }

    /**
     * Pin one track the same way album download does.
     * A recorded pin does nothing. A play-cache file is saved immediately.
     * Anything else is queued, including a pin that waits for Wi-Fi.
     */
    fun downloadTrack(trackId: String, context: android.content.Context? = null) {
        if (trackId.isBlank()) return
        val downloads = downloadManager ?: return
        viewModelScope.launch {
            try {
                val alreadyPinned = trackDao.getTracksByIds(listOf(trackId))
                    .any { it.id == trackId && it.isDownloaded }
                if (alreadyPinned) return@launch
                val quality = com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.fromKey(
                    storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY),
                )
                val base = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
                val username = storage.get(SecureStorage.KEY_USERNAME) ?: ""
                val password = storage.get(SecureStorage.KEY_PASSWORD) ?: ""
                val url = authHelper.buildStreamUrl(
                    base,
                    trackId,
                    username,
                    password,
                    maxBitRate = quality.maxBitRate,
                )
                val savedFromCache =
                    downloads.requestDownload(trackId, url, quality) ==
                        com.lucasdss.ftpmusic.app.data.cache.DownloadManager.RequestResult.PROMOTED
                val toastContext = context ?: return@launch
                val message = toastContext.getString(
                    if (savedFromCache) R.string.player_downloaded else R.string.player_download_queued,
                )
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        toastContext,
                        message,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "downloadTrack failed: ${e.message}")
            }
        }
    }

    private fun syncExtraState() {
        provider.updateExtraState(
            isStarred = _isStarred.value,
            sleepTimerEndMs = _sleepTimerEndMs.value,
            downloadedTrackIds = _queueDownloadMarks.value.localIds,
            isDisliked = _isDisliked.value,
            trackRating = _trackRating.value,
        )
    }

    fun playPause() {
        android.util.Log.w("ftpmusic", "DEBUG playPause called, delegating to provider")
        provider.playPause()
    }
    fun skipNext() = provider.skipNext()
    fun skipPrev() = provider.skipPrev()
    fun seekTo(fraction: Float) = provider.seekTo(fraction)
    fun toggleRepeat() = provider.toggleRepeat()
    fun toggleShuffle() = provider.toggleShuffle()
    fun toggleSpeed() = provider.toggleSpeed()
    fun setVolume(volume: Float) = provider.setVolume(volume)
    fun playQueueItem(index: Int) {
        playbackManager.playQueueItem(index)
    }
    fun removeFromQueue(index: Int) = playbackManager.removeFromQueue(index)

    /** Remove selected queue indices with one optimistic snapshot (Cast ACK safe). */
    fun removeFromQueueBatch(indices: Collection<Int>) {
        playbackManager.removeFromQueueBatch(indices)
    }

    fun clearQueue() = playbackManager.clearQueue()

    /** Clear manual Queue only (Spotify / Apple Clear) — keep Continue Playing. */
    fun clearPriorityQueue() = playbackManager.clearPriorityQueue()

    /** Clear Continuous Play Autoplay tail only (ADR-0053). */
    fun clearAutoplayQueue() = playbackManager.clearAutoplayQueue()

    fun isAutoplayFlags(): List<Boolean> = playbackManager.isAutoplayFlags()

    /** ADR-0095: clear sticky NP playback error banner (Holder + provider; no poll resurrect). */
    fun dismissPlaybackError() {
        PlayerHolder.dismissPlaybackError()
        provider.clearPlaybackError()
        _state.value = _state.value.copy(playbackError = null)
    }

    fun setContinuousPlayEnabled(enabled: Boolean) {
        playbackManager.setContinuousPlayEnabled(enabled)
        storage.put(SecureStorage.KEY_CONTINUOUS_PLAY_ENABLED, enabled.toString())
    }

    /**
     * Queue / Now Playing Autoplay kill switch for the **current** context only.
     * Does not rewrite Settings master Continuous Play.
     */
    fun setSessionAutoplayEnabled(enabled: Boolean) {
        playbackManager.setSessionAutoplayEnabled(enabled)
    }

    fun isContinuousPlayEnabled(): Boolean = playbackManager.continuousPlayEnabled

    /** Settings master Continuous Play. */
    val continuousPlayEnabled: StateFlow<Boolean> = playbackManager.continuousPlayEnabledFlow

    /** Session Autoplay for Queue sheet switch (per album/playlist). */
    val sessionAutoplayEnabled: StateFlow<Boolean> = playbackManager.sessionAutoplayEnabledFlow

    fun playStream(url: String, title: String) = playbackManager.playStream(url, title)
    fun persistQueue() {
        playbackManager.persistCurrentQueue()
    }
    fun beginQueueReorder(entryId: Int, fromIndex: Int) = playbackManager.beginQueueReorder(entryId, fromIndex)
    fun commitQueueReorder() = playbackManager.commitQueueReorder()
    fun moveQueueItem(from: Int, to: Int) {
        playbackManager.moveQueueItem(from, to)
    }
    fun getTrackInfo(trackId: String) = playbackManager.getTrackInfo(trackId)

    fun isPriorityFlags(): List<Boolean> = playbackManager.isPriorityFlags()

    /** Rollback the last optimistic queue mutation if the background sync failed. */
    fun queueRollback() {
        playbackManager.queueRollback()
    }

    fun startSleepTimer(minutes: Int) {
        // Enforcement lives in MediaService (survives recents-swipe + process
        // death via persisted queue_state). This ViewModel only mirrors the
        // deadline into shared state and forwards the arm command.
        val endMs = System.currentTimeMillis() + (minutes * 60_000L)
        _sleepTimerEndMs.value = endMs
        syncExtraState()
        provider.armSleepTimer(endMs)
    }

    fun cancelSleepTimer() {
        _sleepTimerEndMs.value = 0L
        syncExtraState()
        provider.cancelSleepTimer()
    }

    fun onCastDisconnected() {
        PlayerHolder.isCasting = false
        PlayerHolder.castDeviceName = null
        CastButtonState.isCasting.value = false
        CastButtonState.connectedDeviceName.value = null
    }

    fun onCastConnected(deviceName: String) {
        // Cast state is now read from Player directly — no-op at ViewModel level
    }

    fun onPauseByUi() {
        // Pause state is now read from Player directly — no-op at ViewModel level
    }

    /** Toggle thumbs-up (like). Like == star on Navidrome; clears dislike. */
    fun toggleLike() {
        val mutationTrackId = provider.playbackState.value.currentTrackId ?: return
        val isStarred = _isStarred.value
        val isDisliked = _isDisliked.value
        // Optimistic UI before repo (ADR UI contract).
        if (isStarred) {
            _isStarred.value = false
        } else {
            _isStarred.value = true
            if (isDisliked) _isDisliked.value = false
        }
        reactionController.publish(
            CurrentTrackReactionController.Snapshot(
                trackId = mutationTrackId,
                isStarred = _isStarred.value,
                isDisliked = _isDisliked.value,
                trackRating = _trackRating.value,
            ),
        )
        syncExtraState()
        this.mutationTrackId = mutationTrackId
        val myGen = mutationGeneration.incrementAndGet()
        viewModelScope.launch {
            // Serialize via CurrentTrackReactionController mutex (ADR-0118).
            try {
                val snap = reactionController.toggleLike(mutationTrackId, wasStarred = isStarred)
                if (provider.playbackState.value.currentTrackId == mutationTrackId &&
                    mutationGeneration.get() == myGen
                ) {
                    _isStarred.value = snap.isStarred
                    _isDisliked.value = snap.isDisliked
                }
            } catch (_: Exception) {
                // Only restore if this generation is still current — never undo a newer tap.
                if (provider.playbackState.value.currentTrackId == mutationTrackId &&
                    mutationGeneration.get() == myGen
                ) {
                    _isStarred.value = isStarred
                    _isDisliked.value = isDisliked
                    reactionController.publish(
                        CurrentTrackReactionController.Snapshot(
                            trackId = mutationTrackId,
                            isStarred = isStarred,
                            isDisliked = isDisliked,
                            trackRating = _trackRating.value,
                        ),
                    )
                }
            } finally {
                mutationGeneration.compareAndSet(myGen, 0)
                if (mutationGeneration.get() == 0) {
                    this@PlaybackViewModel.mutationTrackId = null
                }
            }
            syncExtraState()
        }
    }

    /**
     * Long-press on Now Playing dislike. Bans the current track's artist.
     * Skip and Undo follow the same rules as a track dislike.
     */
    fun dislikeCurrentArtist() {
        if (isRadioNow()) return
        val state = provider.playbackState.value
        val trackId = state.currentTrackId ?: return
        val stateArtistId = state.artistId
        val displayName = state.artist
        viewModelScope.launch(ioDispatcher) {
            val entity = trackDao.getTrack(trackId)
            val artistId = stateArtistId?.takeIf { it.isNotBlank() } ?: entity?.artistId
            if (artistId.isNullOrBlank()) return@launch
            favoriteRepository.dislikeArtist(
                artistId,
                displayName = displayName?.takeIf { it.isNotBlank() } ?: entity?.artist,
            )
        }
    }

    /** Snackbar Undo. Restores a star only when this dislike cleared one. Does not seek. */
    fun undoDislike(undo: DislikeUndo) {
        viewModelScope.launch(ioDispatcher) {
            when (undo) {
                is DislikeUndo.Track -> if (undo.restoreStar) {
                    favoriteRepository.likeTrack(undo.id)
                } else {
                    favoriteRepository.clearDislikeTrack(undo.id)
                }
                is DislikeUndo.Album -> if (undo.restoreStar) {
                    favoriteRepository.likeAlbum(undo.id)
                } else {
                    favoriteRepository.clearDislikeAlbum(undo.id)
                }
                is DislikeUndo.Artist -> if (undo.restoreStar) {
                    favoriteRepository.likeArtist(undo.id)
                } else {
                    favoriteRepository.clearDislikeArtist(undo.id)
                }
            }
            if (undo is DislikeUndo.Track &&
                undo.id == provider.playbackState.value.currentTrackId
            ) {
                _isDisliked.value = false
                if (undo.restoreStar) _isStarred.value = true
                reactionController.publish(
                    CurrentTrackReactionController.Snapshot(
                        trackId = undo.id,
                        isStarred = _isStarred.value,
                        isDisliked = false,
                        trackRating = _trackRating.value,
                    ),
                )
                syncExtraState()
            }
        }
    }

    private fun isRadioNow(): Boolean {
        val state = provider.playbackState.value
        if (state.mediaType == "radio") return true
        val id = state.currentTrackId ?: return false
        return AutoBrowseIds.isRadioMediaId(id)
    }

    /** Toggle thumbs-down (dislike). Local-only; clears like (star) on server best-effort. */
    fun toggleDislike() {
        if (isRadioNow()) return
        val mutationTrackId = provider.playbackState.value.currentTrackId ?: return
        val isStarred = _isStarred.value
        val isDisliked = _isDisliked.value
        if (isDisliked) {
            _isDisliked.value = false
        } else {
            _isDisliked.value = true
            if (isStarred) _isStarred.value = false
        }
        reactionController.publish(
            CurrentTrackReactionController.Snapshot(
                trackId = mutationTrackId,
                isStarred = _isStarred.value,
                isDisliked = _isDisliked.value,
                trackRating = _trackRating.value,
            ),
        )
        syncExtraState()
        this.mutationTrackId = mutationTrackId
        val myGen = mutationGeneration.incrementAndGet()
        viewModelScope.launch {
            try {
                val snap = reactionController.toggleDislike(mutationTrackId, wasDisliked = isDisliked)
                if (provider.playbackState.value.currentTrackId == mutationTrackId &&
                    mutationGeneration.get() == myGen
                ) {
                    _isStarred.value = snap.isStarred
                    _isDisliked.value = snap.isDisliked
                }
            } catch (_: Exception) {
                if (provider.playbackState.value.currentTrackId == mutationTrackId &&
                    mutationGeneration.get() == myGen
                ) {
                    _isDisliked.value = isDisliked
                    _isStarred.value = isStarred
                    reactionController.publish(
                        CurrentTrackReactionController.Snapshot(
                            trackId = mutationTrackId,
                            isStarred = isStarred,
                            isDisliked = isDisliked,
                            trackRating = _trackRating.value,
                        ),
                    )
                }
            } finally {
                mutationGeneration.compareAndSet(myGen, 0)
                if (mutationGeneration.get() == 0) {
                    this@PlaybackViewModel.mutationTrackId = null
                }
            }
            syncExtraState()
        }
    }

    /** Rate the current track 0-5. Local-first write, then best-effort server sync. */
    fun rateCurrent(rating: Int) {
        val mutationTrackId = provider.playbackState.value.currentTrackId ?: return
        val clamped = rating.coerceIn(0, 5)
        val previous = _trackRating.value
        _trackRating.value = clamped
        syncExtraState()
        this.mutationTrackId = mutationTrackId
        val myGen = mutationGeneration.incrementAndGet()
        viewModelScope.launch {
            try {
                favoriteRepository.rateTrack(mutationTrackId, clamped)
                if (provider.playbackState.value.currentTrackId == mutationTrackId &&
                    mutationGeneration.get() == myGen
                ) {
                    _trackRating.value = clamped
                }
            } catch (_: Exception) {
                if (provider.playbackState.value.currentTrackId == mutationTrackId) {
                    _trackRating.value = previous
                }
            } finally {
                mutationGeneration.compareAndSet(myGen, 0)
                if (mutationGeneration.get() == 0) {
                    this@PlaybackViewModel.mutationTrackId = null
                }
            }
            syncExtraState()
        }
    }

    /** Build a stream URL for a given track ID — direct URL, no proxy wrapping. */
    fun buildStreamUrl(trackId: String): String {
        val base = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
        val helper = authHelper
        val username = storage.get(SecureStorage.KEY_USERNAME) ?: ""
        val password = storage.get(SecureStorage.KEY_PASSWORD) ?: ""
        return helper.buildStreamUrl(
            base,
            trackId,
            username,
            password,
        )
    }

    /** Play a single track using the playback manager. */
    fun playSingleTrack(
        track: com.lucasdss.ftpmusic.app.data.model.Track,
        streamUrl: String,
        journalSource: PlaybackManager.JournalSource? = null,
    ) {
        playbackManager.playSingleTrack(track, streamUrl, journalSource = journalSource)
    }

    fun playAll(
        tracks: List<com.lucasdss.ftpmusic.app.data.model.Track>,
        urls: List<String>,
        sourceType: String? = null,
        sourceId: String? = null,
        sourceName: String? = null,
    ) {
        playbackManager.playAlbum(tracks, urls, sourceType = sourceType, sourceId = sourceId, sourceName = sourceName)
    }

    fun shuffleAll(
        tracks: List<com.lucasdss.ftpmusic.app.data.model.Track>,
        urls: List<String>,
        sourceType: String? = null,
        sourceId: String? = null,
        sourceName: String? = null,
    ) {
        playbackManager.shuffleAlbum(
            tracks,
            urls,
            sourceType = sourceType,
            sourceId = sourceId,
            sourceName = sourceName,
        )
    }

    override fun onCleared() {
        super.onCleared()
        // UI state dies with the ViewModel. The service keeps enforcing the
        // timer (and owns PlayerHolder.sleepTimerEndMs) — do NOT clear it here,
        // otherwise a recents-swipe would cancel the pending pause.
        _sleepTimerEndMs.value = 0L
    }

    /**
     * Guest share link for one track via createShare (ADR-0167).
     * Always passes [expiresAtMs]; opens system chooser on success.
     */
    fun shareTrack(
        context: android.content.Context,
        trackId: String,
        title: String,
        artist: String?,
        expiresAtMs: Long,
    ) {
        if (shareInFlight) return
        if (trackId.isBlank()) return
        viewModelScope.launch {
            if (!shareMutex.tryLock()) return@launch
            shareInFlight = true
            try {
                val description = buildString {
                    append(title)
                    val a = artist?.takeIf { it.isNotBlank() }
                    if (a != null) append(" — ").append(a)
                }.ifBlank { null }
                val result = shareRepository.createTrackShare(trackId, description, expiresAtMs)
                withContext(Dispatchers.Main) {
                    when (result) {
                        is ShareCreateResult.Success -> {
                            val artistLabel = artist?.takeIf { it.isNotBlank() }
                                ?: context.getString(R.string.player_share_track_unknown_artist)
                            val shareText = context.getString(
                                R.string.player_share_track_text,
                                title.ifBlank { context.getString(R.string.player_no_track) },
                                artistLabel,
                                result.link.url,
                            )
                            val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(android.content.Intent.EXTRA_TEXT, shareText)
                                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            val chooser = android.content.Intent.createChooser(
                                shareIntent,
                                context.getString(R.string.player_share_track_chooser_title),
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(chooser)
                            android.widget.Toast.makeText(
                                context,
                                context.getString(R.string.player_share_track_success),
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                        ShareCreateResult.Offline -> {
                            android.widget.Toast.makeText(
                                context,
                                context.getString(R.string.player_share_track_offline),
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                        ShareCreateResult.SharingDisabled -> {
                            android.widget.Toast.makeText(
                                context,
                                context.getString(R.string.player_share_track_disabled),
                                android.widget.Toast.LENGTH_LONG,
                            ).show()
                        }
                        is ShareCreateResult.Failed -> {
                            android.util.Log.w("ftpmusic", "shareTrack failed: ${result.message}")
                            android.widget.Toast.makeText(
                                context,
                                context.getString(R.string.player_share_track_failed),
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "shareTrack failed: ${e.message}")
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.player_share_track_failed),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            } finally {
                shareInFlight = false
                shareMutex.unlock()
            }
        }
    }

    /**
     * Share audio file attachment via FileProvider (ADR-0170).
     * [onComplete] runs on main after success or failure (sheet dismiss).
     */
    fun shareTrackFile(
        context: android.content.Context,
        trackId: String,
        title: String,
        artist: String?,
        onComplete: () -> Unit = {},
    ) {
        exportTrackFile(context, trackId, title, artist, saveToDownloads = false, onComplete = onComplete)
    }

    /**
     * Save audio copy into system Downloads (ADR-0170).
     */
    fun saveTrackToDownloads(
        context: android.content.Context,
        trackId: String,
        title: String,
        artist: String?,
        onComplete: () -> Unit = {},
    ) {
        exportTrackFile(context, trackId, title, artist, saveToDownloads = true, onComplete = onComplete)
    }

    private fun exportTrackFile(
        context: android.content.Context,
        trackId: String,
        title: String,
        artist: String?,
        saveToDownloads: Boolean,
        onComplete: () -> Unit,
    ) {
        val exporter = trackFileExporter
        if (exporter == null || shareInFlight || trackId.isBlank()) {
            onComplete()
            return
        }
        viewModelScope.launch {
            if (!shareMutex.tryLock()) {
                onComplete()
                return@launch
            }
            shareInFlight = true
            try {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.player_share_track_preparing),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
                val entity = trackDao.getTrack(trackId)
                val streamUrl = try {
                    buildStreamUrl(trackId).takeIf { it.isNotBlank() }
                } catch (_: Exception) {
                    null
                }
                // Single IO block so materialize + optional MediaStore write finish together
                // (nested Dispatchers.IO races unit-test schedulers).
                val outcome = withContext(ioDispatcher) {
                    when (
                        val result = exporter.materialize(
                            trackId = trackId,
                            title = title.ifBlank { entity?.title.orEmpty() },
                            artist = artist ?: entity?.artist,
                            suffix = entity?.suffix,
                            contentType = entity?.contentType,
                            streamUrl = streamUrl,
                        )
                    ) {
                        is TrackFileExporter.ExportResult.Ready -> {
                            if (saveToDownloads) {
                                TrackExportUi.Saved(exporter.saveToDownloads(result))
                            } else {
                                TrackExportUi.Share(result)
                            }
                        }
                        is TrackFileExporter.ExportResult.Failed ->
                            TrackExportUi.Failed(result.reason)
                    }
                }
                withContext(Dispatchers.Main) {
                    when (outcome) {
                        is TrackExportUi.Saved -> {
                            android.widget.Toast.makeText(
                                context,
                                context.getString(
                                    if (outcome.ok) {
                                        R.string.player_share_track_downloads_success
                                    } else {
                                        R.string.player_share_track_downloads_failed
                                    },
                                ),
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                        is TrackExportUi.Share -> {
                            val shareIntent = exporter.buildShareIntent(outcome.ready)
                            val chooser = android.content.Intent.createChooser(
                                shareIntent,
                                context.getString(R.string.player_share_track_file_chooser_title),
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(chooser)
                            exporter.sweepExports(keep = outcome.ready.file)
                            android.widget.Toast.makeText(
                                context,
                                context.getString(R.string.player_share_track_file_success),
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                        is TrackExportUi.Failed -> {
                            val msg = when (outcome.reason) {
                                TrackFileExporter.FailReason.OFFLINE_NO_CACHE ->
                                    R.string.player_share_track_file_offline
                                TrackFileExporter.FailReason.MEDIASTORE ->
                                    R.string.player_share_track_downloads_failed
                                else ->
                                    if (saveToDownloads) {
                                        R.string.player_share_track_downloads_failed
                                    } else {
                                        R.string.player_share_track_file_failed
                                    }
                            }
                            android.widget.Toast.makeText(
                                context,
                                context.getString(msg),
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "exportTrackFile failed: ${e.message}")
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        context.getString(
                            if (saveToDownloads) {
                                R.string.player_share_track_downloads_failed
                            } else {
                                R.string.player_share_track_file_failed
                            },
                        ),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            } finally {
                shareInFlight = false
                shareMutex.unlock()
                withContext(Dispatchers.Main) { onComplete() }
            }
        }
    }

    /**
     * Save queue as local-first playlist, publish public on Navidrome, share deep link.
     * ADR-0076 — replaces prior server-only shareQueue exception (ADR-0015 row 18).
     */
    fun shareQueue(context: android.content.Context) {
        if (shareInFlight) return
        val trackIds = currentQueueTrackIds()
        if (trackIds.isEmpty()) return
        val playlistName = defaultQueuePlaylistName()

        viewModelScope.launch {
            if (!shareMutex.tryLock()) return@launch
            shareInFlight = true
            try {
                val serverId = playlistRepository.createPlaylistWithTracksSynced(playlistName, trackIds)
                if (serverId == null) {
                    withContext(Dispatchers.Main) {
                        android.widget.Toast.makeText(
                            context,
                            context.getString(R.string.player_share_publish_failed_local),
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                    return@launch
                }
                val published = playlistRepository.setPlaylistPublic(serverId, true)
                if (!published) {
                    withContext(Dispatchers.Main) {
                        android.widget.Toast.makeText(
                            context,
                            context.getString(R.string.player_share_public_failed),
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                    return@launch
                }
                val base = DynamicBaseUrl.url.trimEnd('/')
                val deepLink = "$base/app/#/playlist/$serverId/show"
                val shareText = "\"$playlistName\" (${trackIds.size} tracks)\n$deepLink"
                withContext(Dispatchers.Main) {
                    val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_TEXT, shareText)
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val chooser = android.content.Intent.createChooser(
                        shareIntent,
                        context.getString(R.string.player_share_chooser_title),
                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(chooser)
                    android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.player_share_success, playlistName),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "shareQueue failed: ${e.message}")
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.player_share_failed),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            } finally {
                shareInFlight = false
                shareMutex.unlock()
            }
        }
    }

    /** Default name for save-as-playlist (local-first, ADR-0075). */
    fun defaultQueuePlaylistName(): String {
        val dateStr = java.text.SimpleDateFormat("MMM dd", java.util.Locale.US)
            .format(java.util.Date())
        return "Queue - $dateStr"
    }

    private fun currentQueueTrackIds(): List<String> {
        val player = PlayerHolder.exoPlayer ?: PlayerHolder.player ?: return emptyList()
        if (player.mediaItemCount == 0) return emptyList()
        return (0 until player.mediaItemCount).mapNotNull { i ->
            player.getMediaItemAt(i)?.mediaId?.takeIf { it.isNotEmpty() }
        }
    }

    /** Current + upcoming media ids (exclude finished prefix from history filter). */
    private fun currentAndUpcomingQueueTrackIds(): Set<String> {
        val queuePlayer = PlayerHolder.exoPlayer ?: PlayerHolder.player ?: return emptySet()
        if (queuePlayer.mediaItemCount == 0) return emptySet()
        val activeTrackId = PlayerHolder.player?.currentMediaItem?.mediaId?.takeIf { it.isNotEmpty() }
        val currentIndex = activeTrackId?.let { id ->
            (0 until queuePlayer.mediaItemCount).firstOrNull { i ->
                queuePlayer.getMediaItemAt(i)?.mediaId == id
            }
        } ?: queuePlayer.currentMediaItemIndex.coerceAtLeast(0)
        if (currentIndex < 0) return emptySet()
        return (currentIndex until queuePlayer.mediaItemCount).mapNotNull { i ->
            queuePlayer.getMediaItemAt(i)?.mediaId?.takeIf { it.isNotEmpty() }
        }.toSet()
    }

    /**
     * Save current queue as a local-first playlist (ADR-0075).
     * Unlike [shareQueue], this uses [PlaylistRepository] Room + pending sync.
     */
    fun saveQueueAsPlaylist(context: android.content.Context, name: String) {
        val trackIds = currentQueueTrackIds()
        if (trackIds.isEmpty()) return
        val trimmed = name.trim().ifEmpty { defaultQueuePlaylistName() }
        viewModelScope.launch {
            try {
                val tempId = playlistRepository.createPlaylist(trimmed)
                playlistRepository.addToPlaylist(tempId, trackIds)
                withContext(kotlinx.coroutines.Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.player_save_success, trimmed, trackIds.size),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "saveQueueAsPlaylist failed: ${e.message}")
                withContext(kotlinx.coroutines.Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        context.getString(R.string.player_save_failed),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    /**
     * Refresh Recently Played band. Exclude only current + upcoming so finished
     * tracks still in the Exo prefix can reappear (Apple/Spotify history).
     */
    fun refreshQueueHistory() {
        viewModelScope.launch {
            try {
                val exclude = currentAndUpcomingQueueTrackIds()
                val rows = trackDao.getRecentlyPlayed(limit = 20)
                _queueHistory.value = rows
                    .filter { it.id !in exclude }
                    .map {
                        QueueHistoryTrack(
                            id = it.id,
                            title = it.title,
                            artist = it.artist,
                            coverArtId = it.coverArtUrl,
                        )
                    }
            } catch (_: Exception) {
                _queueHistory.value = emptyList()
            }
        }
    }

    fun playNextFromHistory(trackId: String) {
        viewModelScope.launch {
            try {
                val entity = trackDao.getTrack(trackId) ?: return@launch
                val track = entity.toPlaybackTrack()
                val url = buildStreamUrl(track.id)
                playbackManager.playNext(track, url)
                refreshQueueHistory()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "playNextFromHistory failed: ${e.message}")
            }
        }
    }

    fun refreshQueueDownloadStatus() {
        viewModelScope.launch {
            try {
                // exoPlayer always has the full queue (same as player during local)
                val player = PlayerHolder.exoPlayer ?: PlayerHolder.player ?: return@launch
                val trackIds = (0 until player.mediaItemCount).mapNotNull { i ->
                    player.getMediaItemAt(i)?.mediaId?.takeIf { it.isNotEmpty() }
                }
                if (trackIds.isEmpty()) return@launch
                val entities = trackDao.getTracksByIds(trackIds)
                val pinnedIds = entities.filter { it.isDownloaded }.map { it.id }.toSet()
                val localIds = entities
                    .filter { it.isDownloaded || it.cachedFilePath != null }
                    .map { it.id }
                    .toSet()
                _queueDownloadMarks.value = QueueDownloadMarks(localIds, pinnedIds)
                syncExtraState()
            } catch (_: Exception) {}
        }
    }

    /** Get N tracks from the player queue starting at index 0 (full queue visibility). */
    fun getUpcomingTracks(count: Int): List<UpcomingTrack> {
        // exoPlayer always has the full queue — both local and during Cast
        val player = PlayerHolder.exoPlayer ?: PlayerHolder.player
        val queuePlayer = player ?: return emptyList()
        if (queuePlayer.mediaItemCount == 0) return emptyList()
        // Current track by ID from the ACTIVE player (CastPlayer during Cast) —
        // ExoPlayer's index is stale while the receiver auto-advances.
        // ID-matching is the Cast SDK recommended pattern (index-matching breaks
        // with windowed/shuffled receiver queues).
        val activeTrackId = PlayerHolder.player?.currentMediaItem?.mediaId
            ?.takeIf { it.isNotEmpty() }
        val currentIndex = activeTrackId?.let { id ->
            (0 until queuePlayer.mediaItemCount).firstOrNull { i ->
                queuePlayer.getMediaItemAt(i)?.mediaId == id
            }
        } ?: queuePlayer.currentMediaItemIndex
        if (currentIndex < 0) return emptyList()
        val start = 0
        val end = minOf(currentIndex + count, queuePlayer.mediaItemCount)
        val priorityFlags = playbackManager.isPriorityFlags()
        val lateFlags = playbackManager.isLateFlags()
        val autoplayFlags = playbackManager.isAutoplayFlags()
        val entryIds = playbackManager.entryIds()
        return (start until end).mapNotNull { i ->
            val item = player.getMediaItemAt(i) ?: return@mapNotNull null
            val title = item.mediaMetadata.title?.toString() ?: return@mapNotNull null
            val coverUrl = item.mediaMetadata.artworkUri?.toString()
            val durationMs = item.mediaMetadata.extras?.getLong("duration") ?: 0L
            val rating = item.mediaMetadata.extras?.getInt("userRating")?.takeIf { it > 0 }
            val isLate = lateFlags.getOrElse(i) { false }
            UpcomingTrack(
                title = title,
                artist = item.mediaMetadata.artist?.toString(),
                coverArtUrl = coverUrl,
                durationMs = durationMs,
                userRating = rating,
                isCurrent = i == currentIndex,
                trackId = item.mediaId.takeIf { it.isNotEmpty() },
                artistId = item.mediaMetadata.extras?.getString("artistId")?.takeIf { it.isNotBlank() },
                albumId = item.mediaMetadata.extras?.getString("albumId")?.takeIf { it.isNotBlank() },
                queueIndex = i,
                entryId = entryIds.getOrElse(i) { item.queueEntryId() },
                isPriority = priorityFlags.getOrElse(i) { false },
                isLate = isLate,
                isAutoplay = autoplayFlags.getOrElse(i) { false } || item.isAutoplay(),
            )
        }
    }
}

@androidx.compose.runtime.Stable
data class UpcomingTrack(
    val title: String,
    val artist: String? = null,
    val coverArtUrl: String? = null,
    val durationMs: Long = 0L,
    val userRating: Int? = null,
    val isCurrent: Boolean = false,
    val trackId: String? = null,
    val artistId: String? = null,
    val albumId: String? = null,
    val queueIndex: Int = 0,
    /** Stable Dual-queue entry id (>0) for reorder keys; 0 = fall back to index. */
    val entryId: Int = 0,
    /** PRIORITY or LATE (user-added). */
    val isPriority: Boolean = false,
    /** ADR-0135 session_end Add to Queue band. */
    val isLate: Boolean = false,
    val isAutoplay: Boolean = false,
)

/** Recently played row for queue sheet history band (ADR-0075). */
@androidx.compose.runtime.Immutable
data class QueueHistoryTrack(
    val id: String,
    val title: String,
    val artist: String? = null,
    val coverArtId: String? = null,
)

/** Internal UI outcome after track file materialize (ADR-0170). */
private sealed class TrackExportUi {
    data class Saved(val ok: Boolean) : TrackExportUi()
    data class Share(val ready: TrackFileExporter.ExportResult.Ready) : TrackExportUi()
    data class Failed(val reason: TrackFileExporter.FailReason) : TrackExportUi()
}
