package com.lucasdss.ftpmusic.app.ui.artist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.ArtistViewMembership
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.favorites.FavoritePendingKind
import com.lucasdss.ftpmusic.app.data.favorites.FavoritePendingStore
import com.lucasdss.ftpmusic.app.data.model.Album
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.network.LastFmService
import com.lucasdss.ftpmusic.app.data.network.MusicBrainzService
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.search.SearchQueryNormalizer
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.data.sort.ArtistSongsCursor
import com.lucasdss.ftpmusic.app.data.sort.ArtistSongsMode
import com.lucasdss.ftpmusic.app.data.sort.ArtistSongsSort
import com.lucasdss.ftpmusic.app.data.sort.ArtistSongsSorter
import com.lucasdss.ftpmusic.app.playback.ArtistPlayOrder
import com.lucasdss.ftpmusic.app.playback.ArtistPlayOrderer
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.playback.toPlaybackTrack
import com.lucasdss.ftpmusic.app.ui.library.PlaylistView
import com.lucasdss.ftpmusic.app.util.TextHtml
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class ArtistDetailState(
    val artistId: String = "",
    val name: String = "",
    val albums: List<Album> = emptyList(),
    val tracks: List<Track> = emptyList(),
    val likedTrackIds: Set<String> = emptySet(),
    val dislikedTrackIds: Set<String> = emptySet(),
    val likedAlbumIds: Set<String> = emptySet(),
    val dislikedAlbumIds: Set<String> = emptySet(),
    val likedArtistIds: Set<String> = emptySet(),
    val dislikedArtistIds: Set<String> = emptySet(),
    val isLoading: Boolean = false,
    val isLoadingMoreTracks: Boolean = false,
    val hasMoreTracks: Boolean = true,
    /** ADR-0152: global Songs browse sort (independent from Play All). */
    val songsSort: ArtistSongsSort = ArtistSongsSort.DEFAULT,
    /** True while the first Songs page for a newly selected sort loads. */
    val isLoadingSongs: Boolean = false,
    val publicRating: Double? = null,
    val publicRatingVotes: Int? = null,
    val similarArtists: List<com.lucasdss.ftpmusic.app.data.network.LastFmService.SimilarArtist> = emptyList(),
    /** Navidrome/Last.fm biography for readable detail (Desired/Discover). */
    val biography: String? = null,
    val error: String? = null,
    /** Stub / empty catalog — show Add Desired (ADR-0129). */
    val showAddDesired: Boolean = false,
    val isDesired: Boolean = false,
    /** True while Play All / queue-all loads full catalog (ADR-0141). */
    val isPreparingPlay: Boolean = false,
    /** Full Room catalog size for this artist (not the paginated Songs tab). */
    val catalogTrackCount: Int = 0,
)

