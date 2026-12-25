package com.lucasdss.ftpmusic.app.ui.album

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lucasdss.ftpmusic.app.data.cache.CacheService
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.CacheQueueDao
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeDao
import com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistDao
import com.lucasdss.ftpmusic.app.data.db.PlaylistEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistEntryEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistSyncWorker
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.favorites.FavoritePendingKind
import com.lucasdss.ftpmusic.app.data.favorites.FavoritePendingStore
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.network.MusicBrainzService
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.repository.AlbumRepository
import com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository
import com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSort
import com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSorter
import com.lucasdss.ftpmusic.app.playback.LoudnessTrackEnricher
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.ui.library.PlaylistView
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class AlbumDetailState(
    val album: com.lucasdss.ftpmusic.app.data.model.Album? = null,
    val tracks: List<Track> = emptyList(),
    val isLoading: Boolean = false,
    val error: String? = null,
    val likedTrackIds: Set<String> = emptySet(),
    val dislikedTrackIds: Set<String> = emptySet(),
    val likedAlbumIds: Set<String> = emptySet(),
    val dislikedAlbumIds: Set<String> = emptySet(),
    val albumRating: Int = 0,
    val trackRatings: Map<String, Int> = emptyMap(),
    val publicRating: Double? = null,
    val publicRatingVotes: Int? = null,
    val showAddDesired: Boolean = false,
    val isDesired: Boolean = false,
)

