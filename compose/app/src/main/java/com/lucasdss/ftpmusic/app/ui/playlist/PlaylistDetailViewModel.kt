package com.lucasdss.ftpmusic.app.ui.playlist

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lucasdss.ftpmusic.app.data.cache.CacheService
import com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind
import com.lucasdss.ftpmusic.app.data.cover.CollectionCoverStore
import com.lucasdss.ftpmusic.app.data.db.CacheQueueDao
import com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeDao
import com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistDao
import com.lucasdss.ftpmusic.app.data.db.PlaylistEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistEntryEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistPendingEntryEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistSyncWorker
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.model.ReplayGainParse
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository
import com.lucasdss.ftpmusic.app.data.repository.ServerPlaylistParser
import com.lucasdss.ftpmusic.app.data.repository.entrySnapshot
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.playback.LoudnessTrackEnricher
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.playback.toPlaybackTrack
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class PlaylistDetailState(
    val playlist: PlaylistEntity? = null,
    val tracks: List<Track> = emptyList(),
    /** ADR-0171: unresolved external-import rows (not playable). */
    val pendingEntries: List<PlaylistPendingEntryEntity> = emptyList(),
    val isLoading: Boolean = false,
    val isSyncing: Boolean = false,
    val error: String? = null,
    val isConflicted: Boolean = false,
    val conflictMessage: String? = null,
    /** Track list reactions (ADR-0104). */
    val likedTrackIds: Set<String> = emptySet(),
    val dislikedTrackIds: Set<String> = emptySet(),
    /** ADR-0175: owner (or unset owner) may toggle public/private. */
    val canEditVisibility: Boolean = false,
)