@HiltViewModel
class ArtistDetailViewModel @Inject constructor(
    private val api: SubsonicApi,
    private val storage: SecureStorage,
    private val playbackManager: PlaybackManager,
    private val metadataDao: CachedMetadataDao,
    private val trackDao: TrackDao,
    private val offlineModeManager: OfflineModeManager,
    private val musicBrainzService: MusicBrainzService,
    private val lastFmService: LastFmService,
    private val cacheService: com.lucasdss.ftpmusic.app.data.cache.CacheService,
    private val downloadManager: com.lucasdss.ftpmusic.app.data.cache.DownloadManager,
    private val playlistDao: com.lucasdss.ftpmusic.app.data.db.PlaylistDao,
    private val playlistRepo: com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository,
    private val favoriteRepository: com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository,
    private val desiredRepository: com.lucasdss.ftpmusic.app.data.repository.DesiredRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(ArtistDetailState())
    val state: StateFlow<ArtistDetailState> = _state.asStateFlow()
    private val auth = SubsonicAuthHelper()
    private var username: String = ""
    private var password: String = ""

    private val albumPending = FavoritePendingStore()
    private val artistPending = FavoritePendingStore()
    private val trackPending = FavoritePendingStore()
    private val trackToggleMutexes = ConcurrentHashMap<String, Mutex>()

    private fun trackMutex(trackId: String): Mutex = trackToggleMutexes.getOrPut(trackId) { Mutex() }

    init {
        // Reactive album + artist reactions: Room flows keep thumbs in sync;
        // pending overlay survives stale emissions mid-toggle.
        viewModelScope.launch {
            try {
                kotlinx.coroutines.flow.combine(
                    metadataDao.getStarredAlbumIdsFlow(),
                    metadataDao.getDislikedAlbumIdsFlow(),
                    metadataDao.getStarredArtistIdsFlow(),
                    metadataDao.getDislikedArtistIdsFlow(),
                ) { likedAlbums, dislikedAlbums, likedArtists, dislikedArtists ->
                    listOf(
                        likedAlbums.toSet(),
                        dislikedAlbums.toSet(),
                        likedArtists.toSet(),
                        dislikedArtists.toSet(),
                    )
                }.collect { sets ->
                    albumPending.reconcile(sets[0], sets[1])
                    artistPending.reconcile(sets[2], sets[3])
                    _state.value = _state.value.copy(
                        likedAlbumIds = albumPending.mergeLiked(sets[0]),
                        dislikedAlbumIds = albumPending.mergeDisliked(sets[1]),
                        likedArtistIds = artistPending.mergeLiked(sets[2]),
                        dislikedArtistIds = artistPending.mergeDisliked(sets[3]),
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // Reactions unavailable — thumbs just render inactive.
            }
        }
    }

    companion object {
        private const val TRACKS_PAGE_SIZE = 50

        /** Safety cap for the N1 dedupe page-chase loop. */
        private const val MAX_PAGE_CHASE = 20
    }

    // ── Songs browse pagination (ADR-0152) ─────────────────────────────

    /** In-flight Songs page load (first page or load-more). */
    private var songsJob: Job? = null

    /** Invalidates stale pages after a sort change or artist change (N3). */
    private var songsGeneration = 0

    /** Exact membership artist name used for page 1 — avoids ""/"Unknown" drift. */
    private var songsArtistName: String = ""
    private var songsCursor: ArtistSongsCursor? = null

    /** Full ordered catalog for album-block / random modes. */
    private var songsSource: List<Track>? = null
    private var songsSourceIndex: Int = 0
    private var songsRandomSeed: Int = Random.nextInt()

    private data class SongsFirstPage(
        val tracks: List<Track>,
        val hasMore: Boolean,
        val cursor: ArtistSongsCursor? = null,
        val source: List<Track>? = null,
        val sourceIndex: Int = 0,
    )

    fun loadArtist(artistId: String) {
        username = storage.get(SecureStorage.KEY_USERNAME) ?: ""
        password = storage.get(SecureStorage.KEY_PASSWORD) ?: ""
        val savedSort = ArtistSongsSort.fromKey(storage.get(SecureStorage.KEY_ARTIST_SONGS_SORT))
        // N3: a Songs load from the previous artist must never commit after this one.
        songsJob?.cancel()
        songsJob = null
        songsGeneration++
        val generation = songsGeneration
        songsCursor = null
        songsSource = null
        songsSourceIndex = 0
        if (savedSort.isRandom) songsRandomSeed = Random.nextInt()
        viewModelScope.launch {
            _state.value = _state.value.copy(
                isLoading = true,
                error = null,
                songsSort = savedSort,
                isLoadingSongs = true,
                isLoadingMoreTracks = false,
            )
            try {
                // Local-first: read artist name + albums from the cached_albums table.
                // Both the artist list count and this page now come from the same
                // source, so counts are always consistent.
                val cachedArtist = metadataDao.getArtistById(artistId)
                val artistNameHint = cachedArtist?.name
                // Shared album+track membership (ArtistViewMembership) — same rule for
                // Albums tab, Songs tab, Play All, Download All, Add to Playlist.
                val cachedAlbums = ArtistViewMembership.loadAlbums(metadataDao, artistId, artistNameHint)
                val localAlbums = cachedAlbums.map { it.toAlbum() }
                val nameForView = artistNameHint ?: localAlbums.firstOrNull()?.artist

                // Load first page of artist-view tracks (sort-aware, ADR-0152)
                songsArtistName = nameForView.orEmpty()
                val firstPage = loadSongsFirstPage(artistId, nameForView, savedSort)
                if (generation != songsGeneration) return@launch
                songsCursor = firstPage.cursor
                songsSource = firstPage.source
                songsSourceIndex = firstPage.sourceIndex
                val localTracks = firstPage.tracks
                val catalogCount = try {
                    ArtistViewMembership.countTracks(trackDao, artistId, nameForView)
                } catch (_: Exception) {
                    localTracks.size
                }

                if (localAlbums.isNotEmpty() || cachedArtist != null || localTracks.isNotEmpty()) {
                    val name = nameForView ?: "Unknown"
                    val emptyCatalog = localAlbums.isEmpty() && localTracks.isEmpty()
                    val isDesired = try {
                        desiredRepository.findMatchingDesired(
                            entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ARTIST,
                            title = name,
                            musicbrainzId = cachedArtist?.musicbrainzId,
                        ) != null
                    } catch (_: Exception) {
                        false
                    }
                    // countTracks / findMatchingDesired are suspend calls: re-check
                    // so artist A's commit cannot land on artist B after a nav (N3).
                    if (generation != songsGeneration) return@launch
                    _state.value = _state.value.copy(
                        artistId = artistId,
                        name = name,
                        albums = localAlbums,
                        tracks = localTracks,
                        hasMoreTracks = firstPage.hasMore,
                        publicRating = cachedArtist?.publicRating,
                        publicRatingVotes = cachedArtist?.publicRatingVotes,
                        similarArtists = lastFmService.parseStoredJson(cachedArtist?.similarArtistsJson),
                        biography = TextHtml.sanitizeBiography(cachedArtist?.biography),
                        isLoading = false,
                        isLoadingSongs = false,
                        showAddDesired = emptyCatalog,
                        isDesired = isDesired,
                        catalogTrackCount = catalogCount,
                    )
                    loadReactions(localTracks.map { it.id })
                    refreshAlbumDownloadStatuses(localAlbums.map { it.id })
                    // Lazy: fetch public rating from MusicBrainz if not yet cached
                    if (cachedArtist?.publicRating == null && !offlineModeManager.isOffline.value) {
                        fetchPublicRating(artistId, cachedArtist?.name)
                    }
                    // Lazy: fetch similar artists from last.fm if not yet cached
                    if (cachedArtist?.similarArtistsJson == null && !offlineModeManager.isOffline.value) {
                        fetchSimilarArtists(artistId, cachedArtist?.name ?: localAlbums.firstOrNull()?.artist)
                    }
                    // Lazy: biography for stubs / unenriched library artists
                    if (cachedArtist?.biography.isNullOrBlank() && !offlineModeManager.isOffline.value) {
                        fetchBiography(
                            artistId,
                            cachedArtist?.name ?: name,
                            cachedArtist?.musicbrainzId,
                        )
                    }
                    return@launch
                }

                // Nothing cached for this artist — fall back to the live API only if online.
                if (generation != songsGeneration) return@launch
                if (!offlineModeManager.isOffline.value) {
                    songsArtistName = ""
                    val authParams = auth.buildAuthParams(username, password)
                    val response = api.getArtist(id = artistId, auth = authParams)
                    val sr = response["subsonic-response"] as? Map<*, *>
                    val artistData = sr?.get("artist") as? Map<*, *>
                    val name = artistData?.get("name") as? String ?: "Unknown"
                    val albumsData = artistData?.get("album") as? List<*>
                    val albums = albumsData?.mapNotNull { a ->
                        val m = a as? Map<*, *> ?: return@mapNotNull null
                        Album(
                            id = m["id"] as? String ?: return@mapNotNull null,
                            name = m["name"] as? String ?: return@mapNotNull null,
                            artist = m["artist"] as? String,
                            year = (m["year"] as? Number)?.toInt(),
                            coverArt = m["coverArt"] as? String,
                        )
                    } ?: emptyList()
                    if (generation != songsGeneration) return@launch
                    _state.value =
                        _state.value.copy(
                            artistId = artistId,
                            name = name,
                            albums = albums,
                            tracks = emptyList(),
                            hasMoreTracks = false,
                            isLoading = false,
                            isLoadingSongs = false,
                        )
                } else {
                    _state.value = _state.value.copy(
                        artistId = artistId,
                        name = cachedArtist?.name ?: "Unknown",
                        albums = emptyList(),
                        tracks = emptyList(),
                        hasMoreTracks = false,
                        isLoading = false,
                        isLoadingSongs = false,
                        error = "No cached albums for this artist",
                    )
                }
            } catch (e: Exception) {
                // N3: never surface artist A's failure on artist B's screen.
                if (generation != songsGeneration) return@launch
                _state.value = _state.value.copy(
                    error = e.message,
                    isLoading = false,
                    isLoadingSongs = false,
                )
            }
        }
    }

    /** Lazy-fetch the artist's public rating from MusicBrainz and persist it. */
    private fun fetchPublicRating(artistId: String, artistName: String?) {
        if (artistName.isNullOrBlank()) return
        viewModelScope.launch {
            try {
                val (rating, mbid) = musicBrainzService.fetchArtistRating(artistName)
                if (rating.value != null) {
                    metadataDao.setArtistPublicRating(artistId, rating.value, rating.votes, mbid)
                    _state.value = _state.value.copy(
                        publicRating = rating.value,
                        publicRatingVotes = rating.votes,
                    )
                }
            } catch (_: Exception) {
                // Network/parsing failure — leave rating null, retry next open
            }
        }
    }

    /** Lazy-fetch similar artists from last.fm and persist as JSON. */
    private fun fetchSimilarArtists(artistId: String, artistName: String?) {
        if (artistName.isNullOrBlank()) return
        viewModelScope.launch {
            try {
                val similar = lastFmService.fetchSimilarArtists(artistName)
                if (similar.isNotEmpty()) {
                    metadataDao.setArtistSimilarArtists(artistId, lastFmService.toStoredJson(similar))
                    _state.value = _state.value.copy(similarArtists = similar)
                }
            } catch (_: Exception) {
                // Network/parsing failure — retry next open
            }
        }
    }

    private fun fetchBiography(artistId: String, artistName: String?, mbid: String?) {
        if (artistName.isNullOrBlank()) return
        viewModelScope.launch {
            try {
                val bio = TextHtml.sanitizeBiography(lastFmService.fetchArtistInfo(artistName, mbid))
                if (!bio.isNullOrBlank()) {
                    try {
                        metadataDao.setArtistBiography(artistId, bio)
                    } catch (_: Exception) {
                    }
                    if (_state.value.artistId == artistId) {
                        _state.value = _state.value.copy(biography = bio)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Resolve a Last.fm similar-artist name to a local cached artist id.
     * Prefers exact case-insensitive name match, then first search hit.
     */
    fun resolveSimilarArtist(name: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            try {
                val hits = metadataDao.searchArtists(SearchQueryNormalizer.escapeLike(name))
                val exact = hits.firstOrNull { it.name.equals(name, ignoreCase = true) }
                onResult(exact?.id ?: hits.firstOrNull()?.id)
            } catch (_: Exception) {
                onResult(null)
            }
        }
    }

    /** Change the global Songs browse sort (ADR-0152). Persists and reloads page 1. */
    fun setSongsSort(sort: ArtistSongsSort) {
        val current = _state.value
        // Re-selecting Random must reshuffle; other modes are idempotent.
        if (current.songsSort == sort && !sort.isRandom) return
        storage.put(SecureStorage.KEY_ARTIST_SONGS_SORT, sort.key)
        if (current.artistId.isBlank()) {
            _state.value = current.copy(songsSort = sort)
            return
        }
        if (sort.isRandom) songsRandomSeed = Random.nextInt()
        startSongsReload(sort)
    }

    /** Cursor-based pagination: next page of artist-view tracks (same membership as Play All). */
    fun loadMoreTracks() {
        val state = _state.value
        if (state.isLoadingMoreTracks || state.isLoadingSongs || !state.hasMoreTracks) return
        if (state.artistId.isBlank()) return
        val generation = songsGeneration
        songsJob = viewModelScope.launch {
            _state.value = _state.value.copy(isLoadingMoreTracks = true)
            try {
                when {
                    songsSource != null -> appendFullSourcePage(generation)
                    else -> appendKeysetPages(generation, state.songsSort)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == songsGeneration) {
                    _state.value = _state.value.copy(isLoadingMoreTracks = false)
                }
            }
        }
    }

    private fun startSongsReload(sort: ArtistSongsSort) {
        songsJob?.cancel()
        songsGeneration++
        val generation = songsGeneration
        songsCursor = null
        songsSource = null
        songsSourceIndex = 0
        _state.value = _state.value.copy(
            songsSort = sort,
            tracks = emptyList(),
            hasMoreTracks = true,
            isLoadingSongs = true,
            isLoadingMoreTracks = false,
        )
        songsJob = viewModelScope.launch {
            try {
                val page = loadSongsFirstPage(_state.value.artistId, songsArtistName.ifEmpty { null }, sort)
                if (generation != songsGeneration) return@launch
                songsCursor = page.cursor
                songsSource = page.source
                songsSourceIndex = page.sourceIndex
                _state.value = _state.value.copy(
                    tracks = page.tracks,
                    hasMoreTracks = page.hasMore,
                    isLoadingSongs = false,
                )
                loadReactions(page.tracks.map { it.id })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == songsGeneration) {
                    _state.value = _state.value.copy(isLoadingSongs = false)
                }
            }
        }
    }

    /**
     * Loads page 1 for [sort]. Keyset modes hit SQL; album-block/random modes load
     * the full membership once and keep the ordered source for load-more.
     *
     * Pure: no ViewModel fields are mutated, so a stale load cannot corrupt the
     * cursor/source of a newer generation.
     */
    private suspend fun loadSongsFirstPage(
        artistId: String,
        artistName: String?,
        sort: ArtistSongsSort,
    ): SongsFirstPage {
        if (sort.isKeyset) {
            val raw = ArtistViewMembership.loadSongsKeysetPage(
                trackDao = trackDao,
                artistId = artistId,
                artistName = artistName,
                sort = sort,
                limit = TRACKS_PAGE_SIZE,
            )
            return SongsFirstPage(
                tracks = raw.map { it.toTrack() },
                hasMore = raw.size >= TRACKS_PAGE_SIZE,
                cursor = raw.lastOrNull()?.toSongsCursor(sort),
            )
        }

        val seed = songsRandomSeed
        val allTracks = ArtistViewMembership.loadAllTracks(trackDao, artistId, artistName)
            .map { it.toTrack() }
        val albumYearById = if (sort.mode == ArtistSongsMode.ALBUM_YEAR) {
            ArtistViewMembership.loadAlbumYears(
                metadataDao,
                allTracks.mapNotNull { it.albumId }.distinct(),
            )
        } else {
            emptyMap()
        }
        val ordered = withContext(Dispatchers.Default) {
            ArtistSongsSorter.order(
                tracks = allTracks,
                sort = sort,
                albumYearById = albumYearById,
                // Capture the seed before leaving the caller's thread so a racing
                // reseed cannot change an in-flight generation's shuffle.
                random = Random(seed),
            )
        }
        return SongsFirstPage(
            tracks = ordered.take(TRACKS_PAGE_SIZE),
            hasMore = ordered.size > TRACKS_PAGE_SIZE,
            source = ordered,
            sourceIndex = minOf(TRACKS_PAGE_SIZE, ordered.size),
        )
    }

    private fun appendFullSourcePage(generation: Int) {
        val source = songsSource ?: return
        if (generation != songsGeneration) return
        val from = songsSourceIndex
        if (from >= source.size) {
            _state.value = _state.value.copy(hasMoreTracks = false, isLoadingMoreTracks = false)
            return
        }
        val to = minOf(from + TRACKS_PAGE_SIZE, source.size)
        songsSourceIndex = to
        val existing = _state.value.tracks
        val existingIds = existing.mapTo(HashSet(existing.size)) { it.id }
        val fresh = source.subList(from, to).filter { it.id !in existingIds }
        _state.value = _state.value.copy(
            tracks = existing + fresh,
            hasMoreTracks = to < source.size,
            isLoadingMoreTracks = false,
        )
        loadReactions(fresh.map { it.id })
    }

    /**
     * Fetches keyset pages until at least one new row is appended or the catalog
     * ends (N1). Play counts can move rows across the cursor between pages, so a
     * fully-deduped page must not leave the UI waiting on `tracks.size` forever.
     */
    private suspend fun appendKeysetPages(generation: Int, sort: ArtistSongsSort) {
        val artistId = _state.value.artistId
        val artistName = songsArtistName.ifEmpty { null }
        var cursor = songsCursor
        var hasMore = true
        var iterations = 0
        while (iterations++ < MAX_PAGE_CHASE) {
            val raw = ArtistViewMembership.loadSongsKeysetPage(
                trackDao = trackDao,
                artistId = artistId,
                artistName = artistName,
                sort = sort,
                limit = TRACKS_PAGE_SIZE,
                cursor = cursor,
            )
            if (generation != songsGeneration) return
            // Advance the cursor from the RAW page even when every row is a duplicate.
            raw.lastOrNull()?.toSongsCursor(sort)?.let { rawCursor ->
                cursor = rawCursor
                songsCursor = rawCursor
            }
            hasMore = raw.size >= TRACKS_PAGE_SIZE
            val existing = _state.value.tracks
            val existingIds = existing.mapTo(HashSet(existing.size)) { it.id }
            val fresh = raw.map { it.toTrack() }.filter { it.id !in existingIds }
            if (fresh.isNotEmpty()) {
                _state.value = _state.value.copy(
                    tracks = existing + fresh,
                    hasMoreTracks = hasMore,
                    isLoadingMoreTracks = false,
                )
                loadReactions(fresh.map { it.id })
                return
            }
            if (!hasMore) break
        }
        _state.value = _state.value.copy(
            // Exhausted (or the chase cap was hit with only duplicates): stop the
            // UI from re-arming a load-more that would spin on the same cursor.
            hasMoreTracks = false,
            isLoadingMoreTracks = false,
        )
    }

    private fun TrackEntity.toSongsCursor(sort: ArtistSongsSort): ArtistSongsCursor? = when (sort.mode) {
        ArtistSongsMode.PLAY_COUNT -> ArtistSongsCursor.PlayCount(playCount, title, id)
        ArtistSongsMode.TRACK_NAME -> ArtistSongsCursor.Title(title, id)
        else -> null
    }

    private fun com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity.toAlbum(): Album = Album(
        id = id,
        name = name,
        artist = artist,
        year = year,
        coverArt = coverArt,
        songCount = songCount,
        duration = duration,
    )

    private fun TrackEntity.toTrack(): Track = toPlaybackTrack()

    fun buildStreamUrl(trackId: String): String {
        val base = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
        return auth.buildStreamUrl(base, trackId, username, password)
    }

    fun playTrack(index: Int) {
        val tracks = _state.value.tracks
        if (index < 0 || index >= tracks.size) return
        val urls = tracks.map { buildStreamUrl(it.id) }
        val state = _state.value
        // Journal-only source: keep Priority intact on a track tap (CP-1/CP-12).
        playbackManager.playAlbum(
            tracks,
            urls,
            startIndex = index,
            journalSource = PlaybackManager.JournalSource(
                type = "artist",
                id = state.artistId,
                name = state.name,
            ),
        )
    }

    /**
     * Play full artist catalog using [ArtistPlayOrder] preference (ADR-0141).
     * Default SHUFFLE; does not use the paginated Songs-tab list.
     */
    fun playAll() {
        viewModelScope.launch {
            preparePlayMutex.withLock {
                val prepared = prepareOrderedCatalog() ?: return@withLock
                val (tracks, urls, order) = prepared
                val state = _state.value
                // Song shuffle may reshuffle via shuffleAlbum; album-aware modes must
                // keep within-album track order from ArtistPlayOrderer (ADR-0145).
                val started = if (order.isSongShuffle) {
                    playbackManager.tryShuffleContext(
                        tracks,
                        urls,
                        sourceType = "artist",
                        sourceId = state.artistId,
                        sourceName = state.name,
                    )
                } else {
                    playbackManager.tryStartContext(
                        tracks,
                        urls,
                        sourceType = "artist",
                        sourceId = state.artistId,
                        sourceName = state.name,
                    )
                }
                if (!started) _showOverwriteModal.value = true
            }
        }
    }

    private val _showOverwriteModal = kotlinx.coroutines.flow.MutableStateFlow(false)
    val showOverwriteModal: kotlinx.coroutines.flow.StateFlow<Boolean> = _showOverwriteModal

    fun resolveOverwrite(clearAndPlay: Boolean) {
        _showOverwriteModal.value = false
        playbackManager.resolveOverwrite(clearAndPlay)
    }

    // ── Queue actions (parity with Album detail) ───────────────────────

    /** Insert all artist tracks at Priority front (Play Next), same order as Play All. */
    fun playNextAll() {
        viewModelScope.launch {
            preparePlayMutex.withLock {
                val prepared = prepareOrderedCatalog() ?: return@withLock
                val (tracks, urls, _) = prepared
                // Reverse so the FIRST track ends up playing next.
                tracks.zip(urls).reversed().forEach { (track, url) ->
                    playbackManager.playNext(track, url)
                }
            }
        }
    }

    /** Append all artist tracks (Add to Queue), same order as Play All. */
    fun addAllToQueue() {
        viewModelScope.launch {
            preparePlayMutex.withLock {
                val prepared = prepareOrderedCatalog() ?: return@withLock
                val (tracks, urls, _) = prepared
                tracks.zip(urls).forEach { (track, url) ->
                    playbackManager.addToQueue(track, url)
                }
            }
        }
    }

    /**
     * Full artist-view catalog (same membership as Albums/Songs), ordered by preference.
     * Used by Play All, Play Next All, Add All to Queue, Download All, Add to Playlist.
     */
    private suspend fun prepareOrderedCatalog(): Triple<List<Track>, List<String>, ArtistPlayOrder>? {
        val catalog = loadFullArtistViewTracks() ?: return null
        val order = ArtistPlayOrder.fromKey(storage.get(SecureStorage.KEY_ARTIST_PLAY_ORDER))
        val albumIds = catalog.mapNotNull { it.albumId }.distinct()
        val albumYearById = try {
            ArtistViewMembership.loadAlbumYears(metadataDao, albumIds)
        } catch (_: Exception) {
            emptyMap()
        }
        val ordered = ArtistPlayOrderer.order(catalog, order, albumYearById)
        val urls = ordered.map { buildStreamUrl(it.id) }
        return Triple(ordered, urls, order)
    }

    /** Loads every track in the artist-view membership set (no pagination). */
    private suspend fun loadFullArtistViewTracks(): List<Track>? {
        val artistId = _state.value.artistId
        if (artistId.isBlank()) return null
        _state.value = _state.value.copy(isPreparingPlay = true)
        return try {
            val entities = ArtistViewMembership.loadAllTracks(
                trackDao,
                artistId,
                _state.value.name.takeIf { it.isNotBlank() },
            )
            if (entities.isEmpty()) null else entities.map { it.toTrack() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-artist", "loadFullArtistViewTracks failed: ${e.message}")
            null
        } finally {
            _state.value = _state.value.copy(isPreparingPlay = false)
        }
    }

    /** Track ids for Add to Playlist — full artist-view catalog. */
    suspend fun catalogTrackIds(): List<String> = preparePlayMutex.withLock {
        loadFullArtistViewTracks()?.map { it.id }.orEmpty()
    }

    /** Serializes Play All / queue-all so double-taps cannot race (ADR-0141). */
    private val preparePlayMutex = Mutex()

    /** Insert a single track at the front of the Priority Queue. */
    fun playNextTrack(track: Track, url: String) {
        playbackManager.playNext(track, url)
    }

    /** Append a single track to the Priority Queue. */
    fun addToQueueTrack(track: Track, url: String) {
        playbackManager.addToQueue(track, url)
    }

    /** Download a single track (priority=1 → permanent, never evicted). */
    fun downloadTrack(track: Track) {
        viewModelScope.launch { downloadTrackInternal(track) }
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
                if (!_downloadedTrackIds.contains(track.id)) _downloadedTrackIds.add(track.id)
                _queuedTrackIds.remove(track.id)
                return
            }
            if (track.id !in _queuedTrackIds) _queuedTrackIds.add(track.id)
            // Poll Room until download lands so badge does not stick on "queued".
            viewModelScope.launch {
                repeat(60) {
                    kotlinx.coroutines.delay(1_000)
                    val entity = runCatching { trackDao.getTracksByIds(listOf(track.id)).firstOrNull() }
                        .getOrNull() ?: return@repeat
                    if (entity.isDownloaded || entity.cachedFilePath != null) {
                        if (entity.isDownloaded && track.id !in _downloadedTrackIds) {
                            _downloadedTrackIds.add(track.id)
                        }
                        if (entity.cachedFilePath != null && track.id !in _cachedTrackIds) {
                            _cachedTrackIds.add(track.id)
                        }
                        _queuedTrackIds.remove(track.id)
                        return@launch
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-artist", "downloadTrack enqueue failed: ${e.message}")
        }
    }

    /** Download full artist-view catalog (skip already downloaded). */
    fun downloadAll() {
        viewModelScope.launch {
            preparePlayMutex.withLock {
                val tracks = loadFullArtistViewTracks() ?: return@withLock
                tracks.forEach { downloadTrackInternal(it) }
            }
        }
    }

    fun isDownloaded(trackId: String): Boolean = _downloadedTrackIds.contains(trackId)

    fun isCached(trackId: String): Boolean = _cachedTrackIds.contains(trackId)

    fun isQueued(trackId: String): Boolean =
        trackId in _queuedTrackIds &&
            trackId !in _downloadedTrackIds &&
            trackId !in _cachedTrackIds

    private val _downloadedTrackIds = androidx.compose.runtime.mutableStateListOf<String>()
    private val _cachedTrackIds = androidx.compose.runtime.mutableStateListOf<String>()
    private val _queuedTrackIds = androidx.compose.runtime.mutableStateListOf<String>()
    /** Album id → download badge status for Artist Albums grid (ADR-0173). */
    private val _albumDownloadStatus = MutableStateFlow<Map<String, String>>(emptyMap())
    val albumDownloadStatus: StateFlow<Map<String, String>> = _albumDownloadStatus.asStateFlow()
    val downloadedTrackIds: List<String> get() = _downloadedTrackIds.toList()

    // ── Like / rating (parity with Album detail) ───────────────────────
    // Track reaction ids live on ArtistDetailState so Compose collecting `state`
    // recomposes on toggle (separate StateFlows were unread by the UI).

    private val _trackRatings = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Int>>(emptyMap())
    val trackRatings = _trackRatings.asStateFlow()

    fun isTrackLiked(trackId: String): Boolean = _state.value.likedTrackIds.contains(trackId)

    fun isTrackDisliked(trackId: String): Boolean = _state.value.dislikedTrackIds.contains(trackId)

    fun getTrackRating(trackId: String): Int = _trackRatings.value[trackId] ?: 0

    /** Load persisted like/dislike + download/cache for [trackIds], always merging
     *  into existing sets so a slow first-page job cannot wipe a later page-2 merge. */
    private fun loadReactions(trackIds: List<String>) {
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            try {
                val entities = trackDao.getTracksByIds(trackIds)
                val roomLiked = entities.filter { it.starredAt != null }.map { it.id }.toSet()
                val roomDisliked = entities.filter { it.isDisliked }.map { it.id }.toSet()
                val idSet = trackIds.toSet()
                val likedBase = (_state.value.likedTrackIds - idSet) + roomLiked
                val dislikedBase = (_state.value.dislikedTrackIds - idSet) + roomDisliked
                trackPending.reconcile(likedBase, dislikedBase)
                _state.value = _state.value.copy(
                    likedTrackIds = trackPending.mergeLiked(likedBase),
                    dislikedTrackIds = trackPending.mergeDisliked(dislikedBase),
                )
                // ADR-0173: hydrate download/cache badges from Room (write-path alone was incomplete).
                val downloaded = entities.filter { it.isDownloaded }.map { it.id }
                val cached = entities.filter { it.cachedFilePath != null }.map { it.id }
                _downloadedTrackIds.removeAll { it in idSet }
                _cachedTrackIds.removeAll { it in idSet }
                downloaded.forEach { id -> if (id !in _downloadedTrackIds) _downloadedTrackIds.add(id) }
                cached.forEach { id -> if (id !in _cachedTrackIds) _cachedTrackIds.add(id) }
                // Clear sticky "queued" once Room shows downloaded/cached.
                val done = (downloaded + cached).toSet()
                _queuedTrackIds.removeAll { it in done }
            } catch (_: Exception) {}
        }
    }

    /** Batch album cover download badges for the Artist Albums grid. */
    fun refreshAlbumDownloadStatuses(albumIds: List<String>) {
        if (albumIds.isEmpty()) return
        viewModelScope.launch {
            try {
                val allTrackEntities = trackDao.getTracksByAlbumIds(albumIds)
                val statusByAlbum = mutableMapOf<String, String>()
                for (albumId in albumIds) {
                    val tracks = allTrackEntities.filter { it.albumId == albumId }
                    if (tracks.isEmpty()) {
                        statusByAlbum[albumId] = "none"
                        continue
                    }
                    val allDownloaded = tracks.all { it.isDownloaded }
                    val anyDownloaded = tracks.any { it.isDownloaded }
                    val anyCached = tracks.any { it.cachedFilePath != null }
                    statusByAlbum[albumId] = when {
                        allDownloaded -> "downloaded"
                        anyDownloaded || anyCached -> "cached"
                        else -> "none"
                    }
                }
                _albumDownloadStatus.value = _albumDownloadStatus.value + statusByAlbum
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-artist", "refreshAlbumDownloadStatuses: ${e.message}")
            }
        }
    }

    fun toggleTrackLike(trackId: String) {
        val previousLiked = _state.value.likedTrackIds
        val previousDisliked = _state.value.dislikedTrackIds
        val isLiked = trackId in previousLiked
        if (isLiked) {
            trackPending.set(trackId, FavoritePendingKind.Neutral)
            _state.value = _state.value.copy(likedTrackIds = previousLiked - trackId)
        } else {
            trackPending.set(trackId, FavoritePendingKind.Liked)
            _state.value = _state.value.copy(
                likedTrackIds = previousLiked + trackId,
                dislikedTrackIds = previousDisliked - trackId,
            )
        }
        viewModelScope.launch {
            trackMutex(trackId).withLock {
                try {
                    if (isLiked) {
                        favoriteRepository.unlikeTrack(trackId)
                    } else {
                        favoriteRepository.likeTrack(trackId)
                    }
                } catch (_: Exception) {
                    trackPending.clear(trackId)
                    _state.value = _state.value.copy(
                        likedTrackIds = previousLiked,
                        dislikedTrackIds = previousDisliked,
                    )
                }
            }
        }
    }

    /** Toggle thumbs-down (local dislike). Mutual exclusion: disliking clears like. */
    fun toggleTrackDislike(trackId: String) {
        val previousLiked = _state.value.likedTrackIds
        val previousDisliked = _state.value.dislikedTrackIds
        val isDisliked = trackId in previousDisliked
        if (isDisliked) {
            trackPending.set(trackId, FavoritePendingKind.Neutral)
            _state.value = _state.value.copy(dislikedTrackIds = previousDisliked - trackId)
        } else {
            trackPending.set(trackId, FavoritePendingKind.Disliked)
            _state.value = _state.value.copy(
                dislikedTrackIds = previousDisliked + trackId,
                likedTrackIds = previousLiked - trackId,
            )
        }
        viewModelScope.launch {
            trackMutex(trackId).withLock {
                try {
                    if (isDisliked) {
                        favoriteRepository.clearDislikeTrack(trackId)
                    } else {
                        favoriteRepository.dislikeTrack(trackId)
                    }
                } catch (_: Exception) {
                    trackPending.clear(trackId)
                    _state.value = _state.value.copy(
                        likedTrackIds = previousLiked,
                        dislikedTrackIds = previousDisliked,
                    )
                }
            }
        }
    }

    fun rateTrack(trackId: String, rating: Int) {
        val clamped = rating.coerceIn(0, 5)
        _trackRatings.value = _trackRatings.value + (trackId to clamped)
        viewModelScope.launch {
            try {
                favoriteRepository.rateTrack(trackId, clamped)
            } catch (_: Exception) {
            }
        }
    }

    // ── Album favorites (thumbs, like == server star) ───────────────────

    /** Toggle album like (star). Optimistic with rollback; mutual exclusion:
     *  liking clears dislike. Room flow refreshes the id sets on success. */
    fun toggleAlbumLike(albumId: String) {
        val liked = _state.value.likedAlbumIds.contains(albumId)
        val previous = _state.value
        albumPending.set(albumId, if (liked) FavoritePendingKind.Neutral else FavoritePendingKind.Liked)
        _state.value = _state.value.copy(
            likedAlbumIds = if (liked) previous.likedAlbumIds - albumId else previous.likedAlbumIds + albumId,
            dislikedAlbumIds = previous.dislikedAlbumIds - albumId,
        )
        viewModelScope.launch {
            try {
                if (liked) {
                    favoriteRepository.unlikeAlbum(albumId)
                } else {
                    favoriteRepository.likeAlbum(albumId)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("ftpmusic-artist", "toggleAlbumLike failed — rolled back", e)
                albumPending.clear(albumId)
                _state.value = previous
            }
        }
    }

    /** Toggle album dislike (local-only). Optimistic with rollback; mutual
     *  exclusion: disliking clears like (star). */
    fun toggleAlbumDislike(albumId: String) {
        val disliked = _state.value.dislikedAlbumIds.contains(albumId)
        val previous = _state.value
        albumPending.set(albumId, if (disliked) FavoritePendingKind.Neutral else FavoritePendingKind.Disliked)
        _state.value = _state.value.copy(
            dislikedAlbumIds = if (disliked) {
                previous.dislikedAlbumIds - albumId
            } else {
                previous.dislikedAlbumIds +
                    albumId
            },
            likedAlbumIds = previous.likedAlbumIds - albumId,
        )
        viewModelScope.launch {
            try {
                if (disliked) {
                    favoriteRepository.clearDislikeAlbum(albumId)
                } else {
                    favoriteRepository.dislikeAlbum(albumId)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("ftpmusic-artist", "toggleAlbumDislike failed — rolled back", e)
                albumPending.clear(albumId)
                _state.value = previous
            }
        }
    }

    fun toggleArtistLike(artistId: String) {
        val liked = _state.value.likedArtistIds.contains(artistId)
        val previous = _state.value
        artistPending.set(artistId, if (liked) FavoritePendingKind.Neutral else FavoritePendingKind.Liked)
        _state.value = _state.value.copy(
            likedArtistIds = if (liked) previous.likedArtistIds - artistId else previous.likedArtistIds + artistId,
            dislikedArtistIds = previous.dislikedArtistIds - artistId,
        )
        viewModelScope.launch {
            try {
                if (liked) favoriteRepository.unlikeArtist(artistId) else favoriteRepository.likeArtist(artistId)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("ftpmusic-artist", "toggleArtistLike failed — rolled back", e)
                artistPending.clear(artistId)
                _state.value = previous
            }
        }
    }

    fun toggleArtistDislike(artistId: String) {
        val disliked = _state.value.dislikedArtistIds.contains(artistId)
        val previous = _state.value
        artistPending.set(artistId, if (disliked) FavoritePendingKind.Neutral else FavoritePendingKind.Disliked)
        _state.value = _state.value.copy(
            dislikedArtistIds = if (disliked) {
                previous.dislikedArtistIds - artistId
            } else {
                previous.dislikedArtistIds +
                    artistId
            },
            likedArtistIds = previous.likedArtistIds - artistId,
        )
        viewModelScope.launch {
            try {
                if (disliked) {
                    favoriteRepository.clearDislikeArtist(artistId)
                } else {
                    favoriteRepository.dislikeArtist(artistId)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("ftpmusic-artist", "toggleArtistDislike failed — rolled back", e)
                artistPending.clear(artistId)
                _state.value = previous
            }
        }
    }

    fun toggleDesired() {
        val s = _state.value
        if (!s.showAddDesired || s.name.isBlank()) return
        viewModelScope.launch {
            try {
                val cached = metadataDao.getArtistById(s.artistId)
                val mbid = cached?.musicbrainzId
                if (s.isDesired) {
                    desiredRepository.removeMatching(
                        entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ARTIST,
                        title = s.name,
                        musicbrainzId = mbid,
                    )
                    _state.value = _state.value.copy(isDesired = false)
                } else {
                    desiredRepository.addDesired(
                        entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ARTIST,
                        title = s.name,
                        musicbrainzId = mbid,
                        source = if (s.artistId.startsWith("mb:")) "musicbrainz" else "manual",
                    )
                    _state.value = _state.value.copy(isDesired = true)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("ftpmusic-artist", "toggleDesired failed", e)
            }
        }
    }

    // ── Playlist picker support (parity with Album detail) ─────────────

    private val _playlists = MutableStateFlow<List<PlaylistView>>(
        emptyList(),
    )
    val playlists = _playlists.asStateFlow()

    fun loadPlaylists() {
        viewModelScope.launch {
            try {
                val local = playlistDao.getAll()
                _playlists.value = local.map {
                    com.lucasdss.ftpmusic.app.ui.library.PlaylistView(
                        id = it.id,
                        name = it.name,
                        trackCount = it.trackCount,
                        coverArt = it.coverArt,
                    )
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-artist", "loadPlaylists failed: ${e.message}")
            }
        }
    }

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    fun clearToast() {
        _toast.value = null
    }

    fun addToPlaylist(playlistId: String, trackIds: List<String>) {
        if (playlistId.isBlank() || trackIds.isEmpty()) return
        viewModelScope.launch {
            try {
                val name = _playlists.value.find { it.id == playlistId }?.name ?: "playlist"
                val added = playlistRepo.addToPlaylist(playlistId, trackIds)
                _toast.value = when {
                    added > 0 -> "Added to $name"
                    else -> "Already in playlist"
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-artist", "addToPlaylist failed: ${e.message}")
                _toast.value = "Could not add to playlist"
            }
        }
    }
}