@HiltViewModel
class AlbumDetailViewModel @Inject constructor(
    private val repository: AlbumRepository,
    private val storage: SecureStorage,
    private val playbackManager: PlaybackManager,
    private val cacheService: CacheService,
    private val downloadManager: com.lucasdss.ftpmusic.app.data.cache.DownloadManager,
    private val cacheQueueDao: CacheQueueDao,
    private val playlistDao: PlaylistDao,
    private val pendingChangeDao: PendingPlaylistChangeDao,
    private val syncWorker: PlaylistSyncWorker,
    private val playlistRepo: PlaylistRepository,
    private val metadataDao: CachedMetadataDao,
    private val favoriteRepository: FavoriteRepository,
    private val api: SubsonicApi,
    private val authBuilder: SubsonicAuthHelper = SubsonicAuthHelper(),
    private val musicBrainzService: MusicBrainzService,
    private val offlineModeManager: OfflineModeManager,
    private val trackDao: TrackDao,
    private val desiredRepository: com.lucasdss.ftpmusic.app.data.repository.DesiredRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(AlbumDetailState())
    val state: StateFlow<AlbumDetailState> = _state.asStateFlow()

    private val albumPending = FavoritePendingStore()
    private val trackPending = FavoritePendingStore()
    private val trackToggleMutexes = ConcurrentHashMap<String, Mutex>()

    private fun trackMutex(trackId: String): Mutex = trackToggleMutexes.getOrPut(trackId) { Mutex() }

    private val _showOverwriteModal = MutableStateFlow(false)
    val showOverwriteModal: StateFlow<Boolean> = _showOverwriteModal.asStateFlow()

    private val auth = SubsonicAuthHelper()
    private var username: String = ""
    private var password: String = ""

    private companion object {
        /** Stays under the SQLite host-parameter budget. */
        const val PLAY_COUNT_ID_CHUNK = 500
    }

    init {
        viewModelScope.launch {
            try {
                kotlinx.coroutines.flow.combine(
                    metadataDao.getStarredAlbumIdsFlow(),
                    metadataDao.getDislikedAlbumIdsFlow(),
                ) { liked, disliked -> liked.toSet() to disliked.toSet() }
                    .collect { (liked, disliked) ->
                        albumPending.reconcile(liked, disliked)
                        _state.value = _state.value.copy(
                            likedAlbumIds = albumPending.mergeLiked(liked),
                            dislikedAlbumIds = albumPending.mergeDisliked(disliked),
                        )
                    }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    fun playTrack(index: Int) {
        val tracks = _state.value.tracks
        if (index < 0 || index >= tracks.size) return
        val urls = tracks.map { buildStreamUrl(it.id) }
        val album = _state.value.album
        // Journal-only source: keep Priority intact on a track tap (CP-1/CP-12).
        playbackManager.playAlbum(
            tracks,
            urls,
            startIndex = index,
            journalSource = album?.let {
                PlaybackManager.JournalSource(type = "album", id = it.id, name = it.name)
            },
        )
    }

    fun playAll() {
        val tracks = _state.value.tracks
        if (tracks.isEmpty()) return
        val urls = tracks.map { buildStreamUrl(it.id) }
        val album = _state.value.album
        val started = playbackManager.tryStartContext(
            tracks,
            urls,
            sourceType = album?.let { "album" },
            sourceId = album?.id,
            sourceName = album?.name ?: "this album",
        )
        if (!started) _showOverwriteModal.value = true
    }

    fun resolveOverwrite(clearAndPlay: Boolean) {
        _showOverwriteModal.value = false
        playbackManager.resolveOverwrite(clearAndPlay)
    }

    fun shuffle() {
        val tracks = _state.value.tracks
        if (tracks.isEmpty()) return
        val urls = tracks.map { buildStreamUrl(it.id) }
        val album = _state.value.album
        val started = playbackManager.tryShuffleContext(
            tracks,
            urls,
            sourceType = album?.let { "album" },
            sourceId = album?.id,
            sourceName = album?.name ?: "this album",
        )
        if (!started) _showOverwriteModal.value = true
    }

    fun addToQueue() {
        val tracks = _state.value.tracks
        if (tracks.isEmpty()) return
        val urls = tracks.map { buildStreamUrl(it.id) }
        tracks.zip(urls).forEach { (track, url) ->
            playbackManager.addToQueue(track, url)
        }
    }

    fun playNextAll() {
        val tracks = _state.value.tracks
        if (tracks.isEmpty()) return
        // Add in reverse order so first track ends up playing next
        tracks.zip(tracks.map { buildStreamUrl(it.id) }).reversed().forEach { (track, url) ->
            playbackManager.playNext(track, url)
        }
    }

    fun addToQueueTrack(track: Track, url: String) {
        playbackManager.addToQueue(track, url)
    }

    fun playNextTrack(track: Track, url: String) {
        playbackManager.playNext(track, url)
    }

    fun playNext(index: Int) {
        val tracks = _state.value.tracks
        if (index < 0 || index >= tracks.size) return
        val track = tracks[index]
        val url = buildStreamUrl(track.id)
        playbackManager.playNext(track, url)
    }

    fun loadAlbum(albumId: String) {
        username = storage.get(SecureStorage.KEY_USERNAME) ?: ""
        password = storage.get(SecureStorage.KEY_PASSWORD) ?: ""
        loadAlbum(albumId, username, password)
    }

    fun loadAlbum(albumId: String, username: String, password: String) {
        this.username = username
        this.password = password
        val trackSort = AlbumTrackSort.fromKey(storage.get(SecureStorage.KEY_ALBUM_TRACK_SORT))
        viewModelScope.launch {
            _state.value = _state.value.copy(isLoading = true)
            try {
                // Load cached metadata + tracks first for instant display
                val cachedTracks = metadataDao.getAlbumTracks(albumId)
                if (cachedTracks.isNotEmpty()) {
                    val mapped = cachedTracks.map { t ->
                        Track(
                            id = t.id, title = t.title, artist = t.artist, albumId = t.albumId,
                            artistId = t.artistId, duration = t.duration,
                            trackNumber = t.trackNumber, discNumber = t.discNumber,
                            coverArt = t.coverArt,
                            suffix = t.suffix, contentType = t.contentType,
                        )
                    }
                    _state.value = _state.value.copy(
                        tracks = prepareAlbumTracks(
                            LoudnessTrackEnricher.enrich(trackDao, mapped),
                            trackSort,
                        ),
                        isLoading = false,
                    )
                }
                // Offline: show cached data only, no API call
                if (offlineModeManager.isOffline.value) {
                    val offlineAlbum = _state.value.album
                    val desiredMeta = resolveDesiredFlag(albumId, offlineAlbum)
                    _state.value = _state.value.copy(
                        isLoading = false,
                        showAddDesired = cachedTracks.isEmpty(),
                        isDesired = desiredMeta,
                        error = if (cachedTracks.isEmpty()) "Album not cached offline" else null,
                    )
                    return@launch
                }
                // Fetch from API for fresh data
                val result = repository.getAlbum(albumId, username, password)
                val apiTracks = result?.tracks ?: emptyList()
                val tracks = prepareAlbumTracks(
                    LoudnessTrackEnricher.enrich(trackDao, apiTracks),
                    trackSort,
                )
                val album = result?.album
                val desiredMeta = resolveDesiredFlag(albumId, album)
                _state.value = _state.value.copy(
                    album = album,
                    tracks = tracks,
                    isLoading = false,
                    error = null,
                    showAddDesired = tracks.isEmpty(),
                    isDesired = desiredMeta,
                )
                // Lazy: load cached public rating, then fetch from MusicBrainz if missing
                loadPublicRating(albumId, result?.album)
                // Cache tracks for next visit — atomic replace prevents partial data
                // if the process dies mid-write (clear + insert in one transaction).
                if (tracks.isNotEmpty()) {
                    metadataDao.replaceAlbumTracks(
                        albumId,
                        tracks.map { t ->
                            com.lucasdss.ftpmusic.app.data.db.CachedAlbumTrackEntity(
                                id = t.id,
                                albumId = albumId,
                                title = t.title,
                                artist = t.artist,
                                duration = t.duration,
                                trackNumber = t.trackNumber,
                                discNumber = t.discNumber,
                                coverArt = t.coverArt,
                                suffix = t.suffix,
                                contentType = t.contentType,
                            )
                        },
                    )
                    // Persist OpenSubsonic replayGain into tracks (album cache has no rg_*).
                    persistLoudnessRows(apiTracks)
                }
                refreshCacheStatus(tracks.map { it.id })
                startCacheWarming(tracks)
            } catch (e: Exception) {
                // Soft fail: keep cached album/tracks; only set error for banner / empty UI.
                _state.value = _state.value.copy(
                    error = e.message,
                    isLoading = false,
                    showAddDesired = _state.value.tracks.isEmpty(),
                )
            }
        }
    }

    /**
     * Album list order: preference-driven (ADR-0152). Default is disc → track
     * ascending; play-count modes apply local counts and fall through to the same
     * disc/track/title/id tie-breakers.
     *
     * The play-count lookup is isolated so a failure degrades to normal order
     * instead of aborting the album load (N2).
     */
    private suspend fun prepareAlbumTracks(tracks: List<Track>, sort: AlbumTrackSort): List<Track> {
        val withCounts = if (sort.usesPlayCount) applyPlayCounts(tracks) else tracks
        return AlbumTrackSorter.sort(withCounts, sort)
    }

    private suspend fun applyPlayCounts(tracks: List<Track>): List<Track> {
        if (tracks.isEmpty()) return tracks
        return try {
            val counts = HashMap<String, Int>(tracks.size)
            for (chunk in tracks.map { it.id }.chunked(PLAY_COUNT_ID_CHUNK)) {
                trackDao.getTrackPlayCounts(chunk).forEach { counts[it.id] = it.playCount }
            }
            // Missing rows (play_count = 0 filtered out by the DAO) map to zero.
            tracks.map { track ->
                val count = counts[track.id] ?: 0
                if (count == track.playCount) track else track.copy(playCount = count)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            tracks
        }
    }

    private suspend fun resolveDesiredFlag(
        albumId: String,
        album: com.lucasdss.ftpmusic.app.data.model.Album?,
    ): Boolean {
        val title = album?.name ?: return false
        val cached = try {
            metadataDao.getAlbumById(albumId)
        } catch (_: Exception) {
            null
        }
        return try {
            desiredRepository.findMatchingDesired(
                entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ALBUM,
                title = title,
                artistName = album.artist,
                musicbrainzId = cached?.musicbrainzId,
            ) != null
        } catch (_: Exception) {
            false
        }
    }

    fun toggleDesired() {
        val s = _state.value
        val album = s.album ?: return
        if (!s.showAddDesired) return
        viewModelScope.launch {
            try {
                val cached = metadataDao.getAlbumById(album.id)
                val mbid = cached?.musicbrainzId
                if (s.isDesired) {
                    desiredRepository.removeMatching(
                        entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ALBUM,
                        title = album.name,
                        artistName = album.artist,
                        musicbrainzId = mbid,
                    )
                    _state.value = _state.value.copy(isDesired = false)
                } else {
                    desiredRepository.addDesired(
                        entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ALBUM,
                        title = album.name,
                        artistName = album.artist,
                        musicbrainzId = mbid,
                        source = "manual",
                    )
                    _state.value = _state.value.copy(isDesired = true)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("ftpmusic-album", "toggleDesired failed", e)
            }
        }
    }

    private fun loadPublicRating(albumId: String, album: com.lucasdss.ftpmusic.app.data.model.Album?) {
        viewModelScope.launch {
            try {
                // Check cached rating first
                val cachedRating = metadataDao.getAlbumById(albumId)?.publicRating
                if (cachedRating != null) {
                    _state.value = _state.value.copy(publicRating = cachedRating)
                    return@launch
                }
                // Fetch from MusicBrainz if we have artist + album names
                val artistName = album?.artist ?: return@launch
                val albumName = album?.name ?: return@launch
                val (rating, mbid) = musicBrainzService.fetchAlbumRating(artistName, albumName)
                if (rating.value != null) {
                    metadataDao.setAlbumPublicRating(albumId, rating.value, rating.votes, mbid)
                    _state.value = _state.value.copy(publicRating = rating.value, publicRatingVotes = rating.votes)
                }
            } catch (_: Exception) {
                // Network/parse failure — retry next open
            }
        }
    }

    /** Cache warming: enqueue album tracks for background download. */
    private fun startCacheWarming(tracks: List<Track>) {
        viewModelScope.launch {
            val toDownload = tracks.filter { !isCached(it.id) }
            toDownload.forEach { track ->
                try {
                    val streamUrl = buildStreamUrl(track.id)
                    downloadManager.enqueue(track.id, streamUrl, priority = 2)
                    android.util.Log.d("ftpmusic-warm", "[WARM] enqueued: ${track.id} — ${track.title}")
                } catch (e: Exception) {
                    android.util.Log.w("ftpmusic-album", "cacheWarming enqueue failed: ${e.message}")
                }
            }
        }
    }

    fun buildStreamUrl(trackId: String): String {
        val base = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
        return auth.buildStreamUrl(base, trackId, username, password)
    }

    fun buildCoverArtUrl(coverArtId: String): String {
        val base = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
        val authParams = auth.buildAuthParams(username, password)
        val params = authParams.entries.joinToString("&") { "${it.key}=${it.value}" }
        return "$base/rest/getCoverArt?id=$coverArtId&$params&size=400"
    }

    fun buildSmallCoverArtUrl(coverArtId: String): String {
        val base = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
        val authParams = auth.buildAuthParams(username, password)
        val params = authParams.entries.joinToString("&") { "${it.key}=${it.value}" }
        return "$base/rest/getCoverArt?id=$coverArtId&$params&size=100"
    }

    fun isCached(trackId: String): Boolean = cachedTrackIds.contains(trackId)

    fun isDownloaded(trackId: String): Boolean = downloadedTrackIds.contains(trackId)

    /** Download a single track (priority=1 → permanent, never evicted).
     * Expects to be called within an existing coroutine context. */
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
            val url = buildDownloadUrl(track.id, quality)
            val result = downloadManager.requestDownload(track.id, url, quality)
            if (result == com.lucasdss.ftpmusic.app.data.cache.DownloadManager.RequestResult.PROMOTED) {
                if (!downloadedTrackIds.contains(track.id)) downloadedTrackIds.add(track.id)
            }
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-album", "downloadTrack enqueue failed: ${e.message}")
        }
    }

    /** Download URL at the current global ceiling (ADR-0197); stream URLs stay at 320. */
    private fun buildDownloadUrl(trackId: String, quality: com.lucasdss.ftpmusic.app.data.cache.DownloadQuality): String {
        val base = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
        return auth.buildStreamUrl(base, trackId, username, password, maxBitRate = quality.maxBitRate)
    }

    /** Download all album tracks (skip already downloaded). */
    fun downloadAlbum() {
        val tracks = _state.value.tracks
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            tracks.forEach { downloadTrackInternal(it) }
        }
    }

    fun loadPlaylists() {
        viewModelScope.launch {
            try {
                val local = playlistDao.getAll()
                _playlists.value = local.map {
                    PlaylistView(id = it.id, name = it.name, trackCount = it.trackCount, coverArt = it.coverArt)
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-album", "loadPlaylists failed: ${e.message}")
            }
        }
    }

    fun addToPlaylist(playlistId: String, trackIds: List<String>) {
        viewModelScope.launch {
            try {
                playlistRepo.addToPlaylist(playlistId, trackIds)
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-album", "addToPlaylist failed: ${e.message}")
            }
        }
    }

    fun createPlaylist(name: String, onCreated: (String?) -> Unit = {}) {
        viewModelScope.launch {
            try {
                val tempId = playlistRepo.createPlaylist(name)
                loadPlaylists()
                onCreated(tempId)
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-album", "createPlaylist failed: ${e.message}")
                onCreated(null)
            }
        }
    }

    fun importPlaylist(playlistId: String) {
        viewModelScope.launch {
            try {
                playlistRepo.importPlaylist(playlistId)
                loadPlaylists()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-album", "importPlaylist failed: ${e.message}")
            }
        }
    }

    private val _serverPlaylistPickerState =
        MutableStateFlow<com.lucasdss.ftpmusic.app.ui.library.ServerPlaylistPickerState>(
            com.lucasdss.ftpmusic.app.ui.library.ServerPlaylistPickerState.Idle,
        )
    val serverPlaylistPickerState: StateFlow<com.lucasdss.ftpmusic.app.ui.library.ServerPlaylistPickerState> =
        _serverPlaylistPickerState.asStateFlow()
    private var serverPlaylistLoadJob: Job? = null

    fun loadServerPlaylists() {
        serverPlaylistLoadJob?.cancel()
        serverPlaylistLoadJob = viewModelScope.launch {
            _serverPlaylistPickerState.value =
                com.lucasdss.ftpmusic.app.ui.library.ServerPlaylistPickerState.Loading
            try {
                val list = playlistRepo.loadServerPlaylists()
                _serverPlaylistPickerState.value =
                    com.lucasdss.ftpmusic.app.ui.library.ServerPlaylistPickerState.Ready(list)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-album", "loadServerPlaylists failed: ${e.message}")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-playlist",
                    "loadServerPlaylists failed",
                    e,
                )
                _serverPlaylistPickerState.value =
                    com.lucasdss.ftpmusic.app.ui.library.ServerPlaylistPickerState.Failed(
                        "Couldn't load playlists from server",
                    )
            }
        }
    }

    private val cachedTrackIds = mutableStateListOf<String>()
    private val downloadedTrackIds = mutableStateListOf<String>()
    private val queuedTrackIds = mutableStateListOf<String>()
    private var watcherParentJob: kotlinx.coroutines.Job? = null
    private val _playlists = MutableStateFlow<List<PlaylistView>>(emptyList())
    val playlists: StateFlow<List<PlaylistView>> = _playlists.asStateFlow()

    init {
        // Reactively update UI when a track is cached or downloaded
        viewModelScope.launch {
            cacheService.cacheEventFlow.collect { (trackId, isDownload) ->
                if (!cachedTrackIds.contains(trackId)) {
                    cachedTrackIds.add(trackId)
                }
                if (isDownload && !downloadedTrackIds.contains(trackId)) {
                    downloadedTrackIds.add(trackId)
                }
            }
        }
    }

    private fun refreshCacheStatus(trackIds: List<String>) {
        // Cancel all previous watchers atomically via parent Job — prevents
        // race between old flow cancellation and new flow registration
        watcherParentJob?.cancel()
        watcherParentJob = kotlinx.coroutines.Job(viewModelScope.coroutineContext[Job])
        val parent = watcherParentJob!!
        // Initial load: batch query cache status for all tracks (avoid N+1)
        viewModelScope.launch(parent) {
            try {
                applyTrackStatus(cacheService.getTracksByIds(trackIds))
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-album", "refreshCacheStatus batch: ${e.message}")
            }
        }
        // Reactive: ONE flow over all tracks (Room re-runs a single SELECT on
        // invalidation — previously one flow per track re-ran ~2×N queries on
        // every cache progress write).
        viewModelScope.launch(parent) {
            try {
                trackDao.watchTracksByIds(trackIds).collect { entities ->
                    applyTrackStatus(entities)
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-album", "watchTracksByIds: ${e.message}")
            }
        }
        // Reactive: ONE flow over the download queue for all tracks
        viewModelScope.launch(parent) {
            try {
                cacheQueueDao.watchByTrackIds(trackIds).collect { items ->
                    val queued = items.filter { it.status in listOf("pending", "processing") }
                        .map { it.trackId }.toSet()
                    Snapshot.withMutableSnapshot {
                        queuedTrackIds.clear()
                        queuedTrackIds.addAll(queued)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-album", "watchByTrackIds: ${e.message}")
            }
        }
    }

    /** Apply a batch of track entities to the cache/like/dislike snapshots
     *  atomically — merges pending overlays so watcher cannot clobber optimistic UI. */
    private fun applyTrackStatus(entities: List<com.lucasdss.ftpmusic.app.data.db.TrackEntity>) {
        val newCached = mutableListOf<String>()
        val newDownloaded = mutableListOf<String>()
        val roomLiked = mutableSetOf<String>()
        val roomDisliked = mutableSetOf<String>()
        for (entity in entities) {
            if (entity.cachedFilePath != null) {
                newCached.add(entity.id)
                if (entity.isDownloaded) newDownloaded.add(entity.id)
            }
            if (entity.starredAt != null) roomLiked.add(entity.id)
            if (entity.isDisliked) roomDisliked.add(entity.id)
        }
        trackPending.reconcile(roomLiked, roomDisliked)
        Snapshot.withMutableSnapshot {
            cachedTrackIds.clear()
            cachedTrackIds.addAll(newCached)
            downloadedTrackIds.clear()
            downloadedTrackIds.addAll(newDownloaded)
            _state.value = _state.value.copy(
                likedTrackIds = trackPending.mergeLiked(roomLiked),
                dislikedTrackIds = trackPending.mergeDisliked(roomDisliked),
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        watcherParentJob?.cancel()
    }

    fun isQueued(trackId: String): Boolean = queuedTrackIds.contains(trackId)

    fun isTrackLiked(trackId: String): Boolean = _state.value.likedTrackIds.contains(trackId)

    fun isTrackDisliked(trackId: String): Boolean = _state.value.dislikedTrackIds.contains(trackId)

    fun getTrackRating(trackId: String): Int = _state.value.trackRatings[trackId] ?: 0

    /** Computes overall album download status for the hero badge. */
    fun getAlbumDownloadStatus(): String {
        val tracks = _state.value.tracks
        if (tracks.isEmpty()) return "none"
        val allDownloaded = tracks.all { isDownloaded(it.id) }
        val anyCached = tracks.any { isCached(it.id) }
        return when {
            allDownloaded -> "downloaded"
            anyCached -> "cached"
            else -> "none"
        }
    }

    /** Rates the album itself — Room first, then best-effort setRating. */
    fun rateAlbum(albumId: String, rating: Int) {
        viewModelScope.launch {
            try {
                favoriteRepository.rateAlbum(albumId, rating)
                val clamped = rating.coerceIn(0, 5)
                _state.value = _state.value.copy(
                    album = _state.value.album?.copy(rating = clamped.takeIf { it > 0 }),
                    albumRating = clamped,
                )
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-album", "rateAlbum failed: ${e.message}")
            }
        }
    }

    fun toggleTrackLike(trackId: String) {
        val current = _state.value.likedTrackIds
        val disliked = _state.value.dislikedTrackIds
        if (trackId in current) {
            trackPending.set(trackId, FavoritePendingKind.Neutral)
            _state.value = _state.value.copy(likedTrackIds = current - trackId)
            viewModelScope.launch {
                trackMutex(trackId).withLock {
                    try {
                        favoriteRepository.unlikeTrack(trackId)
                    } catch (_: Exception) {
                        trackPending.clear(trackId)
                        _state.value = _state.value.copy(likedTrackIds = _state.value.likedTrackIds + trackId)
                    }
                }
            }
        } else {
            trackPending.set(trackId, FavoritePendingKind.Liked)
            _state.value = _state.value.copy(likedTrackIds = current + trackId, dislikedTrackIds = disliked - trackId)
            viewModelScope.launch {
                trackMutex(trackId).withLock {
                    try {
                        favoriteRepository.likeTrack(trackId)
                    } catch (_: Exception) {
                        trackPending.clear(trackId)
                        _state.value = _state.value.copy(
                            likedTrackIds = _state.value.likedTrackIds - trackId,
                            dislikedTrackIds = if (trackId in disliked) {
                                _state.value.dislikedTrackIds + trackId
                            } else {
                                _state.value.dislikedTrackIds
                            },
                        )
                    }
                }
            }
        }
    }

    /** Toggle thumbs-down (local dislike). Mutual exclusion: disliking clears like (star). */
    fun toggleTrackDislike(trackId: String) {
        val current = _state.value.dislikedTrackIds
        val liked = _state.value.likedTrackIds
        if (trackId in current) {
            trackPending.set(trackId, FavoritePendingKind.Neutral)
            _state.value = _state.value.copy(dislikedTrackIds = current - trackId)
            viewModelScope.launch {
                trackMutex(trackId).withLock {
                    try {
                        favoriteRepository.clearDislikeTrack(trackId)
                    } catch (_: Exception) {
                        trackPending.clear(trackId)
                        _state.value = _state.value.copy(dislikedTrackIds = _state.value.dislikedTrackIds + trackId)
                    }
                }
            }
        } else {
            trackPending.set(trackId, FavoritePendingKind.Disliked)
            _state.value = _state.value.copy(dislikedTrackIds = current + trackId, likedTrackIds = liked - trackId)
            viewModelScope.launch {
                trackMutex(trackId).withLock {
                    try {
                        favoriteRepository.dislikeTrack(trackId)
                    } catch (_: Exception) {
                        trackPending.clear(trackId)
                        _state.value = _state.value.copy(
                            dislikedTrackIds = _state.value.dislikedTrackIds - trackId,
                            likedTrackIds = if (trackId in liked) {
                                _state.value.likedTrackIds + trackId
                            } else {
                                _state.value.likedTrackIds
                            },
                        )
                    }
                }
            }
        }
    }

    fun rateTrack(trackId: String, rating: Int) {
        val clamped = rating.coerceIn(0, 5)
        val current = _state.value.trackRatings
        _state.value = _state.value.copy(trackRatings = current + (trackId to clamped))
        viewModelScope.launch {
            try {
                favoriteRepository.rateTrack(trackId, clamped)
            } catch (_: Exception) {
                _state.value = _state.value.copy(trackRatings = current)
            }
        }
    }

    fun toggleAlbumLike(albumId: String) {
        val liked = _state.value.likedAlbumIds.contains(albumId)
        val wasDisliked = _state.value.dislikedAlbumIds.contains(albumId)
        albumPending.set(albumId, if (liked) FavoritePendingKind.Neutral else FavoritePendingKind.Liked)
        _state.value = _state.value.copy(
            likedAlbumIds = if (liked) _state.value.likedAlbumIds - albumId else _state.value.likedAlbumIds + albumId,
            dislikedAlbumIds = _state.value.dislikedAlbumIds - albumId,
        )
        viewModelScope.launch {
            try {
                if (liked) favoriteRepository.unlikeAlbum(albumId) else favoriteRepository.likeAlbum(albumId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-album", "toggleAlbumLike failed — rolled back", e)
                albumPending.clear(albumId)
                _state.value = _state.value.copy(
                    likedAlbumIds = if (liked) {
                        _state.value.likedAlbumIds + albumId
                    } else {
                        _state.value.likedAlbumIds - albumId
                    },
                    dislikedAlbumIds = if (wasDisliked) {
                        _state.value.dislikedAlbumIds + albumId
                    } else {
                        _state.value.dislikedAlbumIds
                    },
                )
            }
        }
    }

    fun toggleAlbumDislike(albumId: String) {
        val disliked = _state.value.dislikedAlbumIds.contains(albumId)
        val wasLiked = _state.value.likedAlbumIds.contains(albumId)
        albumPending.set(albumId, if (disliked) FavoritePendingKind.Neutral else FavoritePendingKind.Disliked)
        _state.value = _state.value.copy(
            dislikedAlbumIds = if (disliked) {
                _state.value.dislikedAlbumIds - albumId
            } else {
                _state.value.dislikedAlbumIds + albumId
            },
            likedAlbumIds = _state.value.likedAlbumIds - albumId,
        )
        viewModelScope.launch {
            try {
                if (disliked) {
                    favoriteRepository.clearDislikeAlbum(albumId)
                } else {
                    favoriteRepository.dislikeAlbum(albumId)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-album", "toggleAlbumDislike failed — rolled back", e)
                albumPending.clear(albumId)
                _state.value = _state.value.copy(
                    dislikedAlbumIds = if (disliked) {
                        _state.value.dislikedAlbumIds + albumId
                    } else {
                        _state.value.dislikedAlbumIds - albumId
                    },
                    likedAlbumIds = if (wasLiked) {
                        _state.value.likedAlbumIds + albumId
                    } else {
                        _state.value.likedAlbumIds
                    },
                )
            }
        }
    }

    private suspend fun persistLoudnessRows(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        try {
            val rows = tracks.map { t ->
                TrackEntity(
                    id = t.id,
                    title = t.title,
                    artist = t.artist,
                    album = t.album,
                    albumId = t.albumId,
                    artistId = t.artistId,
                    durationSeconds = t.duration,
                    trackNumber = t.trackNumber,
                    discNumber = t.discNumber,
                    coverArtUrl = t.coverArt,
                    suffix = t.suffix,
                    contentType = t.contentType,
                    bitrate = t.bitrate,
                    path = t.path,
                    rgTrackGain = t.rgTrackGain,
                    rgAlbumGain = t.rgAlbumGain,
                    rgTrackPeak = t.rgTrackPeak,
                    rgAlbumPeak = t.rgAlbumPeak,
                )
            }
            trackDao.upsertTracksPreserveCache(rows)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-album", "persistLoudnessRows: ${e.message}")
        }
    }
}