@HiltViewModel
class PlaylistDetailViewModel @Inject constructor(
    private val api: SubsonicApi,
    private val playlistDao: PlaylistDao,
    private val pendingChangeDao: PendingPlaylistChangeDao,
    private val syncWorker: PlaylistSyncWorker,
    private val trackDao: TrackDao,
    private val playbackManager: PlaybackManager,
    private val cacheService: CacheService,
    private val downloadManager: com.lucasdss.ftpmusic.app.data.cache.DownloadManager,
    private val cacheQueueDao: CacheQueueDao,
    private val storage: SecureStorage,
    private val favoriteRepository: com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository,
    private val playlistRepository: PlaylistRepository,
    private val coverStore: CollectionCoverStore,
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(PlaylistDetailState())
    val state: StateFlow<PlaylistDetailState> = _state.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    fun clearToast() {
        _toast.value = null
    }

    private val trackReactions =
        com.lucasdss.ftpmusic.app.data.favorites.TrackListReactionCoordinator(favoriteRepository)
    private var trackReactionWatchJob: kotlinx.coroutines.Job? = null

    private val auth = SubsonicAuthHelper()
    private var username: String = ""
    private var password: String = ""

    init {
        viewModelScope.launch {
            state.map { it.tracks.map { t -> t.id } }
                .distinctUntilChanged()
                .collect { ids -> watchTrackReactions(ids) }
        }
    }

    private fun visibilityGate(playlist: PlaylistEntity?): Boolean =
        PlaylistDetailChrome.showVisibilityAction(playlist?.owner, username)

    private fun watchTrackReactions(trackIds: List<String>) {
        trackReactionWatchJob?.cancel()
        if (trackIds.isEmpty()) {
            _state.value = _state.value.copy(
                likedTrackIds = emptySet(),
                dislikedTrackIds = emptySet(),
            )
            return
        }
        trackReactionWatchJob = viewModelScope.launch {
            try {
                trackDao.watchTracksByIds(trackIds).collect { entities ->
                    val sets = trackReactions.setsFromEntities(entities)
                    _state.value = _state.value.copy(
                        likedTrackIds = sets.liked,
                        dislikedTrackIds = sets.disliked,
                    )
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-playlist", "watchTrackReactions: ${e.message}")
            }
        }
    }

    fun toggleTrackLike(trackId: String) {
        val current = com.lucasdss.ftpmusic.app.data.favorites.TrackListReactionCoordinator.Sets(
            liked = _state.value.likedTrackIds,
            disliked = _state.value.dislikedTrackIds,
        )
        trackReactions.toggleLike(trackId, current, viewModelScope) { sets ->
            _state.value = _state.value.copy(
                likedTrackIds = sets.liked,
                dislikedTrackIds = sets.disliked,
            )
        }
    }

    fun toggleTrackDislike(trackId: String) {
        val current = com.lucasdss.ftpmusic.app.data.favorites.TrackListReactionCoordinator.Sets(
            liked = _state.value.likedTrackIds,
            disliked = _state.value.dislikedTrackIds,
        )
        trackReactions.toggleDislike(trackId, current, viewModelScope) { sets ->
            _state.value = _state.value.copy(
                likedTrackIds = sets.liked,
                dislikedTrackIds = sets.disliked,
            )
        }
    }

    fun loadPlaylist(playlistId: String) {
        if (playlistId.isBlank()) {
            _state.value = _state.value.copy(error = "Invalid playlist ID", isLoading = false)
            return
        }
        username = storage.get(SecureStorage.KEY_USERNAME) ?: ""
        password = storage.get(SecureStorage.KEY_PASSWORD) ?: ""
        viewModelScope.launch {
            if (_state.value.isLoading) return@launch
            _state.value = _state.value.copy(isLoading = true)
            try {
                // Load from local database first
                val cached = playlistDao.getById(playlistId)
                if (cached != null) {
                    _state.value = _state.value.copy(
                        playlist = cached,
                        isConflicted = cached.isConflicted,
                        conflictMessage = cached.conflictMessage,
                        canEditVisibility = visibilityGate(cached),
                    )
                }
                // Load tracks from database
                val entries = playlistDao.getEntries(playlistId)
                val pending = playlistRepository.getPendingEntries(playlistId)
                if (entries.isNotEmpty()) {
                    val trackIds = entries.map { it.trackId }
                    val trackEntities = trackDao.getTracksByIds(trackIds)
                    val trackMap = trackEntities.associateBy { it.id }
                    val tracks = entries.asSequence().mapNotNull { entry ->
                        trackMap[entry.trackId]?.toPlaybackTrack()
                    }.distinctBy { it.id }.toList()
                    _state.value = _state.value.copy(
                        tracks = tracks,
                        pendingEntries = pending,
                        isLoading = false,
                    )
                } else {
                    _state.value = _state.value.copy(
                        pendingEntries = pending,
                        isLoading = false,
                    )
                }
                // Background refresh from server (updates metadata + entries)
                refreshFromServer(playlistId, cached)
            } catch (e: Exception) {
                _state.value = _state.value.copy(isLoading = false, error = "Failed to load playlist")
            }
        }
    }

    private suspend fun refreshFromServer(playlistId: String, cached: PlaylistEntity?) {
        try {
            val beforeEntries = try {
                playlistDao.getEntries(playlistId).entrySnapshot()
            } catch (_: Exception) {
                null
            }
            val authParams = auth.buildAuthParams(username, password)
            val response = api.getPlaylist(authParams, id = playlistId)
            if (!auth.checkResponseStatus(response)) return
            val parsed = ServerPlaylistParser.parsePlaylist(response, playlistId) ?: return
            val effectiveSongCount = parsed.songCount
                ?: maxOf(cached?.trackCount ?: 0, beforeEntries?.size ?: 0)
            val malformedEntries = parsed.songs.isEmpty() && effectiveSongCount > 0
            val tracks = parsed.songs.map { it.toTrack() }

            // Re-check after network: local reorder in flight, outbound pending
            // (sync_tracks etc.), or a local entry change during the fetch — do
            // not wipe Room. Count alone never blocks a legitimate server shrink.
            // Any DB error/unknown snapshot fails closed (metadata only).
            val pendingAfter: Int? = try {
                pendingChangeDao.pendingCountForPlaylist(playlistId)
            } catch (_: Exception) {
                null
            }
            val afterEntries = try {
                playlistDao.getEntries(playlistId).entrySnapshot()
            } catch (_: Exception) {
                null
            }
            val snapshotUnavailable = beforeEntries == null || afterEntries == null
            val localChangedDuringFetch = !snapshotUnavailable && afterEntries != beforeEntries
            val pendingMaybe = pendingAfter == null || pendingAfter > 0
            val serverOwner = parsed.owner
            val serverPublic = parsed.isPublic ?: false
            // ADR-0175: pending set_public (or any outbound) must keep optimistic
            // local isPublic — server meta can lag until flush completes.
            val resolvedPublic = if (pendingMaybe && cached != null) {
                cached.isPublic
            } else {
                serverPublic
            }
            val playlistMeta = cached?.copy(
                name = parsed.name ?: cached.name,
                owner = serverOwner ?: cached.owner,
                isPublic = resolvedPublic,
                trackCount = parsed.songCount ?: cached.trackCount,
                coverArt = parsed.coverArt ?: cached.coverArt,
                isConflicted = false,
                conflictMessage = null,
                lastSyncedAt = System.currentTimeMillis(),
            ) ?: PlaylistEntity(
                id = parsed.id,
                name = parsed.name ?: "Playlist",
                owner = serverOwner,
                isPublic = serverPublic,
                trackCount = parsed.songCount ?: 0,
                coverArt = parsed.coverArt,
                lastSyncedAt = System.currentTimeMillis(),
            )
            val skipEntryWipe = reorderPersistPending() ||
                pendingMaybe ||
                snapshotUnavailable ||
                localChangedDuringFetch ||
                malformedEntries
            val uiTracks = kotlinx.coroutines.withContext(ioDispatcher) {
                if (skipEntryWipe) {
                    playlistDao.upsertAll(listOf(playlistMeta))
                    null
                } else {
                    // Batch save track entities (includes OpenSubsonic replayGain when present)
                    val trackEntities = parsed.songs.map { it.toTrackEntity() }
                    if (trackEntities.isNotEmpty()) trackDao.upsertTracksPreserveCache(trackEntities)
                    playlistDao.upsertImportedPlaylist(
                        playlistMeta,
                        tracks.mapIndexed { idx, t ->
                            PlaylistEntryEntity(playlistId = playlistId, trackId = t.id, position = idx)
                        },
                    )
                    LoudnessTrackEnricher.enrich(trackDao, tracks.distinctBy { it.id })
                }
            }

            // Update UI with fresh server data, clearing any conflict state
            val gate = visibilityGate(playlistMeta)
            _state.value = if (skipEntryWipe) {
                _state.value.copy(
                    playlist = playlistMeta,
                    isLoading = false,
                    error = null,
                    isConflicted = false,
                    conflictMessage = null,
                    canEditVisibility = gate,
                )
            } else {
                _state.value.copy(
                    playlist = playlistMeta,
                    tracks = uiTracks ?: tracks.distinctBy { it.id },
                    isLoading = false,
                    error = null,
                    isConflicted = false,
                    conflictMessage = null,
                    canEditVisibility = gate,
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-playlist", "Background refresh failed for $playlistId")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-playlist",
                "Background refresh failed for $playlistId",
                e,
            )
        }
    }

    /** Sync playlist tracks from server — upserts tracks, optionally downloads. */
    fun syncFromServer() {
        val playlistId = _state.value.playlist?.id ?: return
        viewModelScope.launch {
            if (_state.value.isSyncing) return@launch
            _state.value = _state.value.copy(isSyncing = true)
            try {
                val pendingBefore: Int? = try {
                    pendingChangeDao.pendingCountForPlaylist(playlistId)
                } catch (_: Exception) {
                    null
                }
                if (pendingBefore == null) {
                    _state.value = _state.value.copy(
                        isSyncing = false,
                        error = "Sync failed: pending changes not verified",
                    )
                    return@launch
                }
                if (pendingBefore > 0) {
                    syncWorker.flushNowAndAwait()
                    val remaining = try {
                        pendingChangeDao.pendingCountForPlaylist(playlistId)
                    } catch (_: Exception) {
                        1
                    }
                    if (remaining > 0) {
                        _state.value = _state.value.copy(
                            isSyncing = false,
                            error = "Sync failed: pending changes not saved",
                        )
                        return@launch
                    }
                }
                val autoDownload =
                    storage.get(SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS)?.toBooleanStrictOrNull() ?: true
                val beforeEntries = try {
                    playlistDao.getEntries(playlistId).entrySnapshot()
                } catch (_: Exception) {
                    null
                }
                val authParams = auth.buildAuthParams(username, password)
                val response = api.getPlaylist(authParams, id = playlistId)
                if (!auth.checkResponseStatus(response)) {
                    _state.value = _state.value.copy(isSyncing = false, error = auth.getResponseError(response))
                    return@launch
                }
                val parsed = ServerPlaylistParser.parsePlaylist(response, playlistId)
                if (parsed == null) {
                    _state.value = _state.value.copy(isSyncing = false, error = "Sync failed: malformed response")
                    return@launch
                }
                val cachedMeta = playlistDao.getById(playlistId)
                val effectiveSongCount = parsed.songCount
                    ?: maxOf(cachedMeta?.trackCount ?: 0, beforeEntries?.size ?: 0)
                if (parsed.songs.isEmpty() && effectiveSongCount > 0) {
                    _state.value = _state.value.copy(
                        isSyncing = false,
                        error = "Sync failed: malformed playlist",
                    )
                    return@launch
                }
                val pendingAfter: Int? = try {
                    pendingChangeDao.pendingCountForPlaylist(playlistId)
                } catch (_: Exception) {
                    null
                }
                val afterEntries = try {
                    playlistDao.getEntries(playlistId).entrySnapshot()
                } catch (_: Exception) {
                    null
                }
                if (pendingAfter == null || pendingAfter > 0 ||
                    beforeEntries == null || afterEntries == null ||
                    beforeEntries != afterEntries
                ) {
                    _state.value = _state.value.copy(
                        isSyncing = false,
                        error = "Sync failed: playlist changed locally during sync",
                    )
                    return@launch
                }
                val (tracks, updatedMeta) = kotlinx.coroutines.withContext(ioDispatcher) {
                    val mappedTracks = parsed.songs.map { it.toTrack() }
                    val trackEntities = parsed.songs.map { it.toTrackEntity() }
                    if (trackEntities.isNotEmpty()) trackDao.upsertTracksPreserveCache(trackEntities)
                    val entryEntities = mappedTracks.mapIndexed { index, track ->
                        PlaylistEntryEntity(playlistId = playlistId, trackId = track.id, position = index)
                    }
                    val meta = (cachedMeta ?: PlaylistEntity(id = playlistId, name = "Playlist")).copy(
                        name = parsed.name ?: cachedMeta?.name ?: "Playlist",
                        comment = parsed.comment ?: cachedMeta?.comment,
                        owner = parsed.owner ?: cachedMeta?.owner,
                        isPublic = parsed.isPublic ?: cachedMeta?.isPublic ?: false,
                        trackCount = mappedTracks.size,
                        coverArt = parsed.coverArt ?: cachedMeta?.coverArt,
                        updatedAt = System.currentTimeMillis(),
                        lastSyncedAt = System.currentTimeMillis(),
                    )
                    playlistDao.upsertImportedPlaylist(meta, entryEntities)
                    if (autoDownload) {
                        val quality = com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.fromKey(
                            storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY),
                        )
                        val serverUrl = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
                        for (track in mappedTracks.distinctBy { it.id }) {
                            try {
                                val streamUrl = auth.buildStreamUrl(
                                    serverUrl,
                                    track.id,
                                    username,
                                    password,
                                    maxBitRate = quality.maxBitRate,
                                )
                                downloadManager.requestDownload(track.id, streamUrl, quality)
                            } catch (e: Exception) {
                                android.util.Log.w("ftpmusic-playlist", "autoDownload enqueue failed ${track.id}: ${e.message}")
                                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                                    "ftpmusic-playlist",
                                    "autoDownload failed trackId=${track.id}",
                                    e,
                                )
                            }
                        }
                    }
                    mappedTracks to meta
                }
                _state.value = _state.value.copy(
                    playlist = updatedMeta,
                    tracks = tracks.distinctBy { it.id },
                    isSyncing = false,
                    error = null,
                    canEditVisibility = visibilityGate(updatedMeta),
                )
                refreshCacheStatus(tracks.map { it.id })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-playlist", "syncFromServer failed: ${e.message}")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-playlist",
                    "syncFromServer failed for $playlistId",
                    e,
                )
                _state.value = _state.value.copy(isSyncing = false, error = "Sync failed: ${e.message}")
            }
        }
    }

    fun playAll() {
        val tracks = _state.value.tracks
        if (tracks.isEmpty()) return
        val urls = tracks.map { buildStreamUrl(it.id) }
        val playlist = _state.value.playlist
        val started = if (playlist != null) {
            playbackManager.tryStartContext(
                tracks,
                urls,
                sourceType = "playlist",
                sourceId = playlist.id,
                sourceName = playlist.name,
            )
        } else {
            playbackManager.tryStartContext(tracks, urls)
        }
        if (!started) _showOverwriteModal.value = true
    }

    private val _showOverwriteModal = kotlinx.coroutines.flow.MutableStateFlow(false)
    val showOverwriteModal: kotlinx.coroutines.flow.StateFlow<Boolean> = _showOverwriteModal

    fun resolveOverwrite(clearAndPlay: Boolean) {
        _showOverwriteModal.value = false
        playbackManager.resolveOverwrite(clearAndPlay)
    }

    fun shuffle() {
        val tracks = _state.value.tracks
        if (tracks.isEmpty()) return
        val urls = tracks.map { buildStreamUrl(it.id) }
        val playlist = _state.value.playlist
        val started = if (playlist != null) {
            playbackManager.tryShuffleContext(
                tracks,
                urls,
                sourceType = "playlist",
                sourceId = playlist.id,
                sourceName = playlist.name,
            )
        } else {
            playbackManager.tryShuffleContext(tracks, urls)
        }
        if (!started) _showOverwriteModal.value = true
    }

    fun playTrack(index: Int) {
        val tracks = _state.value.tracks
        if (index < 0 || index >= tracks.size) return
        val urls = tracks.map { buildStreamUrl(it.id) }
        val playlist = _state.value.playlist
        // Journal-only source: keep Priority intact on a track tap (CP-1/CP-12).
        playbackManager.playAlbum(
            tracks,
            urls,
            startIndex = index,
            journalSource = playlist?.let {
                PlaybackManager.JournalSource(type = "playlist", id = it.id, name = it.name)
            },
        )
    }

    fun addToQueue() {
        val tracks = _state.value.tracks
        val urls = tracks.map { buildStreamUrl(it.id) }
        tracks.zip(urls).forEach { (track, url) ->
            playbackManager.addToQueue(track, url)
        }
    }

    /** Insert all playlist tracks at the front of the Priority Queue (Play Next). */
    fun playNextAll() {
        val tracks = _state.value.tracks
        if (tracks.isEmpty()) return
        val urls = tracks.map { buildStreamUrl(it.id) }
        // Reverse so the FIRST track ends up playing next.
        tracks.zip(urls).reversed().forEach { (track, url) ->
            playbackManager.playNext(track, url)
        }
    }

    fun addToQueueTrack(track: Track, url: String) {
        playbackManager.addToQueue(track, url)
    }

    fun playNext(index: Int) {
        val tracks = _state.value.tracks
        if (index < 0 || index >= tracks.size) return
        val track = tracks[index]
        val url = buildStreamUrl(track.id)
        playbackManager.playNext(track, url)
    }

    /** Remove a single track from this playlist (local-first + background sync). */
    fun removeFromPlaylist(trackId: String) {
        val playlist = _state.value.playlist ?: return
        viewModelScope.launch {
            try {
                playlistDao.removeEntry(playlist.id, trackId)
                // Update local state
                val updatedTracks = _state.value.tracks.filter { it.id != trackId }
                val updatedMeta = playlist.copy(
                    trackCount = updatedTracks.size,
                    updatedAt = System.currentTimeMillis(),
                )
                playlistDao.upsertAll(listOf(updatedMeta))
                _state.value = _state.value.copy(
                    playlist = updatedMeta,
                    tracks = updatedTracks,
                )
                // Full-replace sync (matches moveTrack): immune to index drift
                // because the server order is rebuilt from local entries.
                pendingChangeDao.insert(
                    PendingPlaylistChangeEntity(
                        playlistId = playlist.id,
                        changeType = "sync_tracks",
                        payload = updatedTracks.joinToString(",") { it.id },
                    ),
                )
                syncWorker.flushNow()
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-playlist",
                    "removeFromPlaylist playlistId=${playlist.id} trackId=$trackId",
                )
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-playlist", "removeFromPlaylist failed: ${e.message}")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-playlist",
                    "removeFromPlaylist failed",
                    e,
                )
            }
        }
    }

    /** Add tracks from this playlist to another playlist. */
    fun addToPlaylist(targetPlaylistId: String, trackIds: List<String>) {
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            try {
                val existingEntries = playlistDao.getEntries(targetPlaylistId)
                val existingIds = existingEntries.map { it.trackId }.toSet()
                val newTrackIds = trackIds.filter { it !in existingIds }.distinct()
                if (newTrackIds.isEmpty()) {
                    _toast.value = "Already in playlist"
                    return@launch
                }
                val nextPosition = (existingEntries.maxOfOrNull { it.position } ?: -1) + 1
                val newEntries = newTrackIds.mapIndexed { idx, tid ->
                    PlaylistEntryEntity(playlistId = targetPlaylistId, trackId = tid, position = nextPosition + idx)
                }
                playlistDao.upsertEntries(newEntries)
                val meta = playlistDao.getById(targetPlaylistId)
                if (meta != null) {
                    playlistDao.upsertAll(
                        listOf(
                            meta.copy(
                                trackCount = existingEntries.size + newTrackIds.size,
                                updatedAt = System.currentTimeMillis(),
                            ),
                        ),
                    )
                }
                pendingChangeDao.insert(
                    PendingPlaylistChangeEntity(
                        playlistId = targetPlaylistId,
                        changeType = "add_tracks",
                        // Payload = actually-added ids only (avoid server dupes).
                        payload = newTrackIds.joinToString(","),
                    ),
                )
                syncWorker.flushNow()
                // Auto-download tracks if setting is enabled
                val autoDownload =
                    storage.get(SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS)?.toBooleanStrictOrNull() ?: true
                if (autoDownload) {
                    newTrackIds.forEach { tid ->
                        try {
                            val quality = com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.fromKey(
                                storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY),
                            )
                            val serverUrl = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
                            val streamUrl = auth.buildStreamUrl(serverUrl, tid, username, password, maxBitRate = quality.maxBitRate)
                            downloadManager.requestDownload(tid, streamUrl, quality)
                        } catch (e: Exception) {
                            android.util.Log.w("ftpmusic-playlist", "autoDownload enqueue failed $tid: ${e.message}")
                            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                                "ftpmusic-playlist",
                                "autoDownload failed trackId=$tid",
                                e,
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-playlist", "addToPlaylist failed: ${e.message}")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-playlist",
                    "addToPlaylist failed",
                    e,
                )
            }
        }
    }

    /**
     * Add tracks INTO this playlist (from the "Add Songs" picker). Local-first:
     * dedupes against existing entries, appends at the next position, updates
     * local state immediately, then enqueues a background `add_tracks` sync and
     * optionally auto-downloads (mirrors [addToPlaylist] + [syncFromServer]).
     */
    fun addTracksToThisPlaylist(trackIds: List<String>) {
        val playlist = _state.value.playlist ?: return
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            try {
                val existingEntries = playlistDao.getEntries(playlist.id)
                val existingIds = existingEntries.map { it.trackId }.toSet()
                val newIds = trackIds.distinct().filter { it !in existingIds }
                if (newIds.isEmpty()) return@launch
                val nextPosition = (existingEntries.maxOfOrNull { it.position } ?: -1) + 1
                playlistDao.upsertEntries(
                    newIds.mapIndexed { idx, tid ->
                        PlaylistEntryEntity(playlistId = playlist.id, trackId = tid, position = nextPosition + idx)
                    },
                )
                // Persist + map track entities so the rows render offline.
                val entityById = trackDao.getTracksByIds(newIds).associateBy { it.id }
                val newTracks = newIds.mapNotNull { entityById[it]?.toPlaybackTrack() }
                val updatedTracks = (_state.value.tracks + newTracks).distinctBy { it.id }
                val updatedMeta = playlist.copy(
                    trackCount = updatedTracks.size,
                    updatedAt = System.currentTimeMillis(),
                )
                playlistDao.upsertAll(listOf(updatedMeta))
                _state.value = _state.value.copy(playlist = updatedMeta, tracks = updatedTracks)
                // Enqueue background sync
                pendingChangeDao.insert(
                    PendingPlaylistChangeEntity(
                        playlistId = playlist.id,
                        changeType = "add_tracks",
                        payload = newIds.joinToString(","),
                    ),
                )
                syncWorker.flushNow()
                // Auto-download tracks if setting is enabled (same as addToPlaylist)
                val autoDownload =
                    storage.get(SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS)?.toBooleanStrictOrNull() ?: true
                if (autoDownload) {
                    newIds.forEach { tid ->
                        try {
                            val quality = com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.fromKey(
                                storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY),
                            )
                            val serverUrl = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
                            val streamUrl = auth.buildStreamUrl(serverUrl, tid, username, password, maxBitRate = quality.maxBitRate)
                            downloadManager.requestDownload(tid, streamUrl, quality)
                        } catch (e: Exception) {
                            android.util.Log.w("ftpmusic-playlist", "autoDownload enqueue failed $tid: ${e.message}")
                            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                                "ftpmusic-playlist",
                                "autoDownload failed trackId=$tid",
                                e,
                            )
                        }
                    }
                }
                refreshCacheStatus(updatedTracks.map { it.id })
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-playlist", "addTracksToThisPlaylist failed: ${e.message}")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-playlist",
                    "addTracksToThisPlaylist failed",
                    e,
                )
            }
        }
    }

    /** Search the local track catalog for the Add Songs picker. */
    suspend fun searchPickerTracks(query: String): List<com.lucasdss.ftpmusic.app.data.db.TrackEntity> =
        trackDao.searchAllTracks(com.lucasdss.ftpmusic.app.data.search.SearchQueryNormalizer.escapeLike(query))

    /** Recently played tracks shown as Add Songs picker suggestions. */
    suspend fun pickerSuggestions(): List<com.lucasdss.ftpmusic.app.data.db.TrackEntity> =
        trackDao.getRecentlyPlayed(limit = 50)

    private var reorderCommitJob: kotlinx.coroutines.Job? = null
    private val reorderMutex = Mutex()
    /** Bumped on every local order mutation; stale persist jobs short-circuit. */
    private var orderVersion: Long = 0L

    /** True while a reorder debounce or Room persist is in flight (blocks refresh wipe). */
    private fun reorderPersistPending(): Boolean =
        reorderCommitJob?.isActive == true || reorderMutex.isLocked

    /** In-memory reorder during drag; persists once via coalesced [commitTrackOrder]. */
    fun applyLocalReorder(fromIndex: Int, toIndex: Int) {
        val tracks = _state.value.tracks
        if (fromIndex < 0 || fromIndex >= tracks.size || toIndex < 0 || toIndex >= tracks.size) return
        if (fromIndex == toIndex) return
        val mutable = tracks.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        _state.value = _state.value.copy(tracks = mutable)
        val version = ++orderVersion
        reorderCommitJob?.cancel()
        reorderCommitJob = viewModelScope.launch {
            kotlinx.coroutines.delay(350)
            persistTrackOrder(version)
        }
    }

    /** Persist current [state.tracks] order + one coalesced `sync_tracks`. */
    fun commitTrackOrder() {
        val version = orderVersion
        reorderCommitJob?.cancel()
        reorderCommitJob = viewModelScope.launch {
            persistTrackOrder(version)
        }
    }

    private suspend fun persistTrackOrder(version: Long) {
        val playlist = _state.value.playlist ?: return
        val tracks = _state.value.tracks
        if (tracks.isEmpty()) return
        reorderMutex.withLock {
            if (version != orderVersion) return@withLock
            try {
                playlistDao.clearEntries(playlist.id)
                val entries = tracks.mapIndexed { idx, track ->
                    PlaylistEntryEntity(playlistId = playlist.id, trackId = track.id, position = idx)
                }
                playlistDao.upsertEntries(entries)
                pendingChangeDao.insert(
                    PendingPlaylistChangeEntity(
                        playlistId = playlist.id,
                        changeType = "sync_tracks",
                        payload = tracks.joinToString(",") { it.id },
                    ),
                )
                syncWorker.flushNow()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-playlist", "commitTrackOrder failed: ${e.message}")
            }
        }
    }

    /** Move a track from fromIndex to toIndex within this playlist. */
    fun moveTrack(fromIndex: Int, toIndex: Int) {
        val tracks = _state.value.tracks
        if (fromIndex < 0 || fromIndex >= tracks.size || toIndex < 0 || toIndex >= tracks.size) return
        if (fromIndex == toIndex) return
        applyLocalReorder(fromIndex, toIndex)
        commitTrackOrder()
    }

    /** Batch-remove tracks (one Room write + one `sync_tracks`). */
    fun removeTracks(trackIds: Collection<String>) {
        val playlist = _state.value.playlist ?: return
        val ids = trackIds.filter { it.isNotBlank() }.distinct().toSet()
        if (ids.isEmpty()) return
        orderVersion++
        reorderCommitJob?.cancel()
        viewModelScope.launch {
            reorderMutex.withLock {
                try {
                    val updatedTracks = _state.value.tracks.filter { it.id !in ids }
                    ids.forEach { playlistDao.removeEntry(playlist.id, it) }
                    val updatedMeta = playlist.copy(
                        trackCount = updatedTracks.size,
                        updatedAt = System.currentTimeMillis(),
                    )
                    playlistDao.upsertAll(listOf(updatedMeta))
                    _state.value = _state.value.copy(playlist = updatedMeta, tracks = updatedTracks)
                    pendingChangeDao.insert(
                        PendingPlaylistChangeEntity(
                            playlistId = playlist.id,
                            changeType = "sync_tracks",
                            payload = updatedTracks.joinToString(",") { it.id },
                        ),
                    )
                    syncWorker.flushNow()
                } catch (e: Exception) {
                    android.util.Log.w("ftpmusic-playlist", "removeTracks failed: ${e.message}")
                }
            }
        }
    }

    fun downloadTrack(track: Track) {
        viewModelScope.launch {
            downloadTrackInternal(track)
        }
    }

    private suspend fun downloadTrackInternal(track: Track) {
        try {
            val quality = com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.fromKey(
                storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY),
            )
            val base = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
            val url = auth.buildStreamUrl(base, track.id, username, password, maxBitRate = quality.maxBitRate)
            val result = downloadManager.requestDownload(track.id, url, quality)
            if (result == com.lucasdss.ftpmusic.app.data.cache.DownloadManager.RequestResult.PROMOTED) {
                if (!downloadedTrackIds.contains(track.id)) downloadedTrackIds.add(track.id)
            }
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-playlist", "downloadTrackInternal failed: ${e.message}")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-playlist",
                "downloadTrackInternal failed",
                e,
            )
        }
    }

    fun downloadAll() {
        val tracks = _state.value.tracks
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            tracks.forEach { downloadTrackInternal(it) }
        }
    }

    fun removeLocally() {
        val playlist = _state.value.playlist ?: return
        viewModelScope.launch {
            playlistRepository.onPlaylistDeleted(playlist.id)
            playlistDao.clearEntries(playlist.id)
            playlistDao.delete(playlist.id)
        }
    }

    fun syncToServer() {
        val playlist = _state.value.playlist ?: return
        val tracks = _state.value.tracks
        if (tracks.isEmpty()) {
            _toast.value = "Nothing to sync"
            return
        }
        viewModelScope.launch {
            if (_state.value.isSyncing) return@launch
            _state.value = _state.value.copy(isSyncing = true)
            try {
                // Update local metadata
                val updated = playlist.copy(
                    trackCount = tracks.size,
                    updatedAt = System.currentTimeMillis(),
                )
                playlistDao.upsertAll(listOf(updated))
                // Enqueue background track sync
                val trackIds = tracks.joinToString(",") { it.id }
                pendingChangeDao.insert(
                    PendingPlaylistChangeEntity(
                        playlistId = playlist.id,
                        changeType = "sync_tracks",
                        payload = trackIds,
                    ),
                )
                val flushed = syncWorker.flushNowAndAwait()
                // Clear conflict only after a confirmed empty pending queue.
                _state.value = if (flushed) {
                    _state.value.copy(
                        playlist = updated,
                        isSyncing = false,
                        isConflicted = false,
                        conflictMessage = null,
                    )
                } else {
                    _state.value.copy(
                        playlist = updated,
                        isSyncing = false,
                    )
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(isSyncing = false)
                android.util.Log.w("ftpmusic-playlist", "syncToServer failed: ${e.message}")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-playlist",
                    "syncToServer failed",
                    e,
                )
            }
        }
    }

    fun buildStreamUrl(trackId: String): String {
        val base = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
        return auth.buildStreamUrl(base, trackId, username, password)
    }

    fun renamePlaylist(newName: String) {
        val playlist = _state.value.playlist ?: return
        if (newName.isBlank()) return
        viewModelScope.launch {
            try {
                // Local-first: update DB immediately
                val updated = playlist.copy(name = newName, updatedAt = System.currentTimeMillis())
                playlistDao.upsertAll(listOf(updated))
                _state.value = _state.value.copy(
                    playlist = updated,
                    canEditVisibility = visibilityGate(updated),
                )
                // Enqueue background sync
                pendingChangeDao.insert(
                    PendingPlaylistChangeEntity(
                        playlistId = playlist.id,
                        changeType = "rename",
                        payload = "name=$newName",
                    ),
                )
                syncWorker.flushNow()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-playlist", "renamePlaylist failed: ${e.message}")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-playlist",
                    "renamePlaylist failed",
                    e,
                )
            }
        }
    }

    /** ADR-0175: owner toggle public/private via local-first pending sync. */
    fun setPlaylistVisibility(isPublic: Boolean) {
        val playlist = _state.value.playlist ?: return
        if (!_state.value.canEditVisibility) return
        if (playlist.isPublic == isPublic) return
        viewModelScope.launch {
            try {
                val updated = playlistRepository.setPlaylistVisibility(playlist.id, isPublic)
                    ?: return@launch
                _state.value = _state.value.copy(
                    playlist = updated,
                    canEditVisibility = visibilityGate(updated),
                )
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-playlist", "setPlaylistVisibility failed: ${e.message}")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-playlist",
                    "setPlaylistVisibility failed",
                    e,
                )
                _toast.value = "Could not update visibility"
            }
        }
    }

    fun setFixedCoverFromLibrary(coverArtId: String) {
        val playlist = _state.value.playlist ?: return
        viewModelScope.launch {
            playlistRepository.setFixedCover(
                playlist.id,
                CollectionCoverKind.NAVIDROME,
                coverArtId,
            )
            _state.value = _state.value.copy(
                playlist = playlist.copy(
                    fixedCoverKind = CollectionCoverKind.NAVIDROME,
                    fixedCoverValue = coverArtId,
                ),
            )
        }
    }

    fun setFixedCoverFromDevice(uri: Uri) {
        val playlist = _state.value.playlist ?: return
        viewModelScope.launch {
            val relative = coverStore.importFromUri(
                uri,
                PlaylistRepository.COVER_PREFIX,
                playlist.id,
            ) ?: run {
                _toast.value = "Could not import image"
                return@launch
            }
            playlistRepository.setFixedCover(
                playlist.id,
                CollectionCoverKind.LOCAL,
                relative,
            )
            _state.value = _state.value.copy(
                playlist = playlist.copy(
                    fixedCoverKind = CollectionCoverKind.LOCAL,
                    fixedCoverValue = relative,
                ),
            )
        }
    }

    /** Persist square crop from [CoverCropDialog] into Saved library (ADR 0151). Recycles [bitmap]. */
    fun setFixedCoverFromCroppedBitmap(bitmap: Bitmap) {
        val playlist = _state.value.playlist ?: run {
            bitmap.recycle()
            return
        }
        viewModelScope.launch {
            val relative = playlistRepository.setFixedCoverFromCroppedBitmap(playlist.id, bitmap)
            if (relative == null) {
                _toast.value = "Could not import image"
                return@launch
            }
            val current = _state.value.playlist ?: return@launch
            _state.value = _state.value.copy(
                playlist = current.copy(
                    fixedCoverKind = CollectionCoverKind.LOCAL,
                    fixedCoverValue = relative,
                ),
            )
        }
    }

    fun setFixedCoverFromSaved(relativePath: String) {
        val playlist = _state.value.playlist ?: return
        if (relativePath.isBlank()) return
        viewModelScope.launch {
            playlistRepository.setFixedCover(
                playlist.id,
                CollectionCoverKind.LOCAL,
                relativePath,
            )
            val current = _state.value.playlist ?: return@launch
            _state.value = _state.value.copy(
                playlist = current.copy(
                    fixedCoverKind = CollectionCoverKind.LOCAL,
                    fixedCoverValue = relativePath,
                ),
            )
        }
    }

    fun setFixedCoverFromBundled(assetPath: String) {
        val playlist = _state.value.playlist ?: return
        if (assetPath.isBlank()) return
        viewModelScope.launch {
            playlistRepository.setFixedCover(
                playlist.id,
                CollectionCoverKind.BUNDLED,
                assetPath,
            )
            val current = _state.value.playlist ?: return@launch
            _state.value = _state.value.copy(
                playlist = current.copy(
                    fixedCoverKind = CollectionCoverKind.BUNDLED,
                    fixedCoverValue = assetPath,
                ),
            )
        }
    }

    fun setFixedCoverFromDerived() {
        val playlist = _state.value.playlist ?: return
        viewModelScope.launch {
            playlistRepository.setFixedCover(
                playlist.id,
                CollectionCoverKind.DERIVED,
                "montage",
            )
            val current = _state.value.playlist ?: return@launch
            _state.value = _state.value.copy(
                playlist = current.copy(
                    fixedCoverKind = CollectionCoverKind.DERIVED,
                    fixedCoverValue = "montage",
                ),
            )
        }
    }

    fun notifyCoverCropLoadFailed() {
        _toast.value = "Could not load image for crop"
    }

    fun notifyCoverCropExportFailed() {
        _toast.value = "Could not save cropped cover"
    }

    fun clearFixedCover() {
        val playlist = _state.value.playlist ?: return
        viewModelScope.launch {
            playlistRepository.clearFixedCover(playlist.id)
            _state.value = _state.value.copy(
                playlist = playlist.copy(fixedCoverKind = null, fixedCoverValue = null),
            )
        }
    }

    fun deletePlaylist(onComplete: () -> Unit = {}) {
        val playlist = _state.value.playlist ?: return
        viewModelScope.launch {
            try {
                playlistRepository.onPlaylistDeleted(playlist.id)
                // Local-first: delete from DB immediately
                playlistDao.clearEntries(playlist.id)
                playlistDao.delete(playlist.id)
                // Enqueue background sync
                pendingChangeDao.insert(
                    PendingPlaylistChangeEntity(
                        playlistId = playlist.id,
                        changeType = "delete",
                        payload = "",
                    ),
                )
                syncWorker.flushNow()
                onComplete()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-playlist", "deletePlaylist failed: ${e.message}")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-playlist",
                    "deletePlaylist failed",
                    e,
                )
                onComplete() // navigate back even on error — local delete already happened
            }
        }
    }

    fun copyPlaylist() {
        val tracks = _state.value.tracks
        if (tracks.isEmpty()) {
            _toast.value = "Nothing to copy"
            return
        }
        viewModelScope.launch {
            try {
                val copyName = "${_state.value.playlist?.name ?: "Playlist"} (copy)"
                // Local-first create+add (ADR-0015); server id only when flush remaps.
                val serverId = playlistRepository.createPlaylistWithTracksSynced(
                    copyName,
                    tracks.map { it.id },
                )
                _toast.value = if (serverId != null) {
                    "Copied playlist"
                } else {
                    "Copied locally — will sync when online"
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-playlist", "copyPlaylist failed: ${e.message}")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-playlist",
                    "copyPlaylist failed",
                    e,
                )
                _toast.value = "Copy failed"
            }
        }
    }

    fun buildCoverArtUrl(coverArtId: String): String {
        val base = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
        val authParams = auth.buildAuthParams(username, password)
        val params = authParams.entries.joinToString("&") { "${it.key}=${it.value}" }
        return "$base/rest/getCoverArt?id=$coverArtId&$params&size=400"
    }

    fun isCached(trackId: String): Boolean = cachedTrackIds.contains(trackId)
    fun isDownloaded(trackId: String): Boolean = downloadedTrackIds.contains(trackId)
    fun isQueued(trackId: String): Boolean = queuedTrackIds.contains(trackId)

    fun loadAvailablePlaylists() {
        val currentId = _state.value.playlist?.id ?: return
        viewModelScope.launch {
            try {
                val all = playlistDao.getAll()
                _availablePlaylists.value = all.filter { it.id != currentId }
            } catch (_: Exception) {}
        }
    }

    private val cachedTrackIds = mutableStateListOf<String>()
    private val downloadedTrackIds = mutableStateListOf<String>()
    private val queuedTrackIds = mutableStateListOf<String>()
    private var watcherJobs = mutableListOf<kotlinx.coroutines.Job>()

    /** Available playlists for "Add to Playlist" picker (excludes current playlist). */
    private val _availablePlaylists = MutableStateFlow<List<PlaylistEntity>>(emptyList())
    val availablePlaylists: StateFlow<List<PlaylistEntity>> = _availablePlaylists.asStateFlow()

    companion object {
        /** Maximum per-track Flow watchers to prevent trigger storms on large playlists.
         *  Each track gets 2 watchers (cache + queue), so cap is 400 total collectors. */
        private const val MAX_WATCHER_TRACKS = 200
    }

    private fun refreshCacheStatus(trackIds: List<String>) {
        // Cancel all previous watchers to prevent accumulation
        watcherJobs.forEach { it.cancel() }
        watcherJobs.clear()
        // Initial load: check cache status for all tracks
        viewModelScope.launch {
            try {
                cachedTrackIds.clear()
                downloadedTrackIds.clear()
                trackIds.forEach { id ->
                    val entity = cacheService.getTrackEntity(id)
                    if (entity?.cachedFilePath != null) {
                        cachedTrackIds.add(id)
                        if (entity.isDownloaded) downloadedTrackIds.add(id)
                    }
                }
            } catch (_: Exception) {}
        }.also { watcherJobs.add(it) }
        // Reactive: watch cache status for up to MAX_WATCHER_TRACKS to avoid trigger storms
        val watchIds = trackIds.take(MAX_WATCHER_TRACKS)
        watchIds.forEach { trackId ->
            val job = viewModelScope.launch {
                try {
                    cacheService.watchCacheStatus(trackId).collect { row ->
                        if (row.cached_file_path != null) {
                            if (!cachedTrackIds.contains(trackId)) cachedTrackIds.add(trackId)
                            if (row.is_downloaded &&
                                !downloadedTrackIds.contains(trackId)
                            ) {
                                downloadedTrackIds.add(trackId)
                            }
                            if (!row.is_downloaded) downloadedTrackIds.remove(trackId)
                            queuedTrackIds.remove(trackId)
                        } else {
                            cachedTrackIds.remove(trackId)
                            downloadedTrackIds.remove(trackId)
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("ftpmusic-playlist", "watchCacheStatus($trackId) failed: ${e.message}")
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                        "ftpmusic-playlist",
                        "watchCacheStatus($trackId) failed",
                        e,
                    )
                }
            }
            watcherJobs.add(job)
        }
        // Reactive: watch download queue status for up to MAX_WATCHER_TRACKS
        watchIds.forEach { trackId ->
            val job = viewModelScope.launch {
                try {
                    cacheQueueDao.watchByTrackId(trackId).collect { items ->
                        val item = items.firstOrNull()
                        if (item != null && item.status in listOf("pending", "processing")) {
                            if (!queuedTrackIds.contains(trackId)) queuedTrackIds.add(trackId)
                        } else {
                            queuedTrackIds.remove(trackId)
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("ftpmusic-playlist", "watchByTrackId($trackId) failed: ${e.message}")
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                        "ftpmusic-playlist",
                        "watchByTrackId($trackId) failed",
                        e,
                    )
                }
            }
            watcherJobs.add(job)
        }
    }

    /** ADR-0171: drop an unresolved external-import row. */
    fun removePendingEntry(pendingId: String) {
        if (pendingId.isBlank()) return
        viewModelScope.launch {
            try {
                playlistRepository.removePendingEntry(pendingId)
                _state.value = _state.value.copy(
                    pendingEntries = _state.value.pendingEntries.filterNot { it.id == pendingId },
                )
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-playlist", "removePendingEntry failed: ${e.message}")
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        watcherJobs.forEach { it.cancel() }
        watcherJobs.clear()
    }
}
