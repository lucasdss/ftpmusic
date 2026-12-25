package com.lucasdss.ftpmusic.app.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lucasdss.ftpmusic.app.data.cache.CellularMediaPolicy
import com.lucasdss.ftpmusic.app.data.cache.LocalOnlyPolicy
import com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind
import com.lucasdss.ftpmusic.app.data.cover.UserCoverLibrary
import com.lucasdss.ftpmusic.app.data.db.AlbumEntity
import com.lucasdss.ftpmusic.app.data.db.GenreCoverEntity
import com.lucasdss.ftpmusic.app.data.db.ArtistEntity
import com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity
import com.lucasdss.ftpmusic.app.data.db.CachedArtistEntity
import com.lucasdss.ftpmusic.app.data.db.CachedGenreEntity
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.GenreDao
import com.lucasdss.ftpmusic.app.data.db.GenreEntity
import com.lucasdss.ftpmusic.app.data.db.GenreMixDao
import com.lucasdss.ftpmusic.app.data.db.HomeRecentCache
import com.lucasdss.ftpmusic.app.data.db.LibrarySyncMode
import com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker
import com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeDao
import com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistDao
import com.lucasdss.ftpmusic.app.data.db.PlaylistEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistEntryEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistSyncWorker
import com.lucasdss.ftpmusic.app.data.db.RadioFavoriteEntity
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.favorites.FavoritePendingKind
import com.lucasdss.ftpmusic.app.data.favorites.FavoritePendingStore
import com.lucasdss.ftpmusic.app.data.favorites.FavoritesPaging
import com.lucasdss.ftpmusic.app.data.favorites.TrackListReactionCoordinator
import com.lucasdss.ftpmusic.app.data.model.Album
import com.lucasdss.ftpmusic.app.data.model.Artist
import com.lucasdss.ftpmusic.app.data.model.ReplayGainParse
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.playlistimport.ExternalImportResult
import com.lucasdss.ftpmusic.app.data.playlistimport.ImportTrackRef
import com.lucasdss.ftpmusic.app.data.playlistimport.PlaylistImportParsers
import com.lucasdss.ftpmusic.app.data.repository.GenreCoverRepository
import com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository
import com.lucasdss.ftpmusic.app.data.search.SearchQueryNormalizer
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.NetworkAvailabilityHolder
import com.lucasdss.ftpmusic.app.playback.DailyMixGenerationCoordinator
import com.lucasdss.ftpmusic.app.playback.LoudnessTrackEnricher
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.playback.toPlaybackTrack
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class PlaylistSyncBadge { NONE, SYNCED, PENDING, CONFLICT }

enum class PlaylistDownloadBadge { NONE, PARTIAL, FULL }

data class PlaylistView(
    val id: String,
    val name: String,
    val trackCount: Int = 0,
    val coverArt: String? = null,
    val isSynced: Boolean = false,
    val isDownloaded: Boolean = false,
    val syncBadge: PlaylistSyncBadge = PlaylistSyncBadge.NONE,
    val downloadBadge: PlaylistDownloadBadge = PlaylistDownloadBadge.NONE,
    val fixedCoverKind: String? = null,
    val fixedCoverValue: String? = null,
    val primaryArtist: String? = null,
    val primaryAlbum: String? = null,
)

/** ADR-0171: file/paste external playlist import preview sheet. */
data class ExternalImportUi(
    val draftName: String,
    val rows: List<ImportTrackRef>,
    val truncated: Boolean,
    val skippedBlank: Int,
    val isImporting: Boolean = false,
    val error: String? = null,
    val result: ExternalImportResult? = null,
)

data class LibraryState(
    val artists: List<Artist> = emptyList(),
    val albums: List<Album> = emptyList(),
    /** Non-null while an album search is active; browse [albums] stays intact. */
    val albumSearchResults: List<Album>? = null,
    /** Non-null while an artist search is active; browse [artists] stays intact. */
    val artistSearchResults: List<Artist>? = null,
    val randomAlbums: List<Album> = emptyList(),
    val recentlyPlayed: List<TrackEntity> = emptyList(),
    val genres: List<String> = emptyList(),
    val mixCards: List<MixCard> = emptyList(),
    /** Genre name → fixed cover (ADR 0151). */
    val genreCovers: Map<String, GenreCoverEntity> = emptyMap(),
    val playlists: List<PlaylistView> = emptyList(),
    val alphaLetters: List<String> = emptyList(),
    val radioStations: List<RadioStation> = emptyList(),
    /** True when `getUser.adminRole` is true — gates server radio CRUD UI. */
    val isAdmin: Boolean = false,
    /** True while create/update/delete radio is in flight. */
    val isMutatingRadio: Boolean = false,
    val radioMutationError: String? = null,
    /** Set true after a successful create/update so the sheet can dismiss. */
    val radioMutationSuccess: Boolean = false,
    val isLoading: Boolean = false,
    /** True once any DB-backed loader produced data — the full-screen loading
     *  spinner only shows until the first content render (data-first). */
    val hasLoadedOnce: Boolean = false,
    val isCreatingPlaylist: Boolean = false,
    val createPlaylistError: String? = null,
    val playlistCreated: Boolean = false,
    /** The playlist just created (temp id until the server remap flush). */
    val createdPlaylist: PlaylistView? = null,
    val error: String? = null,
    val downloadStatusByAlbumId: Map<String, String> = emptyMap(),
    val isResyncing: Boolean = false,
    /**
     * True while a user-driven soft Home refresh runs (Material PTR / tab re-tap).
     * Not set by lifecycle [onHomeResume] so the indicator does not flash on every return.
     */
    val isSoftRefreshing: Boolean = false,
    /** True while lazy Daily Mix generation runs from a Home open. */
    val isGeneratingMixes: Boolean = false,
    /**
     * True when the configured server URL points at the device itself
     * (127.0.0.1 / localhost) — almost always a stale dev proxy address.
     * Surfaced as a warning; never blocks (adb-reverse dev setups are valid).
     */
    val configWarning: Boolean = false,
    // v43: Entity-level favorites (ledger reads + bookmarked radio)
    val starredAlbums: List<AlbumEntity> = emptyList(),
    val starredArtists: List<ArtistEntity> = emptyList(),
    val bookmarkedRadio: List<RadioFavoriteEntity> = emptyList(),
    val likedAlbumIds: Set<String> = emptySet(),
    val dislikedAlbumIds: Set<String> = emptySet(),
    val likedArtistIds: Set<String> = emptySet(),
    val dislikedArtistIds: Set<String> = emptySet(),
    /** Track list reactions for Home song rows (ADR-0104). */
    val likedTrackIds: Set<String> = emptySet(),
    val dislikedTrackIds: Set<String> = emptySet(),
    val bookmarkedStationIds: Set<String> = emptySet(),
    /** Cover-montage art ids per playlist id (Home Playlists row). */
    val playlistMontages: Map<String, List<String>> = emptyMap(),
    // v43: Home section visibility (Settings → Home & Favorites)
    val showPlaylistsOnHome: Boolean = true,
    val showFavArtistsSection: Boolean = true,
    val showFavAlbumsSection: Boolean = true,
    val showFavRadioSection: Boolean = true,
    /** Ambient first-login sync banner (Home-first redesign). */
    val firstSyncBanner: FirstSyncBannerState = FirstSyncBannerState.Hidden,
    /** Show cellular confirm dialog before starting first-login FULL sync. */
    val showFirstSyncCellularDialog: Boolean = false,
)

/** Albums-tab slice — Compose only invalidates when these fields change. */
data class AlbumTabUi(
    val albums: List<Album> = emptyList(),
    val albumSearchResults: List<Album>? = null,
    val isLoading: Boolean = false,
    val hasLoadedOnce: Boolean = false,
    val likedAlbumIds: Set<String> = emptySet(),
    val dislikedAlbumIds: Set<String> = emptySet(),
    val configWarning: Boolean = false,
    /** Merged Home + Library album download badges (ADR-0173). */
    val downloadStatusByAlbumId: Map<String, String> = emptyMap(),
)

/** Artists-tab slice — Compose only invalidates when these fields change. */
data class ArtistTabUi(
    val artists: List<Artist> = emptyList(),
    val artistSearchResults: List<Artist>? = null,
    val isLoading: Boolean = false,
    val hasLoadedOnce: Boolean = false,
    val likedArtistIds: Set<String> = emptySet(),
    val dislikedArtistIds: Set<String> = emptySet(),
    val configWarning: Boolean = false,
)

data class LibraryShellUi(
    val configWarning: Boolean = false,
    val isLoading: Boolean = false,
    val hasLoadedOnce: Boolean = false,
)

data class RadioStation(val id: String, val name: String, val streamUrl: String, val homePageUrl: String? = null)

/** Parse Subsonic/Navidrome `adminRole` which may arrive as Boolean, String, or Number. */
internal fun parseAdminRole(value: Any?): Boolean = when (value) {
    is Boolean -> value
    is String -> value.equals("true", ignoreCase = true)
    is Number -> value.toInt() != 0
    else -> false
}

@androidx.compose.runtime.Stable
data class MixCard(
    val id: Long,
    val name: String,
    val coverArts: List<String>,
    val songCount: Int = 0,
    val fixedCoverKind: String? = null,
    val fixedCoverValue: String? = null,
    val primaryArtist: String? = null,
    val primaryAlbum: String? = null,
    /** Recipe genres for pack-cover dominant-genre fallback (ADR 0151). */
    val recipeGenres: List<String> = emptyList(),
    /** DM-16: active daily_mix version for Compose key / crossfade. */
    val activeVersion: Int = 1,
)

/** Tuned In chip cap. The shelf stays a bounded FlowRow. */
internal const val HOME_TUNED_IN_LIMIT = 8

/** Retry delay after a transient Daily Mix recipe Flow failure. */
internal const val MIX_RECIPE_OBSERVE_RETRY_MS = 1_000L

/**
 * Recently played genres first, then popularity, blanks dropped, names unique.
 * A one-genre listening session no longer replaces the rest of the shelf.
 */
internal fun mergeHomeGenres(
    recent: List<String>,
    popular: List<String>,
    limit: Int = HOME_TUNED_IN_LIMIT,
): List<String> {
    if (limit <= 0) return emptyList()
    val out = ArrayList<String>(limit)
    val seen = HashSet<String>(limit * 2)
    fun add(name: String) {
        if (out.size >= limit) return
        if (name.isBlank() || !seen.add(name)) return
        out.add(name)
    }
    for (name in recent) add(name)
    if (out.size < limit) {
        for (name in popular) add(name)
    }
    return out
}

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val api: SubsonicApi,
    private val trackDao: TrackDao,
    private val genreDao: GenreDao,
    private val genreMixDao: GenreMixDao,
    private val playlistDao: PlaylistDao,
    private val pendingChangeDao: PendingPlaylistChangeDao,
    private val syncWorker: PlaylistSyncWorker,
    private val playlistRepo: PlaylistRepository,
    private val metadataDao: CachedMetadataDao,
    private val metadataSyncWorker: MetadataSyncWorker,
    private val downloadManager: com.lucasdss.ftpmusic.app.data.cache.DownloadManager,
    private val storage: SecureStorage,
    private val playbackManager: PlaybackManager,
    private val offlineModeManager: com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager,
    private val favoriteRepository: com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository,
    private val radioFavoriteDao: com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao,
    private val dailyMixRepository: com.lucasdss.ftpmusic.app.data.repository.DailyMixRepository,
    private val userCoverLibrary: UserCoverLibrary,
    private val genreCoverRepository: GenreCoverRepository,
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = _state.asStateFlow()

    /** Optimistic overlays so Room Flow cannot clobber in-flight album/artist thumbs. */
    private val albumPending = FavoritePendingStore()
    private val artistPending = FavoritePendingStore()
    private val trackReactions = TrackListReactionCoordinator(favoriteRepository)
    private var trackReactionWatchJob: Job? = null
    private var artistsLoadJob: Job? = null
    private var albumsLoadJob: Job? = null

    private val albumToggleMutexes = ConcurrentHashMap<String, Mutex>()
    private val artistToggleMutexes = ConcurrentHashMap<String, Mutex>()

    private fun albumMutex(albumId: String): Mutex = albumToggleMutexes.getOrPut(albumId) { Mutex() }

    private fun artistMutex(artistId: String): Mutex = artistToggleMutexes.getOrPut(artistId) { Mutex() }

    val libraryShellUi: StateFlow<LibraryShellUi> = _state
        .map {
            LibraryShellUi(
                configWarning = it.configWarning,
                isLoading = it.isLoading,
                hasLoadedOnce = it.hasLoadedOnce,
            )
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryShellUi())

    val albumTabUi: StateFlow<AlbumTabUi> = _state
        .map {
            AlbumTabUi(
                albums = it.albums,
                albumSearchResults = it.albumSearchResults,
                isLoading = it.isLoading,
                hasLoadedOnce = it.hasLoadedOnce,
                likedAlbumIds = it.likedAlbumIds,
                dislikedAlbumIds = it.dislikedAlbumIds,
                configWarning = it.configWarning,
                downloadStatusByAlbumId = it.downloadStatusByAlbumId,
            )
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AlbumTabUi())

    val artistTabUi: StateFlow<ArtistTabUi> = _state
        .map {
            ArtistTabUi(
                artists = it.artists,
                artistSearchResults = it.artistSearchResults,
                isLoading = it.isLoading,
                hasLoadedOnce = it.hasLoadedOnce,
                likedArtistIds = it.likedArtistIds,
                dislikedArtistIds = it.dislikedArtistIds,
                configWarning = it.configWarning,
            )
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ArtistTabUi())

    private val authHelper = SubsonicAuthHelper()

    // Read credentials fresh per-call (Settings may change server at runtime)
    private fun username() = storage.get(SecureStorage.KEY_USERNAME) ?: ""
    private fun password() = storage.get(SecureStorage.KEY_PASSWORD) ?: ""
    fun isOffline(): Boolean = try {
        offlineModeManager.isOffline?.value == true
    } catch (_: Exception) {
        false
    }

    /** Simulate Offline or no OS INTERNET — playable Room browse (ADR 0051). */
    fun isLocalOnly(): Boolean = LocalOnlyPolicy.isLocalOnly(isOffline())

    /**
     * Refresh the loopback-config warning from the current server URL.
     * Called on Home resume (a stale dev proxy URL like 127.0.0.1:9999 must be
     * surfaced, and cleared again once the user fixes it in Settings).
     */
    fun refreshConfigWarning() {
        _state.value = _state.value.copy(
            configWarning = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.isLoopback(),
        )
    }
    private var albumOffset = 0
    private var isLoadingMore = false

    /** True while Albums tab uses alpha browse — disables [loadMoreAlbums]
     *  (newest-page append) so it cannot fight the alpha window. */
    @Volatile private var alphaCatalogComplete = false
    private var alphaAlbums: List<Album> = emptyList()
    private var lastAlphaSync: Long = 0

    /**
     * Albums-tab windowed alpha browse owns `_state.albums` (ADR-0107 hard-fix).
     * While true, [loadAlbums] must not publish a full-catalog dump into browse state.
     */
    @Volatile private var alphaBrowseActive = false

    /** Windowed alpha browse (Pass 6) — Compose holds pages, not full catalog. */
    private var alphaBrowseOffset = 0

    @Volatile private var alphaBrowseHasMore = true
    private var alphaBrowseGen = 0
    private val alphaBrowseMutex = Mutex()

    /** Single-flight Recently Added TTL path (init + first Home RESUMED). */
    private val homeRecentMutex = Mutex()

    /** Resume and pull-to-refresh both call [loadGenresInternal]; the later call waits. */
    private val genresLoadMutex = Mutex()

    /** Serializes Home mixCards publish against recipe cover patches. */
    private val mixCardsMutex = Mutex()

    /** True while Home owns an in-flight / pending first-login FULL sync. */
    @Volatile
    private var firstLoginSyncActive = false

    private var firstSyncObserveJob: Job? = null
    private var firstSyncDoneDismissJob: Job? = null

    init {
        if (username().isNotEmpty()) {
            loadArtists()
            loadAlbums()
            loadRandomAlbums()
            loadRecentlyPlayed()
            maybeStartFirstLibrarySync()
        }
        refreshHomePrefs()
        loadFavorites()
        observeFavorites()
        observeLocalOnly()
        observeHomeRecentRevision()
        observeMixRecipeCovers()
    }

    /**
     * Empty catalog after Connect/Splash → kick FULL sync on Home (ambient banner).
     * Cellular hard-local / warn gates mirror SyncingViewModel first-login policy.
     */
    private fun maybeStartFirstLibrarySync() {
        viewModelScope.launch(ioDispatcher) {
            val count = runCatching { metadataDao.albumCount() }.getOrDefault(0)
            if (count > 0) return@launch
            val currentStatus = runCatching { metadataSyncWorker.status.value }.getOrNull()
                ?: return@launch
            if (currentStatus.isRunning) {
                firstLoginSyncActive = true
                observeFirstSyncBanner()
                return@launch
            }
            when {
                NetworkPolicyState.isCellularHardLocal() -> {
                    _state.value = _state.value.copy(
                        firstSyncBanner = FirstSyncBannerState.PausedCellular(hardLocal = true),
                        showFirstSyncCellularDialog = false,
                    )
                }
                NetworkPolicyState.isCellularActive() -> {
                    _state.value = _state.value.copy(
                        firstSyncBanner = FirstSyncBannerState.PausedCellular(hardLocal = false),
                        showFirstSyncCellularDialog = true,
                    )
                }
                else -> startFirstLibrarySync(allowCellularOverride = false)
            }
        }
    }

    fun confirmFirstSyncCellular() {
        _state.value = _state.value.copy(showFirstSyncCellularDialog = false)
        startFirstLibrarySync(allowCellularOverride = true)
    }

    fun dismissFirstSyncCellular() {
        _state.value = _state.value.copy(
            showFirstSyncCellularDialog = false,
            firstSyncBanner = FirstSyncBannerState.PausedCellular(hardLocal = false),
        )
    }

    fun retryFirstSync() {
        when (val banner = _state.value.firstSyncBanner) {
            is FirstSyncBannerState.PausedCellular -> {
                if (banner.hardLocal) {
                    if (!NetworkPolicyState.isCellularHardLocal()) {
                        startFirstLibrarySync(allowCellularOverride = false)
                    }
                } else if (!NetworkPolicyState.isCellularActive()) {
                    // User switched to Wi‑Fi after dismiss — start without mobile-data dialog.
                    startFirstLibrarySync(allowCellularOverride = false)
                } else {
                    _state.value = _state.value.copy(showFirstSyncCellularDialog = true)
                }
            }
            FirstSyncBannerState.Error -> startFirstLibrarySync(allowCellularOverride = true)
            else -> startFirstLibrarySync(allowCellularOverride = true)
        }
    }

    private fun startFirstLibrarySync(allowCellularOverride: Boolean) {
        firstLoginSyncActive = true
        // Do not set isResyncing — that drives Home "Building your Daily Mixes…" copy.
        _state.value = _state.value.copy(
            firstSyncBanner = FirstSyncBannerState.Running(),
            showFirstSyncCellularDialog = false,
        )
        FirstLoginSyncNotifier.setActive(true)
        val job = metadataSyncWorker.syncNowAsync(
            mode = LibrarySyncMode.FULL,
            allowCellularOverride = allowCellularOverride,
            bypassCooldown = true,
        )
        val alreadyRunning = runCatching { metadataSyncWorker.status.value.isRunning }.getOrDefault(false)
        if (job == null && !alreadyRunning) {
            firstLoginSyncActive = false
            FirstLoginSyncNotifier.setActive(false)
            _state.value = _state.value.copy(
                firstSyncBanner = FirstSyncBannerState.Error,
            )
            return
        }
        observeFirstSyncBanner()
    }

    private fun observeFirstSyncBanner() {
        firstSyncObserveJob?.cancel()
        firstSyncObserveJob = viewModelScope.launch {
            // syncNowAsync bumps isRunning inside its coroutine — ignore stale
            // Idle/Error/Done from a prior run until this session actually starts.
            var armed = false
            metadataSyncWorker.status.collect { status ->
                if (!firstLoginSyncActive) return@collect
                if (!armed) {
                    // Arm only on isRunning — a cancelled prior run can leave phase="albums".
                    if (!status.isRunning) return@collect
                    armed = true
                }
                val mapped = status.toFirstSyncBanner(active = true)
                FirstLoginSyncNotifier.onStatus(status)
                when (mapped) {
                    is FirstSyncBannerState.Done -> {
                        firstLoginSyncActive = false
                        _state.value = _state.value.copy(firstSyncBanner = mapped)
                        FirstLoginSyncNotifier.onComplete(mapped)
                        scheduleFirstSyncBannerDismiss()
                        loadArtists()
                        loadAlbums()
                        loadRandomAlbums()
                        loadDailyMixes()
                    }
                    FirstSyncBannerState.Error -> {
                        firstLoginSyncActive = false
                        _state.value = _state.value.copy(
                            firstSyncBanner = FirstSyncBannerState.Error,
                        )
                        FirstLoginSyncNotifier.onError()
                    }
                    else -> {
                        _state.value = _state.value.copy(firstSyncBanner = mapped)
                    }
                }
            }
        }
    }

    private fun scheduleFirstSyncBannerDismiss() {
        firstSyncDoneDismissJob?.cancel()
        firstSyncDoneDismissJob = viewModelScope.launch {
            kotlinx.coroutines.delay(3_000)
            if (_state.value.firstSyncBanner is FirstSyncBannerState.Done) {
                _state.value = _state.value.copy(firstSyncBanner = FirstSyncBannerState.Hidden)
            }
        }
    }

    /**
     * Home RESUMED entry (ADR-0109 amend): refresh strips including Recently Added TTL.
     * Extracted for unit testability without Compose lifecycle harness.
     * Fire-and-forget — does not drive [LibraryState.isSoftRefreshing].
     */
    fun onHomeResume() {
        refreshRecentlyPlayed()
        loadGenres()
        loadDailyMixes()
        refreshHomePrefs()
        healEmptyLedger()
        loadPlaylists()
        loadRandomAlbums()
    }

    /**
     * User-driven soft Home refresh (ADR-0173): same work as [onHomeResume], with
     * [LibraryState.isSoftRefreshing] for Material PTR / tab re-tap. Never calls
     * [refreshAllMixes] / per-mix force regenerate.
     */
    fun softRefreshHome() {
        if (_state.value.isSoftRefreshing) return
        viewModelScope.launch {
            _state.value = _state.value.copy(isSoftRefreshing = true)
            try {
                refreshHomePrefs()
                coroutineScope {
                    launch { loadRecentlyPlayedInternal() }
                    launch { loadGenresInternal() }
                    launch { loadDailyMixesInternal() }
                    launch { healEmptyLedgerInternal() }
                    launch { loadPlaylistsInternal() }
                    launch { loadRecentlyAddedHome() }
                }
            } finally {
                _state.value = _state.value.copy(isSoftRefreshing = false)
            }
        }
    }

    /**
     * Sync warm writes prefs then bumps [MetadataSyncWorker.homeRecentRevision].
     * Repaint Room snapshot only when ordered ids actually change — same-id
     * self-bump from [loadRecentlyAddedHome] must not strip API `rating` stars.
     */
    private fun observeHomeRecentRevision() {
        viewModelScope.launch {
            metadataSyncWorker.homeRecentRevision.drop(1).collect {
                val ids = metadataSyncWorker.homeRecentIds()
                if (ids == _state.value.randomAlbums.map { album -> album.id }) return@collect
                paintHomeRecentFromSnapshot(ids)
            }
        }
    }

    /**
     * Airplane, Simulate Offline, or cellular [CellularMediaPolicy.LOCAL_ONLY]
     * → reload browse from playable Room (ADR 0051 / ADR-0105).
     * Wi-Fi/Ethernet and cellular policy are combine keys, so either change reloads browse.
     */
    private fun observeLocalOnly() {
        viewModelScope.launch {
            try {
                val offlineFlow = offlineModeManager.isOffline ?: return@launch
                var previous: Boolean? = null
                combine(
                    offlineFlow,
                    NetworkAvailabilityHolder.hasOsNetwork,
                    NetworkPolicyState.wifiOrEthernetFlow,
                    NetworkPolicyState.cellularMediaPolicyFlow,
                ) { offline, hasNet, onWifi, policy ->
                    LocalOnlyPolicy.isLocalOnly(
                        isOffline = offline,
                        hasOsNetwork = hasNet,
                        cellularHardLocal = hasNet &&
                            !onWifi &&
                            policy == CellularMediaPolicy.LOCAL_ONLY,
                    )
                }.distinctUntilChanged().collect { localOnly ->
                    val was = previous
                    previous = localOnly
                    if (was == null || was == localOnly) return@collect
                    // Drop in-flight Wi-Fi catalog fetches so a late API response
                    // cannot overwrite the hard-local Room reload (ADR-0105).
                    artistsLoadJob?.cancel()
                    albumsLoadJob?.cancel()
                    if (username().isNotEmpty()) {
                        loadArtists()
                        if (alphaBrowseActive) loadAlphaAlbums() else loadAlbums()
                    }
                    loadGenres()
                }
            } catch (_: Exception) {
                // Relaxed mocks / missing offline flow in unit tests
            }
        }
    }

    // ── v43: Home section visibility + favorites ─────────────────────────────

    /** Re-read the Home & Favorites toggles from storage (Settings may have
     *  changed them). Called on every Home resume so changes apply live. */
    fun refreshHomePrefs() {
        _state.value = _state.value.copy(
            showPlaylistsOnHome = storage.get(SecureStorage.KEY_HOME_SHOW_PLAYLISTS)?.toBooleanStrictOrNull() ?: true,
            showFavArtistsSection =
                storage.get(SecureStorage.KEY_HOME_SHOW_FAV_ARTISTS)?.toBooleanStrictOrNull() ?: true,
            showFavAlbumsSection = storage.get(SecureStorage.KEY_HOME_SHOW_FAV_ALBUMS)?.toBooleanStrictOrNull() ?: true,
            showFavRadioSection = storage.get(SecureStorage.KEY_HOME_SHOW_FAV_RADIO)?.toBooleanStrictOrNull() ?: true,
        )
    }

    /** Load starred albums/artists, bookmarked radio, and the like/dislike id
     *  sets used by the Library tabs and Home favorite rows. */
    fun loadFavorites() {
        viewModelScope.launch {
            try {
                applyFavoritesSnapshot(readFavoritesSnapshot())
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Never silent: a failing favorites load hides every Home
                // favorite section — surface it for diagnosis.
                android.util.Log.w("ftpmusic-home", "loadFavorites failed", e)
            }
        }
    }

    /** Reactive favorites: Room Flow observation so Home/Library update live.
     *  Home rows use first page only (preview); thumb id sets use uncapped IdsFlow. */
    fun observeFavorites() {
        viewModelScope.launch {
            try {
                val page = FavoritesPaging.PAGE_SIZE
                val lists = kotlinx.coroutines.flow.combine(
                    metadataDao.getStarredAlbumsFlow(page, 0),
                    metadataDao.getStarredArtistsFlow(page, 0),
                    radioFavoriteDao.getAllFlow(),
                ) { albums, artists, radio ->
                    Triple(albums, artists, radio)
                }
                val ids = kotlinx.coroutines.flow.combine(
                    metadataDao.getStarredAlbumIdsFlow(),
                    metadataDao.getStarredArtistIdsFlow(),
                    metadataDao.getDislikedAlbumIdsFlow(),
                    metadataDao.getDislikedArtistIdsFlow(),
                ) { likedAlbums, likedArtists, dislikedAlbums, dislikedArtists ->
                    FavoritesIdSets(
                        likedAlbums = likedAlbums.toSet(),
                        likedArtists = likedArtists.toSet(),
                        dislikedAlbums = dislikedAlbums.toSet(),
                        dislikedArtists = dislikedArtists.toSet(),
                    )
                }
                lists.combine(ids) { triple, idSets ->
                    FavoritesSnapshot(
                        albums = triple.first,
                        artists = triple.second,
                        radio = triple.third,
                        likedAlbumIds = idSets.likedAlbums,
                        likedArtistIds = idSets.likedArtists,
                        dislikedAlbums = idSets.dislikedAlbums,
                        dislikedArtists = idSets.dislikedArtists,
                    )
                }.collect { applyFavoritesSnapshot(it) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("ftpmusic-home", "observeFavorites stopped", e)
            }
        }
    }

    private data class FavoritesIdSets(
        val likedAlbums: Set<String>,
        val likedArtists: Set<String>,
        val dislikedAlbums: Set<String>,
        val dislikedArtists: Set<String>,
    )

    private data class FavoritesSnapshot(
        val albums: List<AlbumEntity>,
        val artists: List<ArtistEntity>,
        val radio: List<RadioFavoriteEntity>,
        val likedAlbumIds: Set<String>,
        val likedArtistIds: Set<String>,
        val dislikedAlbums: Set<String>,
        val dislikedArtists: Set<String>,
    )

    private suspend fun readFavoritesSnapshot(): FavoritesSnapshot {
        val page = FavoritesPaging.PAGE_SIZE
        return FavoritesSnapshot(
            albums = metadataDao.getStarredAlbums(page, 0),
            artists = metadataDao.getStarredArtists(page, 0),
            radio = radioFavoriteDao.getAll(),
            likedAlbumIds = metadataDao.getStarredAlbumIds().toSet(),
            likedArtistIds = metadataDao.getStarredArtistIds().toSet(),
            dislikedAlbums = metadataDao.getDislikedAlbumIds().toSet(),
            dislikedArtists = metadataDao.getDislikedArtistIds().toSet(),
        )
    }

    private fun applyFavoritesSnapshot(s: FavoritesSnapshot) {
        albumPending.reconcile(s.likedAlbumIds, s.dislikedAlbums)
        artistPending.reconcile(s.likedArtistIds, s.dislikedArtists)
        _state.value = _state.value.copy(
            starredAlbums = s.albums,
            starredArtists = s.artists,
            bookmarkedRadio = s.radio,
            likedAlbumIds = albumPending.mergeLiked(s.likedAlbumIds),
            dislikedAlbumIds = albumPending.mergeDisliked(s.dislikedAlbums),
            likedArtistIds = artistPending.mergeLiked(s.likedArtistIds),
            dislikedArtistIds = artistPending.mergeDisliked(s.dislikedArtists),
            bookmarkedStationIds = s.radio.map { it.stationId }.toSet(),
            hasLoadedOnce = true,
        )
    }

    /** Ensure the favorites ledger is populated even when no metadata sync has
     *  run since the ledger code shipped (network-free fix-up: INSERT OR IGNORE
     *  + metadata refresh from cached_albums/cached_artists). No-op when the
     *  ledger already covers the cached metadata. */
    fun healEmptyLedger() {
        viewModelScope.launch { healEmptyLedgerInternal() }
    }

    private suspend fun healEmptyLedgerInternal() {
        try {
            val cachedAlbums = metadataDao.albumCount()
            if (cachedAlbums > 0 && metadataDao.ledgerAlbumCount() < cachedAlbums) {
                metadataDao.syncAlbumLedger()
                android.util.Log.i(
                    "ftpmusic-home",
                    "Ledger healed: albums populated from $cachedAlbums cached albums",
                )
            }
            val cachedArtists = metadataDao.artistCount()
            if (cachedArtists > 0 && metadataDao.ledgerArtistCount() < cachedArtists) {
                metadataDao.syncArtistLedger()
                android.util.Log.i(
                    "ftpmusic-home",
                    "Ledger healed: artists populated from $cachedArtists cached artists",
                )
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("ftpmusic-home", "Ledger heal failed", e)
        }
    }

    // ── Album favorites (thumbs, like == server star) ───────────────────────

    fun toggleAlbumLike(albumId: String) {
        val liked = _state.value.likedAlbumIds.contains(albumId)
        val wasDisliked = _state.value.dislikedAlbumIds.contains(albumId)
        val removedRow = _state.value.starredAlbums.firstOrNull { it.id == albumId }
        albumPending.set(albumId, if (liked) FavoritePendingKind.Neutral else FavoritePendingKind.Liked)
        _state.value = _state.value.copy(
            likedAlbumIds = if (liked) _state.value.likedAlbumIds - albumId else _state.value.likedAlbumIds + albumId,
            dislikedAlbumIds = _state.value.dislikedAlbumIds - albumId,
            starredAlbums = if (liked) {
                _state.value.starredAlbums.filter { it.id != albumId }
            } else {
                _state.value.starredAlbums
            },
        )
        viewModelScope.launch {
            albumMutex(albumId).withLock {
                try {
                    if (liked) {
                        favoriteRepository.unlikeAlbum(albumId)
                    } else {
                        favoriteRepository.likeAlbum(albumId)
                    }
                } catch (e: Exception) {
                    android.util.Log.w("ftpmusic-home", "toggleAlbumLike failed — rolled back", e)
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
                        starredAlbums = if (liked && removedRow != null) {
                            (_state.value.starredAlbums + removedRow).distinctBy { it.id }
                        } else {
                            _state.value.starredAlbums
                        },
                    )
                }
            }
        }
    }

    fun toggleAlbumDislike(albumId: String) {
        val disliked = _state.value.dislikedAlbumIds.contains(albumId)
        val wasLiked = _state.value.likedAlbumIds.contains(albumId)
        val removedRow = _state.value.starredAlbums.firstOrNull { it.id == albumId }
        albumPending.set(albumId, if (disliked) FavoritePendingKind.Neutral else FavoritePendingKind.Disliked)
        _state.value = _state.value.copy(
            dislikedAlbumIds = if (disliked) {
                _state.value.dislikedAlbumIds - albumId
            } else {
                _state.value.dislikedAlbumIds + albumId
            },
            likedAlbumIds = _state.value.likedAlbumIds - albumId,
            starredAlbums = _state.value.starredAlbums.filter { it.id != albumId },
        )
        viewModelScope.launch {
            albumMutex(albumId).withLock {
                try {
                    if (disliked) {
                        favoriteRepository.clearDislikeAlbum(albumId)
                    } else {
                        favoriteRepository.dislikeAlbum(albumId)
                    }
                } catch (e: Exception) {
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
                        starredAlbums = if (wasLiked && removedRow != null) {
                            (_state.value.starredAlbums + removedRow).distinctBy { it.id }
                        } else {
                            _state.value.starredAlbums
                        },
                    )
                }
            }
        }
    }

    // ── Artist favorites (thumbs, like == server star) ──────────────────────

    fun toggleArtistLike(artistId: String) {
        val liked = _state.value.likedArtistIds.contains(artistId)
        val wasDisliked = _state.value.dislikedArtistIds.contains(artistId)
        val removedRow = _state.value.starredArtists.firstOrNull { it.id == artistId }
        artistPending.set(artistId, if (liked) FavoritePendingKind.Neutral else FavoritePendingKind.Liked)
        _state.value = _state.value.copy(
            likedArtistIds = if (liked) {
                _state.value.likedArtistIds - artistId
            } else {
                _state.value.likedArtistIds + artistId
            },
            dislikedArtistIds = _state.value.dislikedArtistIds - artistId,
            starredArtists = if (liked) {
                _state.value.starredArtists.filter { it.id != artistId }
            } else {
                _state.value.starredArtists
            },
        )
        viewModelScope.launch {
            artistMutex(artistId).withLock {
                try {
                    if (liked) {
                        favoriteRepository.unlikeArtist(artistId)
                    } else {
                        favoriteRepository.likeArtist(artistId)
                    }
                } catch (e: Exception) {
                    android.util.Log.w("ftpmusic-home", "toggleArtistLike failed — rolled back", e)
                    artistPending.clear(artistId)
                    _state.value = _state.value.copy(
                        likedArtistIds = if (liked) {
                            _state.value.likedArtistIds + artistId
                        } else {
                            _state.value.likedArtistIds - artistId
                        },
                        dislikedArtistIds = if (wasDisliked) {
                            _state.value.dislikedArtistIds + artistId
                        } else {
                            _state.value.dislikedArtistIds
                        },
                        starredArtists = if (liked && removedRow != null) {
                            (_state.value.starredArtists + removedRow).distinctBy { it.id }
                        } else {
                            _state.value.starredArtists
                        },
                    )
                }
            }
        }
    }

    fun toggleArtistDislike(artistId: String) {
        val disliked = _state.value.dislikedArtistIds.contains(artistId)
        val wasLiked = _state.value.likedArtistIds.contains(artistId)
        val removedRow = _state.value.starredArtists.firstOrNull { it.id == artistId }
        artistPending.set(artistId, if (disliked) FavoritePendingKind.Neutral else FavoritePendingKind.Disliked)
        _state.value = _state.value.copy(
            dislikedArtistIds = if (disliked) {
                _state.value.dislikedArtistIds - artistId
            } else {
                _state.value.dislikedArtistIds + artistId
            },
            likedArtistIds = _state.value.likedArtistIds - artistId,
            starredArtists = _state.value.starredArtists.filter { it.id != artistId },
        )
        viewModelScope.launch {
            artistMutex(artistId).withLock {
                try {
                    if (disliked) {
                        favoriteRepository.clearDislikeArtist(artistId)
                    } else {
                        favoriteRepository.dislikeArtist(artistId)
                    }
                } catch (e: Exception) {
                    android.util.Log.w("ftpmusic-home", "toggleArtistDislike failed — rolled back", e)
                    artistPending.clear(artistId)
                    _state.value = _state.value.copy(
                        dislikedArtistIds = if (disliked) {
                            _state.value.dislikedArtistIds + artistId
                        } else {
                            _state.value.dislikedArtistIds - artistId
                        },
                        likedArtistIds = if (wasLiked) {
                            _state.value.likedArtistIds + artistId
                        } else {
                            _state.value.likedArtistIds
                        },
                        starredArtists = if (wasLiked && removedRow != null) {
                            (_state.value.starredArtists + removedRow).distinctBy { it.id }
                        } else {
                            _state.value.starredArtists
                        },
                    )
                }
            }
        }
    }

    // ── Radio bookmarks (local-only) ────────────────────────────────────────

    fun toggleRadioBookmark(station: RadioStation) {
        val bookmarked = _state.value.bookmarkedStationIds.contains(station.id)
        val previous = _state.value
        _state.value = _state.value.copy(
            bookmarkedStationIds = if (bookmarked) {
                previous.bookmarkedStationIds - station.id
            } else {
                previous.bookmarkedStationIds + station.id
            },
        )
        viewModelScope.launch {
            try {
                if (bookmarked) {
                    favoriteRepository.unbookmarkRadio(station.id)
                } else {
                    favoriteRepository.bookmarkRadio(station.id, station.name, station.streamUrl, station.homePageUrl)
                }
                loadFavorites()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-home", "toggleRadioBookmark failed — rolled back", e)
                _state.value = previous
            }
        }
    }

    private var lastMontageSignature: String? = null

    /** Build the 4-cover montage map for Home's Playlists row. Falls back to
     *  the playlist's single coverArt; callers render an icon for empty.
     *  Skipped when the playlist id+count signature is unchanged (Home resume
     *  fires this on every visit). */
    fun loadPlaylistMontages() {
        viewModelScope.launch {
            try {
                val playlists = _state.value.playlists
                if (playlists.isEmpty()) return@launch
                val signature = playlists.joinToString(",") { "${it.id}:${it.trackCount}" }
                if (signature == lastMontageSignature) return@launch
                lastMontageSignature = signature
                val montages = mutableMapOf<String, List<String>>()
                val metaById = mutableMapOf<String, Pair<String?, String?>>()
                for (pl in playlists) {
                    val entries = playlistDao.getEntries(pl.id)
                    if (entries.isEmpty()) continue
                    val trackIds = entries.map { it.trackId }
                    val covers = metadataDao.getPlaylistMontageCovers(trackIds)
                    montages[pl.id] = covers.ifEmpty { listOfNotNull(pl.coverArt) }
                    val meta = metadataDao.getPlaylistPrimaryCoverMeta(trackIds)
                    if (meta != null) {
                        metaById[pl.id] = meta.artist to meta.album
                    }
                }
                val updatedPlaylists = if (metaById.isEmpty()) {
                    playlists
                } else {
                    playlists.map { pl ->
                        val meta = metaById[pl.id] ?: return@map pl
                        pl.copy(primaryArtist = meta.first, primaryAlbum = meta.second)
                    }
                }
                _state.value = _state.value.copy(
                    playlists = updatedPlaylists,
                    playlistMontages = montages,
                )
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }
    }

    fun refreshRecentlyPlayed() {
        loadRecentlyPlayed()
    }

    fun loadGenres() {
        viewModelScope.launch { loadGenresInternal() }
    }

    private suspend fun loadGenresInternal() {
        genresLoadMutex.withLock {
            try {
                val recentGenres = genreDao.getRecentlyPlayedGenres()
                val popularNames = genreDao.getAllByPopularity().map { it.name }
                val merged = mergeHomeGenres(recentGenres, popularNames)
                if (merged.isEmpty()) {
                    if (isLocalOnly()) {
                        _state.value = _state.value.copy(genres = emptyList())
                        return@withLock
                    }
                    syncGenres()
                    val synced = mergeHomeGenres(
                        genreDao.getRecentlyPlayedGenres(),
                        genreDao.getAllByPopularity().map { it.name },
                    )
                    _state.value = _state.value.copy(genres = synced)
                    if (synced.isNotEmpty()) refreshGenreCoversInternal()
                    return@withLock
                }
                _state.value = _state.value.copy(genres = merged)
                refreshGenreCoversInternal()
                // Hourly catalog refresh only when nothing has been played yet.
                // A played genre still pads from the local popularity table above.
                if (recentGenres.isEmpty() && !isLocalOnly()) maybeSyncGenres()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("ftpmusic-library", "loadGenres: ${e.message}")
            }
        }
    }

    fun loadDailyMixes() {
        // Home-resume hook: reflect a changed/fixed server URL in the banner.
        refreshConfigWarning()
        viewModelScope.launch { loadDailyMixesInternal() }
    }

    private suspend fun loadDailyMixesInternal() {
        refreshConfigWarning()
        try {
            // DM-16: never wipe sticky cards when albumCount is transiently 0.
            // Still allow generation to wait for catalog densify.
            val mixes = dailyMixRepository.getAll()
            var cards = readMixCards(mixes)
            val missingCards = cards.size < mixes.size
            val stale = dailyMixRepository.anyMixNeedsRegeneration()
            if (missingCards || stale) {
                // Lazy gen builds pending only (activate=false); sticky
                // active cards stay visible while new versions cook.
                if (maybeGenerateMixes(hadCards = cards.isNotEmpty())) {
                    cards = readMixCards(mixes)
                }
            }
            mixCardsMutex.withLock {
                // A cover write may land after the recipe snapshot above.
                // Overlay the latest recipe fields so an in-flight load cannot
                // republish a stale Home cover, name, or AUTO genre pack.
                val published = overlayRecipeShelfFields(cards, dailyMixRepository.getAll())
                _state.value = _state.value.copy(mixCards = published, hasLoadedOnce = true)
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            /* silent — generation failures log inside */
        }
    }

    private fun overlayRecipeShelfFields(
        cards: List<MixCard>,
        recipes: List<com.lucasdss.ftpmusic.app.data.repository.CustomMix>,
    ): List<MixCard> {
        if (cards.isEmpty() || recipes.isEmpty()) return cards
        val byId = recipes.associateBy { it.id }
        return cards.map { card ->
            val recipe = byId[card.id] ?: return@map card
            card.copy(
                name = recipe.name,
                recipeGenres = recipe.filters.genres,
                fixedCoverKind = recipe.fixedCoverKind,
                fixedCoverValue = recipe.fixedCoverValue,
            )
        }
    }

    /** Read Home cards from each recipe's **active** daily_mix pointer (DM-16). */
    private suspend fun readMixCards(mixes: List<com.lucasdss.ftpmusic.app.data.repository.CustomMix>): List<MixCard> {
        if (mixes.isEmpty()) return emptyList()
        val actives = genreMixDao.getActiveDailyMixesForRecipes(mixes.map { it.id })
            .associateBy { it.mixId }
        if (actives.isEmpty()) return emptyList()

        val counts = genreMixDao.getDailyMixTrackCounts(actives.values.map { it.id })
            .associate { it.mixId to it.trackCount }

        return mixes.mapNotNull { mix ->
            val existing = actives[mix.id] ?: return@mapNotNull null
            // Sticky: keep the card whenever an active pointer exists, even if
            // track count is transiently 0 (offline / mid-repair).
            val songCount = counts[existing.id] ?: 0
            val coverArts = genreMixDao.getDailyMixCovers(existing.id).mapNotNull { it.coverArtUrl }
            val meta = genreMixDao.getDailyMixPrimaryCoverMeta(existing.id)
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-dailymix",
                "sticky show mixId=${mix.id} activeV=${existing.version}",
            )
            MixCard(
                id = mix.id,
                name = mix.name,
                coverArts = coverArts,
                songCount = songCount,
                fixedCoverKind = mix.fixedCoverKind,
                fixedCoverValue = mix.fixedCoverValue,
                primaryArtist = meta?.artist,
                primaryAlbum = meta?.album,
                recipeGenres = mix.filters.genres,
                activeVersion = existing.version,
            )
        }
    }

    /**
     * Lazy Daily Mix generation on Home open (DM-16): builds missing/stale
     * versions as **pending** only — never activates — so sticky cards stay.
     * Empty-day suppress only when there were no cards yet (first-time).
     */
    private suspend fun maybeGenerateMixes(hadCards: Boolean): Boolean {
        val today = java.time.LocalDate.now().toString()
        if (!DailyMixGenerationCoordinator.tryBegin()) return false
        try {
            if (metadataSyncWorker.status.value.isRunning) return false
            if (!DailyMixGenerationCoordinator.shouldAttemptToday(today)) return false
            _state.value = _state.value.copy(isGeneratingMixes = true)
            val result = withContext(ioDispatcher) {
                dailyMixRepository.generateAllOutcome(today, manual = false, activate = false)
            }
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-dailymix",
                "maybeGenerateMixes date=$today produced=${result.produced} " +
                    "skippedFresh=${result.skippedFresh} emptyEligible=${result.emptyEligible}",
            )
            if (result.isEmptyOutcome && !hadCards) {
                DailyMixGenerationCoordinator.markEmptyAttempt(today)
            }
            return true
        } finally {
            _state.value = _state.value.copy(isGeneratingMixes = false)
            DailyMixGenerationCoordinator.finish()
        }
    }

    /** Refresh one mix (Home per-card action) — force build + activate. */
    fun refreshMix(mixId: Long) {
        viewModelScope.launch {
            _state.value = _state.value.copy(isGeneratingMixes = true)
            try {
                withContext(ioDispatcher) {
                    dailyMixRepository.generateOne(mixId, manual = true, activate = true)
                }
                loadDailyMixes()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            } finally {
                _state.value = _state.value.copy(isGeneratingMixes = false)
            }
        }
    }

    /** Refresh every visible mix (Home header button) — force build + activate. */
    fun refreshAllMixes() {
        viewModelScope.launch {
            _state.value = _state.value.copy(isGeneratingMixes = true)
            try {
                val today = java.time.LocalDate.now().toString()
                withContext(ioDispatcher) {
                    dailyMixRepository.generateAll(today, manual = true, activate = true)
                }
                loadDailyMixes()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            } finally {
                _state.value = _state.value.copy(isGeneratingMixes = false)
            }
        }
    }

    fun loadPlaylists() {
        viewModelScope.launch { loadPlaylistsInternal() }
    }

    private suspend fun loadPlaylistsInternal() {
        var cached: List<PlaylistEntity> = emptyList()
        try {
            cached = playlistDao.getAll()
            _state.value = _state.value.copy(
                playlists = cached.map { entity ->
                    // Per-row try: one badge failure must not wipe the whole list.
                    val syncBadge = try {
                        val pendingCount = pendingChangeDao.pendingCountForPlaylist(entity.id)
                        when {
                            entity.isConflicted -> PlaylistSyncBadge.CONFLICT
                            pendingCount > 0 -> PlaylistSyncBadge.PENDING
                            entity.lastSyncedAt != null -> PlaylistSyncBadge.SYNCED
                            else -> PlaylistSyncBadge.NONE
                        }
                    } catch (_: Exception) {
                        when {
                            entity.isConflicted -> PlaylistSyncBadge.CONFLICT
                            entity.lastSyncedAt != null -> PlaylistSyncBadge.SYNCED
                            else -> PlaylistSyncBadge.NONE
                        }
                    }
                    val downloadBadge = try {
                        resolvePlaylistDownloadBadge(entity.id)
                    } catch (_: Exception) {
                        PlaylistDownloadBadge.NONE
                    }
                    PlaylistView(
                        id = entity.id,
                        name = entity.name,
                        trackCount = entity.trackCount,
                        coverArt = entity.coverArt,
                        isSynced = syncBadge == PlaylistSyncBadge.SYNCED,
                        isDownloaded = downloadBadge == PlaylistDownloadBadge.FULL,
                        syncBadge = syncBadge,
                        downloadBadge = downloadBadge,
                        fixedCoverKind = entity.fixedCoverKind,
                        fixedCoverValue = entity.fixedCoverValue,
                    )
                },
                hasLoadedOnce = true,
            )
            // Server data is fetched for the import picker (loadServerPlaylists),
            // not shown here. Local DB is the authoritative playlist list.
            loadPlaylistMontages()
        } catch (_: Exception) {
            if (cached.isEmpty()) {
                _state.value = _state.value.copy(error = "Failed to load playlists")
            }
        }
    }

    /** Honest download badge: Full / Partial / None from track cache flags (no N+1 network). */
    private suspend fun resolvePlaylistDownloadBadge(playlistId: String): PlaylistDownloadBadge {
        val entries = playlistDao.getEntries(playlistId)
        if (entries.isEmpty()) return PlaylistDownloadBadge.NONE
        val trackIds = entries.map { it.trackId }
        val tracks = trackDao.getTracksByIds(trackIds)
        if (tracks.isEmpty()) return PlaylistDownloadBadge.NONE
        val downloaded = tracks.count { it.isDownloaded }
        // Denominator = entry count so missing TrackEntity rows never inflate FULL.
        return when {
            downloaded <= 0 -> PlaylistDownloadBadge.NONE
            tracks.size >= entries.size && downloaded >= entries.size -> PlaylistDownloadBadge.FULL
            else -> PlaylistDownloadBadge.PARTIAL
        }
    }

    private val _pickerPlaylists = MutableStateFlow<List<PlaylistView>>(emptyList())
    val pickerPlaylists: StateFlow<List<PlaylistView>> = _pickerPlaylists.asStateFlow()

    fun loadPickerPlaylists() {
        viewModelScope.launch {
            try {
                _pickerPlaylists.value = playlistDao.getAll().map {
                    PlaylistView(id = it.id, name = it.name, trackCount = it.trackCount, coverArt = it.coverArt)
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "loadPickerPlaylists failed: ${e.message}")
            }
        }
    }

    fun addAlbumTracksToPlaylist(albumId: String, playlistId: String) {
        viewModelScope.launch {
            try {
                val entities = trackDao.getTracksByAlbumIds(listOf(albumId))
                if (entities.isEmpty()) {
                    _playlistToast.value = "Could not add to playlist"
                    return@launch
                }
                val added = playlistRepo.addToPlaylist(playlistId, entities.map { it.id })
                _playlistToast.value = when {
                    added > 0 -> "Added to playlist"
                    else -> "Already in playlist"
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-home", "addAlbumTracksToPlaylist failed: ${e.message}")
                _playlistToast.value = "Could not add to playlist"
            }
        }
    }

    private val _playlistToast = MutableStateFlow<String?>(null)
    val playlistToast: StateFlow<String?> = _playlistToast.asStateFlow()

    fun clearPlaylistToast() {
        _playlistToast.value = null
    }

    fun renamePlaylistLocal(playlistId: String, newName: String) {
        val trimmed = newName.trim()
        if (playlistId.isBlank() || trimmed.isEmpty()) return
        viewModelScope.launch {
            try {
                val existing = playlistDao.getById(playlistId) ?: return@launch
                playlistDao.upsertAll(
                    listOf(existing.copy(name = trimmed, updatedAt = System.currentTimeMillis())),
                )
                pendingChangeDao.insert(
                    com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeEntity(
                        playlistId = playlistId,
                        changeType = "rename",
                        payload = "name=$trimmed",
                    ),
                )
                syncWorker.flushNow()
                loadPlaylists()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "renamePlaylistLocal failed: ${e.message}")
            }
        }
    }

    fun deletePlaylistFromLibrary(playlistId: String) {
        if (playlistId.isBlank()) return
        viewModelScope.launch {
            try {
                playlistRepo.onPlaylistDeleted(playlistId)
                playlistDao.clearEntries(playlistId)
                playlistDao.delete(playlistId)
                pendingChangeDao.insert(
                    com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeEntity(
                        playlistId = playlistId,
                        changeType = "delete",
                        payload = "",
                    ),
                )
                syncWorker.flushNow()
                loadPlaylists()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "deletePlaylistFromLibrary failed: ${e.message}")
            }
        }
    }

    fun syncPlaylistFromServer(playlistId: String) {
        if (playlistId.isBlank()) return
        viewModelScope.launch {
            try {
                playlistRepo.importPlaylist(playlistId)
                loadPlaylists()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "syncPlaylistFromServer failed: ${e.message}")
            }
        }
    }

    fun loadRadioStations() {
        if (isLocalOnly()) {
            _state.value = _state.value.copy(isAdmin = false)
            return
        }
        viewModelScope.launch {
            refreshAdminRoleInternal()
            reloadRadioStationsInternal()
        }
    }

    fun clearRadioMutationError() {
        if (_state.value.radioMutationError != null) {
            _state.value = _state.value.copy(radioMutationError = null)
        }
    }

    fun clearRadioMutationSuccess() {
        if (_state.value.radioMutationSuccess) {
            _state.value = _state.value.copy(radioMutationSuccess = false)
        }
    }

    /**
     * Admin-only: create a shared internet radio station on the Navidrome server,
     * then reload the list. Non-admins receive Subsonic error 50.
     */
    fun createRadioStation(name: String, streamUrl: String, homepageUrl: String? = null) {
        mutateRadio {
            val auth = authHelper.buildAuthParams(username(), password())
            val response = api.createInternetRadioStation(
                auth,
                streamUrl = streamUrl.trim(),
                name = name.trim(),
                homepageUrl = homepageUrl?.trim()?.takeIf { it.isNotEmpty() },
            )
            requireRadioOk(response)
        }
    }

    /**
     * Admin-only: update an existing shared station, then reload the list.
     */
    fun updateRadioStation(id: String, name: String, streamUrl: String, homepageUrl: String? = null) {
        mutateRadio {
            val auth = authHelper.buildAuthParams(username(), password())
            val response = api.updateInternetRadioStation(
                auth,
                id = id,
                streamUrl = streamUrl.trim(),
                name = name.trim(),
                homepageUrl = homepageUrl?.trim()?.takeIf { it.isNotEmpty() },
            )
            requireRadioOk(response)
        }
    }

    /**
     * Admin-only: delete a shared station from the server, drop any local
     * bookmark for that id, then reload the list.
     */
    fun deleteRadioStation(id: String) {
        mutateRadio {
            val auth = authHelper.buildAuthParams(username(), password())
            val response = api.deleteInternetRadioStation(auth, id)
            requireRadioOk(response)
            try {
                favoriteRepository.unbookmarkRadio(id)
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "orphan bookmark cleanup failed: ${e.message}")
            }
        }
    }

    private fun mutateRadio(block: suspend () -> Unit) {
        if (isLocalOnly()) {
            _state.value = _state.value.copy(
                radioMutationError = "Connect to the server to manage radio stations",
            )
            return
        }
        viewModelScope.launch {
            _state.value = _state.value.copy(
                isMutatingRadio = true,
                radioMutationError = null,
                radioMutationSuccess = false,
            )
            try {
                block()
                reloadRadioStationsInternal()
                loadFavorites()
                _state.value = _state.value.copy(
                    isMutatingRadio = false,
                    radioMutationSuccess = true,
                )
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "radio mutation failed: ${e.message}")
                _state.value = _state.value.copy(
                    isMutatingRadio = false,
                    radioMutationError = e.message ?: "Failed to update radio station",
                )
            }
        }
    }

    private fun requireRadioOk(response: Map<String, Any>) {
        if (authHelper.checkResponseStatus(response)) return
        val code = authHelper.getResponseErrorCode(response)
        val message = when (code) {
            50 -> "Admin privileges required to manage radio stations"
            else -> authHelper.getResponseError(response)
        }
        throw IllegalStateException(message)
    }

    private suspend fun refreshAdminRoleInternal() {
        try {
            val authParams = authHelper.buildAuthParams(username(), password())
            val response = api.getUser(authParams)
            if (!authHelper.checkResponseStatus(response)) {
                _state.value = _state.value.copy(isAdmin = false)
                return
            }
            val sr = response["subsonic-response"] as? Map<*, *>
            val user = sr?.get("user") as? Map<*, *>
            _state.value = _state.value.copy(isAdmin = parseAdminRole(user?.get("adminRole")))
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-library", "refreshAdminRole: ${e.message}")
            _state.value = _state.value.copy(isAdmin = false)
        }
    }

    private suspend fun reloadRadioStationsInternal() {
        try {
            val authParams = authHelper.buildAuthParams(username(), password())
            val response = api.getInternetRadioStations(authParams)
            val sr = response["subsonic-response"] as? Map<*, *>
            val radioData = sr?.get("internetRadioStations") as? Map<*, *>
            val raw = radioData?.get("internetRadioStation")
            val stations: List<*> = when (raw) {
                is List<*> -> raw
                is Map<*, *> -> listOf(raw)
                else -> emptyList<Any>()
            }
            val parsed = stations.mapNotNull { s ->
                val m = s as? Map<*, *> ?: return@mapNotNull null
                RadioStation(
                    id = m["id"] as? String ?: (m["streamUrl"] as? String ?: ""),
                    name = m["name"] as? String ?: "Unknown Station",
                    streamUrl = m["streamUrl"] as? String ?: "",
                    homePageUrl = (m["homePageUrl"] as? String) ?: (m["homepageUrl"] as? String),
                )
            }
            _state.value = _state.value.copy(radioStations = parsed)
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-library", "loadRadioStations: ${e.message}")
            // Radio stations are optional — silently ignore failures
        }
    }

    fun createPlaylist(name: String) {
        viewModelScope.launch {
            _state.value =
                _state.value.copy(isCreatingPlaylist = true, createPlaylistError = null, playlistCreated = false)
            try {
                // Repo awaits flush and returns remapped server id when available.
                val resolvedId = playlistRepo.createPlaylist(name)
                val playListView = PlaylistView(id = resolvedId, name = name, trackCount = 0)
                val current = _state.value.playlists.toMutableList()
                current.add(0, playListView)
                _state.value = _state.value.copy(
                    playlists = current,
                    isCreatingPlaylist = false,
                    playlistCreated = true,
                    createdPlaylist = playListView,
                )
                loadPlaylists()
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    isCreatingPlaylist = false,
                    createPlaylistError = e.message ?: "Failed to create playlist",
                )
            }
        }
    }

    fun clearCreatePlaylistError() {
        if (_state.value.createPlaylistError != null) {
            _state.value = _state.value.copy(createPlaylistError = null)
        }
    }

    /** Reset the post-creation flow (dismissed sheet or Done). */
    fun clearCreatedPlaylist() {
        if (_state.value.playlistCreated || _state.value.createdPlaylist != null) {
            _state.value = _state.value.copy(playlistCreated = false, createdPlaylist = null)
        }
    }

    /**
     * Add tracks to a freshly created playlist from the "Add Songs" picker.
     * Local-first via PlaylistRepository (dedup + pending `add_tracks` + flush),
     * then reloads the list so the track count reflects the add.
     */
    fun addTracksToNewPlaylist(playlistId: String, trackIds: List<String>) {
        if (playlistId.isBlank() || trackIds.isEmpty()) return
        viewModelScope.launch {
            try {
                // The create flush replaces the temp id with the server-assigned
                // id; add against the playlist's CURRENT id so tracks are not
                // orphaned under a dead temp id. Never match by name (duplicate
                // titles could target the wrong playlist).
                val currentId = resolveCurrentPlaylistId(playlistId)
                if (currentId == null) {
                    _playlistToast.value = "Could not find playlist"
                    return@launch
                }
                val distinctIds = trackIds.distinct()
                val added = playlistRepo.addToPlaylist(currentId, distinctIds)
                _playlistToast.value = when {
                    added > 0 -> "Added $added song${if (added == 1) "" else "s"}"
                    else -> "Already in playlist"
                }
                // Mirror PlaylistDetailViewModel: auto-download when enabled
                val autoDownload =
                    storage.get(SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS)?.toBooleanStrictOrNull() ?: true
                if (autoDownload && added > 0) {
                    val base = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
                    val quality = com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.fromKey(
                        storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY),
                    )
                    distinctIds.forEach { tid ->
                        try {
                            downloadManager.requestDownload(
                                tid,
                                authHelper.buildStreamUrl(base, tid, username(), password(), maxBitRate = quality.maxBitRate),
                                quality,
                            )
                        } catch (e: Exception) {
                            android.util.Log.w("ftpmusic-library", "autoDownload enqueue failed $tid: ${e.message}")
                            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                                "ftpmusic-library",
                                "autoDownload failed trackId=$tid",
                                e,
                            )
                        }
                    }
                }
                loadPlaylists()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "addTracksToNewPlaylist failed: ${e.message}")
                _playlistToast.value = "Could not add to playlist"
            }
        }
    }

    /**
     * Resolve the playlist's current id. The create flush deletes the temp id
     * and re-inserts the playlist under the server id; resolve only via the
     * persisted row or the worker's process-scoped temp→server alias map.
     * Never match by playlist name: duplicate names would target the wrong list.
     */
    private suspend fun resolveCurrentPlaylistId(requestedId: String): String? {
        val all = playlistDao.getAll()
        if (all.any { it.id == requestedId }) return requestedId
        val alias = try {
            playlistRepo.resolvePlaylistId(requestedId)
        } catch (_: Exception) {
            null
        }
        return alias ?: all.firstOrNull { it.id == requestedId }?.id
    }

    /**
     * Remove a playlist from this device only — the server copy is kept.
     * Mirrors PlaylistDetailViewModel.removeLocally: pure local delete
     * (entries + playlist row), no pending-change cancellation, no server
     * call. Unflushed pending changes for the playlist are retained and still
     * flush to the server copy; a local-only (never-synced) playlist is
     * permanently gone.
     */
    fun removePlaylistLocally(playlistId: String) {
        if (playlistId.isBlank()) return
        viewModelScope.launch {
            try {
                // Mirror PlaylistDetailViewModel.removeLocally: wipe pinned LOCAL
                // cover files before the DB row goes away.
                playlistRepo.onPlaylistDeleted(playlistId)
                // An unsynced local playlist ("new-*") must not resurrect from a
                // pending create on the next worker flush. Synced playlists keep
                // pending edits (they still target the server copy).
                if (playlistId.startsWith("new-")) {
                    pendingChangeDao.deletePendingForPlaylist(playlistId)
                }
                playlistDao.clearEntries(playlistId)
                playlistDao.delete(playlistId)
                // Drop the stale post-create reference if this was the new playlist
                if (_state.value.createdPlaylist?.id == playlistId) {
                    _state.value = _state.value.copy(playlistCreated = false, createdPlaylist = null)
                }
                loadPlaylists()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "removePlaylistLocally failed: ${e.message}")
            }
        }
    }

    /** Search the local track catalog for the Add Songs picker. */
    suspend fun searchPickerTracks(query: String): List<TrackEntity> =
        trackDao.searchAllTracks(SearchQueryNormalizer.escapeLike(query))

    /** Recently played tracks shown as Add Songs picker suggestions. */
    suspend fun pickerSuggestions(): List<TrackEntity> = trackDao.getRecentlyPlayed(limit = 50)

    private val _serverPlaylistPickerState =
        MutableStateFlow<ServerPlaylistPickerState>(ServerPlaylistPickerState.Idle)
    val serverPlaylistPickerState: StateFlow<ServerPlaylistPickerState> =
        _serverPlaylistPickerState.asStateFlow()
    private var serverPlaylistLoadJob: Job? = null

    fun loadServerPlaylists() {
        serverPlaylistLoadJob?.cancel()
        serverPlaylistLoadJob = viewModelScope.launch {
            _serverPlaylistPickerState.value = ServerPlaylistPickerState.Loading
            try {
                val list = playlistRepo.loadServerPlaylists()
                _serverPlaylistPickerState.value = ServerPlaylistPickerState.Ready(list)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "loadServerPlaylists failed: ${e.message}")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-playlist",
                    "loadServerPlaylists failed",
                    e,
                )
                _serverPlaylistPickerState.value = ServerPlaylistPickerState.Failed(
                    "Couldn't load playlists from server",
                )
            }
        }
    }

    fun importPlaylist(playlistId: String) {
        viewModelScope.launch {
            try {
                playlistRepo.importPlaylist(playlistId)
                loadPlaylists()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "importPlaylist failed: ${e.message}")
            }
        }
    }

    private val _externalImport = MutableStateFlow<ExternalImportUi?>(null)
    val externalImport: StateFlow<ExternalImportUi?> = _externalImport.asStateFlow()

    /** Parse CSV/text/M3U and open the confirm sheet (ADR-0171). */
    fun prepareExternalImport(
        text: String,
        fileName: String? = null,
        defaultName: String = "Imported playlist",
    ) {
        val parsed = PlaylistImportParsers.parse(text, fileName = fileName)
        if (parsed.rows.isEmpty()) {
            _externalImport.value = ExternalImportUi(
                draftName = defaultName,
                rows = emptyList(),
                truncated = parsed.truncated,
                skippedBlank = parsed.skippedBlank,
                error = "No tracks found in that file or paste",
            )
            return
        }
        val nameFromFile = fileName
            ?.substringAfterLast('/')
            ?.substringBeforeLast('.')
            ?.takeIf { it.isNotBlank() && !it.equals("playlist", ignoreCase = true) }
        _externalImport.value = ExternalImportUi(
            draftName = nameFromFile ?: defaultName,
            rows = parsed.rows,
            truncated = parsed.truncated,
            skippedBlank = parsed.skippedBlank,
        )
    }

    fun updateExternalImportName(name: String) {
        val cur = _externalImport.value ?: return
        _externalImport.value = cur.copy(draftName = name)
    }

    fun clearExternalImport() {
        _externalImport.value = null
    }

    fun confirmExternalImport() {
        val cur = _externalImport.value ?: return
        if (cur.rows.isEmpty() || cur.isImporting) return
        viewModelScope.launch {
            _externalImport.value = cur.copy(isImporting = true, error = null)
            try {
                val result = playlistRepo.importExternal(
                    name = cur.draftName,
                    rows = cur.rows,
                    truncated = cur.truncated,
                    skippedBlank = cur.skippedBlank,
                )
                _externalImport.value = cur.copy(isImporting = false, result = result)
                loadPlaylists()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "confirmExternalImport failed: ${e.message}")
                _externalImport.value = cur.copy(
                    isImporting = false,
                    error = e.message ?: "Import failed",
                )
            }
        }
    }

    private var lastGenreSyncMs: Long = 0L
    private var lastGenreHash: String = ""

    init {
        // Restore genre sync state across process death
        storage.get("genre_sync_ms")?.toLongOrNull()?.let { lastGenreSyncMs = it }
        storage.get("genre_sync_hash")?.let { lastGenreHash = it }
    }

    private fun maybeSyncGenres() {
        val now = System.currentTimeMillis()
        if (now - lastGenreSyncMs < 3_600_000) return // 1 hour throttle
        viewModelScope.launch {
            try {
                syncGenres()
                lastGenreSyncMs = System.currentTimeMillis()
                storage.put("genre_sync_ms", lastGenreSyncMs.toString())
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }
    }

    private suspend fun syncGenres() {
        try {
            val authParams = authHelper.buildAuthParams(username(), password())
            val response = api.getGenres(authParams)
            val sr = response["subsonic-response"] as? Map<*, *>
            val genresData = sr?.get("genres") as? Map<*, *>
            val genreList = genresData?.get("genre") as? List<*>
            val genres = genreList?.mapNotNull { g ->
                val m = g as? Map<*, *> ?: return@mapNotNull null
                val name = m["value"] as? String ?: (m["name"] as? String) ?: return@mapNotNull null
                GenreEntity(
                    name = name,
                    songCount = (m["songCount"] as? Number)?.toInt() ?: 0,
                    albumCount = (m["albumCount"] as? Number)?.toInt() ?: 0,
                )
            } ?: return
            val hash = genres.joinToString("|") { "${it.name}:${it.songCount}:${it.albumCount}" }.hashCode().toString()
            if (hash == lastGenreHash) return
            genreDao.upsertAll(genres)
            lastGenreHash = hash
            storage.put("genre_sync_hash", hash)
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-library", "syncGenres: ${e.message}")
        }
    }

    /**
     * Force-resync all library data from server. Fetches all 6 scopes:
     * albums, artists, playlists, genres, recently added, recently played.
     * Awaits completion of all scopes before marking sync as done.
     */
    fun resyncAll() {
        viewModelScope.launch {
            if (_state.value.isResyncing) return@launch
            _state.value = _state.value.copy(isResyncing = true)
            try {
                // Start metadata cache refresh first — it uses its own CAS guard
                // and won't double-fire if another sync is already running.
                metadataSyncWorker.syncNow()
                // Launch library API refreshes in parallel (these run alongside
                // the metadata worker's own API calls if the CAS passed above).
                val jobs = listOf(
                    launch { loadArtistsInternal() },
                    launch { loadAlbumsInternal() },
                    launch { loadRandomAlbumsInternal() },
                    launch { loadGenresInternal() },
                    launch { loadRecentlyPlayedInternal() },
                )
                jobs.joinAll()
                android.util.Log.d("ftpmusic-library", "Force resync completed — all scopes done")
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "resyncAll: ${e.message}")
            } finally {
                _state.value = _state.value.copy(isResyncing = false)
            }
        }
    }

    /**
     * Persist API-visible artists into [cached_artists] without wiping enrichment.
     * Like/dislike ensure ledger rows via SELECT FROM cached_artists — Library
     * can paint getArtists ahead of MetadataSyncWorker, so missing cache rows
     * made thumbs no-op for some artists.
     */
    private suspend fun ensureCachedArtistsForLikes(artists: List<Artist>) {
        if (artists.isEmpty()) return
        try {
            metadataDao.insertArtistsIgnore(
                artists.map {
                    CachedArtistEntity(
                        id = it.id,
                        name = it.name,
                        coverArt = it.coverArt,
                        albumCount = it.albumCount,
                    )
                },
            )
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-library", "ensureCachedArtistsForLikes: ${e.message}")
        }
    }

    /**
     * Persist API-visible albums into [cached_albums] without wiping enrichment.
     * Same Class-A gap as artists: Library can paint getAlbumList2 ahead of sync.
     */
    private suspend fun ensureCachedAlbumsForLikes(albums: List<Album>) {
        if (albums.isEmpty()) return
        try {
            metadataDao.insertAlbumsIgnore(
                albums.map {
                    CachedAlbumEntity(
                        id = it.id,
                        name = it.name,
                        artist = it.artist,
                        artistId = it.artistId,
                        year = it.year,
                        coverArt = it.coverArt,
                        songCount = it.songCount,
                        duration = it.duration,
                        genre = it.genre,
                    )
                },
            )
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-library", "ensureCachedAlbumsForLikes: ${e.message}")
        }
    }

    // Internal versions that don't set isLoading (used by resyncAll to avoid flag conflicts)
    private suspend fun loadArtistsInternal() {
        try {
            val auth = authHelper.buildAuthParams(username(), password())
            val response = api.getArtists(auth)
            val sr = response["subsonic-response"] as? Map<*, *>
            val artistsData = sr?.get("artists") as? Map<*, *>
            val artistList = artistsData?.get("index") as? List<*>
            val artists = artistList?.flatMap { idx ->
                val m = idx as? Map<*, *> ?: return@flatMap emptyList<Artist>()
                (m["artist"] as? List<*>)?.mapNotNull { a ->
                    val am = a as? Map<*, *> ?: return@mapNotNull null
                    Artist(
                        id = am["id"] as? String ?: return@mapNotNull null,
                        name = am["name"] as? String ?: return@mapNotNull null,
                        albumCount = (am["albumCount"] as? Number)?.toInt(),
                        coverArt = am["coverArt"] as? String,
                    )
                } ?: emptyList()
            } ?: emptyList()
            ensureCachedArtistsForLikes(artists)
            _state.value = _state.value.copy(artists = artists)
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-library", "loadArtists: ${e.message}")
        }
    }

    private suspend fun loadAlbumsInternal() {
        try {
            val auth = authHelper.buildAuthParams(username(), password())
            val response = api.getAlbumList2("newest", 50, 0, auth)
            val sr = response["subsonic-response"] as? Map<*, *>
            val albumList = sr?.get("albumList2") as? Map<*, *>
            val albums = (albumList?.get("album") as? List<*>)?.mapNotNull { a ->
                val m = a as? Map<*, *> ?: return@mapNotNull null
                Album(
                    id = m["id"] as? String ?: return@mapNotNull null,
                    name = m["name"] as? String ?: return@mapNotNull null,
                    artist = m["artist"] as? String,
                    year = (m["year"] as? Number)?.toInt(),
                    coverArt = m["coverArt"] as? String,
                    rating = (m["userRating"] as? Number)?.toInt(),
                )
            } ?: emptyList()
            ensureCachedAlbumsForLikes(albums)
            _state.value = _state.value.copy(albums = albums)
            refreshAlbumDownloadStatuses(albums.map { it.id })
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-library", "loadAlbums: ${e.message}")
        }
    }

    private suspend fun loadRandomAlbumsInternal() {
        // ADR-0109: same path as public loadRandomAlbums (Room-first + TTL).
        loadRecentlyAddedHome()
    }

    fun loadArtists() {
        artistsLoadJob?.cancel()
        artistsLoadJob = viewModelScope.launch {
            try {
                // Load cached artists first — filter to offline-only when offline.
                // The Room read is bounded: a startup DB write storm must never
                // strand isLoading=true forever (Home eternal spinner).
                val cached = if (isLocalOnly()) {
                    metadataDao.getOfflineArtists()
                } else {
                    kotlinx.coroutines.withTimeoutOrNull(30_000) { metadataDao.getAllArtists() }
                        ?: emptyList()
                }
                if (cached.isNotEmpty()) {
                    _state.value = _state.value.copy(
                        artists = cached.map {
                            Artist(id = it.id, name = it.name, coverArt = it.coverArt, albumCount = it.albumCount)
                        },
                        hasLoadedOnce = true,
                    )
                } else {
                    _state.value = _state.value.copy(isLoading = true)
                }
                // Background refresh from API — skip when offline
                if (isLocalOnly()) {
                    _state.value = _state.value.copy(isLoading = false)
                    return@launch
                }
                val auth = authHelper.buildAuthParams(username(), password())
                // Hard cap on the API fetch: the full-screen loading spinner must
                // never stick beyond this window even if a socket hangs.
                val response = withTimeoutOrNull(30_000) { api.getArtists(auth) }
                    ?: throw java.net.SocketTimeoutException("Server took too long to respond")
                // Policy may have flipped to hard-local while the socket was open —
                // drop the network list; observeLocalOnly owns the Room reload.
                if (isLocalOnly()) {
                    _state.value = _state.value.copy(isLoading = false)
                    return@launch
                }
                val sr = response["subsonic-response"] as? Map<*, *>
                val artistsData = sr?.get("artists") as? Map<*, *>
                val indices = artistsData?.get("index") as? List<*> ?: emptyList<Any>()
                val artists = indices.flatMap { index ->
                    ((index as? Map<*, *>)?.get("artist") as? List<*>)?.mapNotNull { a ->
                        val m = a as? Map<*, *> ?: return@mapNotNull null
                        Artist(
                            id = m["id"] as? String ?: return@mapNotNull null,
                            name = m["name"] as? String ?: return@mapNotNull null,
                            coverArt = m["coverArt"] as? String,
                            albumCount = (m["albumCount"] as? Number)?.toInt(),
                        )
                    } ?: emptyList()
                }
                // Overlay albumCount from cached data — updateArtistAlbumCounts() has
                // already recomputed it from cached_albums, which is the source of
                // truth. The getArtists API count (all appearances incl. compilations)
                // would otherwise diverge from the albums actually shown.
                val cachedCounts = cached.associate { it.id to it.albumCount }
                // Fill any API-visible artists missing from cached_artists so
                // like/dislike ledger ensure (INSERT…SELECT FROM cached_artists)
                // cannot silently no-op for a subset of the list.
                ensureCachedArtistsForLikes(artists)
                if (isLocalOnly()) {
                    _state.value = _state.value.copy(isLoading = false)
                    return@launch
                }
                _state.value = _state.value.copy(
                    artists = artists.map { a -> a.copy(albumCount = cachedCounts[a.id] ?: a.albumCount) },
                    isLoading = false,
                    hasLoadedOnce = true,
                )
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.value = _state.value.copy(error = e.message, isLoading = false)
            } finally {
                // Never leave the loading spinner stuck, whatever stalled.
                _state.value = _state.value.copy(isLoading = false)
            }
        }
    }

    fun loadAlbums() {
        albumsLoadJob?.cancel()
        albumsLoadJob = viewModelScope.launch {
            // Alpha window owns Albums-tab browse — never dump full catalog into state.
            if (alphaBrowseActive) {
                _state.value = _state.value.copy(isLoading = false, hasLoadedOnce = true)
                return@launch
            }
            albumOffset = 0
            alphaCatalogComplete = false
            _state.value = _state.value.copy(isLoading = true)
            try {
                // Load from local cache — filter to offline-only when offline.
                // The Room read is bounded: a startup DB write storm must never
                // strand isLoading=true forever (Home eternal spinner).
                val cached = if (isLocalOnly()) {
                    metadataDao.getOfflineAlbums()
                } else {
                    kotlinx.coroutines.withTimeoutOrNull(30_000) { metadataDao.getAllAlbums() }
                        ?: emptyList()
                }
                if (cached.isNotEmpty()) {
                    _state.value = _state.value.copy(
                        albums = cached.map {
                            Album(
                                id = it.id, name = it.name, artist = it.artist, artistId = it.artistId,
                                year = it.year, coverArt = it.coverArt, songCount = it.songCount,
                                duration = it.duration, genre = it.genre,
                            )
                        },
                        hasLoadedOnce = true,
                    )
                }
                // Then fetch newest 50 from API for freshness
                if (isLocalOnly()) {
                    _state.value = _state.value.copy(isLoading = false)
                    return@launch
                }
                val auth = authHelper.buildAuthParams(username(), password())
                // Hard cap: the full-screen loading spinner must never stick
                // beyond this window even if a socket hangs.
                val response = withTimeoutOrNull(30_000) { api.getAlbumList2("newest", 50, albumOffset, auth) }
                    ?: throw java.net.SocketTimeoutException("Server took too long to respond")
                if (isLocalOnly()) {
                    _state.value = _state.value.copy(isLoading = false)
                    return@launch
                }
                val sr = response["subsonic-response"] as? Map<*, *>
                val albumList = sr?.get("albumList2") as? Map<*, *>
                val apiAlbums = (albumList?.get("album") as? List<*>)?.mapNotNull { a ->
                    val m = a as? Map<*, *> ?: return@mapNotNull null
                    Album(
                        id = m["id"] as? String ?: return@mapNotNull null,
                        name = m["name"] as? String ?: return@mapNotNull null,
                        artist = m["artist"] as? String,
                        year = (m["year"] as? Number)?.toInt(),
                        coverArt = m["coverArt"] as? String,
                        rating = (m["userRating"] as? Number)?.toInt(),
                    )
                } ?: emptyList()
                // Re-check: alpha may have taken ownership while we were on the network.
                if (alphaBrowseActive) {
                    _state.value = _state.value.copy(isLoading = false, hasLoadedOnce = true)
                    ensureCachedAlbumsForLikes(apiAlbums)
                    return@launch
                }
                if (isLocalOnly()) {
                    _state.value = _state.value.copy(isLoading = false)
                    return@launch
                }
                // Merge: cached albums + API newest (deduplicated by ID, cache takes precedence)
                val cachedIds = cached.map { it.id }.toSet()
                val merged = cached.map {
                    Album(
                        id = it.id, name = it.name, artist = it.artist, artistId = it.artistId,
                        year = it.year, coverArt = it.coverArt, songCount = it.songCount,
                        duration = it.duration, genre = it.genre,
                    )
                } + apiAlbums.filter { it.id !in cachedIds }
                ensureCachedAlbumsForLikes(apiAlbums.filter { it.id !in cachedIds })
                _state.value = _state.value.copy(albums = merged, isLoading = false, hasLoadedOnce = true)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.value = _state.value.copy(error = e.message, isLoading = false)
            } finally {
                // Never leave the loading spinner stuck, whatever stalled.
                _state.value = _state.value.copy(isLoading = false)
            }
        }
    }

    fun loadRandomAlbums() {
        viewModelScope.launch { loadRecentlyAddedHome() }
    }

    /**
     * Home Recently Added (ADR-0109): paint Room snapshot first; refresh from
     * server when TTL stale; kick DELTA when ordered ids change.
     */
    private suspend fun loadRecentlyAddedHome() {
        // Skip duplicate in-flight (init + first RESUMED race).
        if (!homeRecentMutex.tryLock()) return
        try {
            val previousIds = metadataSyncWorker.homeRecentIds()
            // Skip same-id Room repaint — snapshot omits userRating and would wipe
            // API-painted stars on fresh-TTL resume (ADR-0109 / release fix).
            val currentIds = _state.value.randomAlbums.map { it.id }
            if (previousIds.isEmpty() || previousIds != currentIds) {
                paintHomeRecentFromSnapshot(previousIds)
            }

            if (isLocalOnly()) {
                if (_state.value.randomAlbums.isEmpty()) {
                    paintHomeRecentOfflineFallback()
                }
                return
            }

            val syncHours = storage.get(SecureStorage.KEY_SYNC_INTERVAL_HOURS)
                ?.toIntOrNull()?.coerceIn(1, 24) ?: 12
            val ttlMin = HomeRecentCache.clampTtlMinutes(
                storage.get(SecureStorage.KEY_HOME_RECENT_TTL_MINUTES)
                    ?.toIntOrNull() ?: HomeRecentCache.DEFAULT_TTL_MINUTES,
                syncHours,
            )
            val fetchedAt = metadataSyncWorker.homeRecentFetchedMs()
            val stale = previousIds.isEmpty() ||
                HomeRecentCache.isStale(fetchedAt, ttlMin)
            if (!stale) return

            val auth = authHelper.buildAuthParams(username(), password())
            val response = withTimeoutOrNull(30_000) {
                api.getAlbumList2("newest", HomeRecentCache.HOME_RECENT_LIMIT, 0, auth)
            }
            if (response == null) {
                // Stamp TTL so a flaky network does not re-hit newest on every Home open (ADR-0112).
                metadataSyncWorker.touchHomeRecentFetched(
                    com.lucasdss.ftpmusic.app.data.db.HomeRecentCache.RESULT_TIMEOUT,
                )
                return
            }
            val sr = response["subsonic-response"] as? Map<*, *>
            val albumList = sr?.get("albumList2") as? Map<*, *>
            val albums = (albumList?.get("album") as? List<*>)?.mapNotNull { a ->
                val m = a as? Map<*, *> ?: return@mapNotNull null
                Album(
                    id = m["id"] as? String ?: return@mapNotNull null,
                    name = m["name"] as? String ?: return@mapNotNull null,
                    artist = m["artist"] as? String,
                    coverArt = m["coverArt"] as? String,
                    year = (m["year"] as? Number)?.toInt(),
                    rating = (m["userRating"] as? Number)?.toInt(),
                )
            } ?: emptyList()
            if (albums.isEmpty()) {
                metadataSyncWorker.touchHomeRecentFetched(
                    com.lucasdss.ftpmusic.app.data.db.HomeRecentCache.RESULT_EMPTY,
                )
                return
            }

            ensureCachedAlbumsForLikes(albums)
            val newIds = albums.map { it.id }
            // Paint API albums before snapshot bump so revision collector cannot
            // overwrite with rating-less Room rows (post-1.16.1 P1-2).
            _state.value = _state.value.copy(randomAlbums = albums)
            metadataSyncWorker.writeHomeRecentSnapshot(newIds)
            refreshAlbumDownloadStatuses(newIds)

            if (newIds != previousIds) {
                metadataSyncWorker.syncNowAsync(
                    forceTrackResync = false,
                    mode = LibrarySyncMode.DELTA,
                )
            }
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-library", "loadRecentlyAddedHome: ${e.message}")
        } finally {
            homeRecentMutex.unlock()
        }
    }

    private suspend fun paintHomeRecentFromSnapshot(ids: List<String>) {
        if (ids.isEmpty()) return
        try {
            val priorById = _state.value.randomAlbums.associateBy { it.id }
            val byId = metadataDao.getAlbumsByIds(ids).associateBy { it.id }
            val albums = ids.mapNotNull { id ->
                val a = byId[id] ?: return@mapNotNull null
                Album(
                    id = a.id,
                    name = a.name,
                    artist = a.artist,
                    coverArt = a.coverArt,
                    year = a.year,
                    rating = priorById[id]?.rating,
                )
            }
            if (albums.isNotEmpty()) {
                _state.value = _state.value.copy(randomAlbums = albums)
                refreshAlbumDownloadStatuses(albums.map { it.id })
            }
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-library", "paintHomeRecent: ${e.message}")
        }
    }

    private suspend fun paintHomeRecentOfflineFallback() {
        try {
            val cached = metadataDao.getOfflineAlbums()
            if (cached.isEmpty()) return
            val albums = cached.shuffled().take(HomeRecentCache.HOME_RECENT_LIMIT).map { a ->
                Album(
                    id = a.id,
                    name = a.name,
                    artist = a.artist,
                    coverArt = a.coverArt,
                    year = a.year,
                )
            }
            _state.value = _state.value.copy(randomAlbums = albums)
            refreshAlbumDownloadStatuses(albums.map { it.id })
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-library", "loadRandomAlbums offline: ${e.message}")
        }
    }

    fun refreshAlbumDownloadStatuses(albumIds: List<String>) {
        viewModelScope.launch {
            try {
                if (albumIds.isEmpty()) return@launch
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
                // Merge — Home + Library share this map; never clobber other ids.
                _state.value = _state.value.copy(
                    downloadStatusByAlbumId = _state.value.downloadStatusByAlbumId + statusByAlbum,
                )
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "refreshAlbumDownloadStatuses: ${e.message}")
            }
        }
    }

    fun loadRecentlyPlayed() {
        viewModelScope.launch { loadRecentlyPlayedInternal() }
    }

    private suspend fun loadRecentlyPlayedInternal() {
        try {
            val tracks = trackDao.getRecentlyPlayed(20)
            val sets = trackReactions.setsFromEntities(tracks)
            _state.value = _state.value.copy(
                recentlyPlayed = tracks,
                hasLoadedOnce = true,
                likedTrackIds = sets.liked,
                dislikedTrackIds = sets.disliked,
            )
            watchTrackReactions(tracks.map { it.id })
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-library", "loadRecentlyPlayed: ${e.message}")
        }
    }

    private fun watchTrackReactions(trackIds: List<String>) {
        trackReactionWatchJob?.cancel()
        if (trackIds.isEmpty()) return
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
                android.util.Log.w("ftpmusic-library", "watchTrackReactions: ${e.message}")
            }
        }
    }

    fun toggleTrackLike(trackId: String) {
        val current = TrackListReactionCoordinator.Sets(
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
        val current = TrackListReactionCoordinator.Sets(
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

    fun loadMoreAlbums() {
        viewModelScope.launch {
            // Albums tab uses windowed loadAlphaAlbums. Appending newest-offset
            // pages would scramble sort and jank the grid.
            if (alphaBrowseActive || alphaCatalogComplete) return@launch
            if (isLocalOnly()) return@launch
            if (isLoadingMore) return@launch
            isLoadingMore = true
            try {
                val nextOffset = albumOffset + 50
                val auth = authHelper.buildAuthParams(username(), password())
                val response = api.getAlbumList2("newest", 50, nextOffset, auth)
                val sr = response["subsonic-response"] as? Map<*, *>
                val albumList = sr?.get("albumList2") as? Map<*, *>
                val newAlbums = (albumList?.get("album") as? List<*>)?.mapNotNull { a ->
                    val m = a as? Map<*, *> ?: return@mapNotNull null
                    Album(
                        id = m["id"] as? String ?: return@mapNotNull null,
                        name = m["name"] as? String ?: return@mapNotNull null,
                        artist = m["artist"] as? String,
                        year = (m["year"] as? Number)?.toInt(),
                        coverArt = m["coverArt"] as? String,
                        rating = (m["userRating"] as? Number)?.toInt(),
                    )
                } ?: emptyList()
                ensureCachedAlbumsForLikes(newAlbums)
                albumOffset = nextOffset
                _state.value = _state.value.copy(
                    albums = _state.value.albums + newAlbums,
                )
            } catch (
                e: Exception,
            ) {
                android.util.Log.w("ftpmusic-library", "loadMoreAlbums: ${e.message}")
            } finally {
                isLoadingMore = false
            }
        }
    }

    /** Search albums via database; browse [LibraryState.albums] stays intact. */
    private var albumSearchGen = 0

    fun searchAlbums(query: String) {
        if (query.isBlank()) {
            clearAlbumSearch()
            return
        }
        val gen = ++albumSearchGen
        viewModelScope.launch {
            try {
                val results = metadataDao.searchAlbums(SearchQueryNormalizer.escapeLike(query))
                if (gen != albumSearchGen) return@launch
                val mapped = results
                    .distinctBy { it.id }
                    .map {
                        Album(
                            id = it.id, name = it.name, artist = it.artist, artistId = it.artistId,
                            year = it.year, coverArt = it.coverArt, songCount = it.songCount,
                            duration = it.duration, genre = it.genre,
                        )
                    }
                _state.value = _state.value.copy(albumSearchResults = mapped)
                refreshAlbumDownloadStatuses(mapped.map { it.id })
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "searchAlbums DB: ${e.message}")
            }
        }
    }

    fun clearAlbumSearch() {
        albumSearchGen++
        if (_state.value.albumSearchResults != null) {
            _state.value = _state.value.copy(albumSearchResults = null)
        }
    }

    private var artistSearchGen = 0

    fun searchArtists(query: String) {
        if (query.isBlank()) {
            clearArtistSearch()
            return
        }
        val gen = ++artistSearchGen
        viewModelScope.launch {
            try {
                val results = metadataDao.searchArtists(SearchQueryNormalizer.escapeLike(query))
                if (gen != artistSearchGen) return@launch
                _state.value = _state.value.copy(
                    artistSearchResults = results.map {
                        Artist(id = it.id, name = it.name, coverArt = it.coverArt, albumCount = it.albumCount)
                    },
                )
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "searchArtists DB: ${e.message}")
            }
        }
    }

    fun clearArtistSearch() {
        artistSearchGen++
        if (_state.value.artistSearchResults != null) {
            _state.value = _state.value.copy(artistSearchResults = null)
        }
    }

    /**
     * Load albums alphabetically in pages (ADR-0107 Pass 6 / hard-fix).
     * DB-first first page into Compose; background API refreshes Room then
     * reloads the currently visible window (not the full catalog into state).
     */
    fun loadAlphaAlbums() {
        val gen = ++alphaBrowseGen
        alphaBrowseActive = true
        alphaCatalogComplete = true
        viewModelScope.launch {
            alphaBrowseMutex.withLock {
                if (gen != alphaBrowseGen) return@withLock
                alphaBrowseOffset = 0
                alphaBrowseHasMore = true
                val page = fetchAlphaBrowsePage(limit = LibraryPaging.ALPHA_PAGE_SIZE, offset = 0)
                if (gen != alphaBrowseGen) return@withLock
                alphaBrowseOffset = page.size
                alphaBrowseHasMore = LibraryPaging.hasMore(page.size)
                // Always publish — clear stale loadAlbums dump when cache empty.
                _state.value = _state.value.copy(
                    albums = page,
                    isLoading = false,
                    hasLoadedOnce = true,
                )
                refreshAlbumDownloadStatuses(page.map { it.id })
            }
        }
        // Background: refresh Room from API; republish only the loaded window.
        viewModelScope.launch {
            if (isLocalOnly()) return@launch
            try {
                val auth = authHelper.buildAuthParams(username(), password())
                val allAlbums = mutableListOf<Album>()
                var offset = 0
                while (true) {
                    if (gen != alphaBrowseGen) return@launch
                    val response = api.getAlbumList2("alphabeticalByName", 500, offset, auth)
                    val sr = response["subsonic-response"] as? Map<*, *>
                    if (sr?.get("status") as? String == "failed") break
                    val albumList = sr?.get("albumList2") as? Map<*, *>
                    val batch = albumList?.get("album") as? List<*>
                    if (batch.isNullOrEmpty()) break
                    batch.forEach { a ->
                        val m = a as? Map<*, *> ?: return@forEach
                        val id = m["id"] as? String ?: return@forEach
                        allAlbums.add(
                            Album(
                                id = id,
                                name = m["name"] as? String ?: return@forEach,
                                artist = m["artist"] as? String,
                                coverArt = m["coverArt"] as? String,
                                rating = (m["userRating"] as? Number)?.toInt(),
                            ),
                        )
                    }
                    if (batch.size < 500) break
                    offset += 500
                }
                if (allAlbums.isEmpty() || gen != alphaBrowseGen) return@launch
                ensureCachedAlbumsForLikes(allAlbums)
                alphaBrowseMutex.withLock {
                    if (gen != alphaBrowseGen) return@withLock
                    alphaAlbums = allAlbums
                    lastAlphaSync = System.currentTimeMillis()
                    val windowSize = alphaBrowseOffset.coerceAtLeast(LibraryPaging.ALPHA_PAGE_SIZE)
                    val window = fetchAlphaBrowsePage(limit = windowSize, offset = 0)
                    alphaBrowseOffset = window.size
                    alphaBrowseHasMore = fetchAlphaBrowsePage(1, window.size).isNotEmpty()
                    _state.value = _state.value.copy(
                        albums = window,
                        isLoading = false,
                        hasLoadedOnce = true,
                    )
                    refreshAlbumDownloadStatuses(window.map { it.id })
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-library", "loadAlphaAlbums: ${e.message}")
            }
        }
    }

    /** Append next alpha page when Library Albums grid nears the end. */
    fun loadMoreAlphaAlbums() {
        if (!alphaBrowseActive || !alphaBrowseHasMore) return
        val gen = alphaBrowseGen
        viewModelScope.launch {
            alphaBrowseMutex.withLock {
                if (gen != alphaBrowseGen || !alphaBrowseHasMore) return@withLock
                val page = fetchAlphaBrowsePage(
                    limit = LibraryPaging.ALPHA_PAGE_SIZE,
                    offset = alphaBrowseOffset,
                )
                if (gen != alphaBrowseGen) return@withLock
                if (page.isEmpty()) {
                    alphaBrowseHasMore = false
                    return@withLock
                }
                alphaBrowseOffset += page.size
                alphaBrowseHasMore = LibraryPaging.hasMore(page.size)
                val existingIds = _state.value.albums.mapTo(HashSet()) { it.id }
                val appended = page.filter { it.id !in existingIds }
                if (appended.isNotEmpty()) {
                    _state.value = _state.value.copy(albums = _state.value.albums + appended)
                    refreshAlbumDownloadStatuses(appended.map { it.id })
                }
            }
        }
    }

    private suspend fun fetchAlphaBrowsePage(limit: Int, offset: Int): List<Album> {
        val cached = if (isLocalOnly()) {
            metadataDao.getOfflineAlbumsPaged(limit, offset)
        } else {
            metadataDao.getAlbumsPaged(limit, offset)
        }
        return cached.map { c ->
            Album(
                id = c.id,
                name = c.name,
                artist = c.artist,
                artistId = c.artistId,
                year = c.year,
                coverArt = c.coverArt,
                songCount = c.songCount,
                duration = c.duration,
                genre = c.genre,
            )
        }
    }

    private var surpriseMeLoading = false

    private val _showOverwriteModal = kotlinx.coroutines.flow.MutableStateFlow(false)
    val showOverwriteModal: kotlinx.coroutines.flow.StateFlow<Boolean> = _showOverwriteModal

    fun resolveOverwrite(clearAndPlay: Boolean) {
        _showOverwriteModal.value = false
        playbackManager.resolveOverwrite(clearAndPlay)
    }

    /**
     * Fetch 50 random tracks from Navidrome and start a NEW context.
     * One-shot only — no auto-refill. Queue continuation is Continuous Play
     * (journal → appendToContext in MediaService), a separate feature.
     * tryStartContext applies overwrite behavior (Ask / Clean / Push).
     */
    fun playSurpriseMe() {
        if (surpriseMeLoading) return
        surpriseMeLoading = true
        viewModelScope.launch {
            // Offline: play locally cached random tracks instead of the API.
            if (isLocalOnly()) {
                surpriseMeOffline()
                return@launch
            }
            try {
                val auth = authHelper.buildAuthParams(username(), password())
                val response = api.getRandomSongs(auth, size = 50)
                val sr = response["subsonic-response"] as? Map<*, *> ?: return@launch
                val randomSongs = sr["randomSongs"] as? Map<*, *> ?: return@launch
                val songs = randomSongs["song"] as? List<*> ?: return@launch

                val parsed = songs.mapNotNull { s ->
                    val m = s as? Map<*, *> ?: return@mapNotNull null
                    val id = m["id"] as? String ?: return@mapNotNull null
                    val base = Track(
                        id = id,
                        title = m["title"] as? String ?: "",
                        artist = m["artist"] as? String,
                        album = m["album"] as? String,
                        albumId = m["albumId"] as? String,
                        artistId = m["artistId"] as? String,
                        duration = (m["duration"] as? Number)?.toInt(),
                        coverArt = m["coverArt"] as? String,
                        trackNumber = (m["track"] as? Number)?.toInt(),
                        contentType = m["contentType"] as? String,
                        suffix = m["suffix"] as? String,
                    )
                    with(ReplayGainParse) { base.withReplayGain(fromSongMap(m)) }
                }

                if (parsed.isEmpty()) return@launch
                // API tags first; Room fills local LUFS / hasLocalAudio when already cached.
                val tracks = LoudnessTrackEnricher.enrich(trackDao, parsed)

                val baseUrl = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
                val urls = tracks.map { track ->
                    authHelper.buildStreamUrl(baseUrl, track.id, username(), password())
                }

                // Surprise Me always starts a NEW context (like Play All) — never
                // silently appends. tryStartContext applies the overwrite behavior:
                // Ask (modal), Clean (replace), Push (new context first, old queue after).
                val started = playbackManager.tryStartContext(
                    tracks,
                    urls,
                    sourceType = "random",
                    sourceId = "surprise-me",
                    sourceName = "Surprise Me",
                )
                if (!started) _showOverwriteModal.value = true

                android.util.Log.d("ftpmusic", "[SurpriseMe] Loaded ${tracks.size} random tracks")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-playback",
                    "surpriseMe count=${tracks.size} offline=false started=$started",
                )
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "[SurpriseMe] failed: ${e.message}")
            } finally {
                surpriseMeLoading = false
            }
        }
    }

    /**
     * Offline fallback for Surprise Me: plays up to 50 locally CACHED random
     * tracks (no network). Always starts a NEW context through overwrite
     * protection. One-shot only — no auto-refill.
     */
    private fun surpriseMeOffline() {
        viewModelScope.launch {
            try {
                val entities = trackDao.getRandomCachedTracks(50)
                if (entities.isEmpty()) {
                    android.util.Log.w("ftpmusic", "[SurpriseMe] offline: no cached tracks available")
                    return@launch
                }
                val tracks = entities.map { it.toPlaybackTrack() }
                val baseUrl = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
                val urls = tracks.map { authHelper.buildStreamUrl(baseUrl, it.id, username(), password()) }
                val started = playbackManager.tryStartContext(
                    tracks,
                    urls,
                    sourceType = "random",
                    sourceId = "surprise-me",
                    sourceName = "Surprise Me",
                )
                if (!started) _showOverwriteModal.value = true
                android.util.Log.d("ftpmusic", "[SurpriseMe] offline: ${tracks.size} cached tracks")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-playback",
                    "surpriseMe count=${tracks.size} offline=true started=$started",
                )
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "[SurpriseMe] offline failed: ${e.message}")
            } finally {
                surpriseMeLoading = false
            }
        }
    }

    /**
     * Album quick actions from the Home screen card sheet: play, shuffle, queue,
     * or download by id. Fetches tracks from the local DB, builds stream URLs,
     * then delegates to PlaybackManager / DownloadManager.
     */
    fun albumAction(albumId: String, action: String, albumName: String? = null) {
        viewModelScope.launch {
            try {
                val entities = trackDao.getTracksByAlbumIds(listOf(albumId))
                if (entities.isEmpty()) return@launch
                val tracks = entities.map { it.toPlaybackTrack() }
                val baseUrl = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
                val urls = tracks.map { authHelper.buildStreamUrl(baseUrl, it.id, username(), password()) }
                val sourceName = albumName?.takeIf { it.isNotBlank() } ?: "this album"
                when (action) {
                    "play" -> {
                        val started = playbackManager.tryStartContext(
                            tracks,
                            urls,
                            sourceType = "album",
                            sourceId = albumId,
                            sourceName = sourceName,
                        )
                        if (!started) _showOverwriteModal.value = true
                    }

                    "shuffle" -> {
                        val started = playbackManager.tryShuffleContext(
                            tracks,
                            urls,
                            sourceType = "album",
                            sourceId = albumId,
                            sourceName = sourceName,
                        )
                        if (!started) _showOverwriteModal.value = true
                    }

                    "queue" -> tracks.zip(urls).forEach { (t, u) -> playbackManager.addToQueue(t, u) }

                    "playnext" -> tracks.zip(urls).reversed().forEach { (t, u) -> playbackManager.playNext(t, u) }

                    "download" -> if (com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.isConfigured()) {
                        val quality = com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.fromKey(
                            storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY),
                        )
                        tracks.forEach { t ->
                            try {
                                downloadManager.requestDownload(
                                    t.id,
                                    authHelper.buildStreamUrl(baseUrl, t.id, username(), password(), maxBitRate = quality.maxBitRate),
                                    quality,
                                )
                            } catch (_: Exception) {}
                        }
                    } else {
                        android.util.Log.w("ftpmusic-home", "albumAction download skipped — server not configured")
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-home", "albumAction $action failed: ${e.message}")
            }
        }
    }

    fun getUsername(): String? = username().ifEmpty { null }

    fun getPassword(): String? = password().ifEmpty { null }

    // ── Collection cover edit (Home / Library long-press, ADR 0150) ──

    private val _coverToast = MutableStateFlow<String?>(null)
    val coverToast: StateFlow<String?> = _coverToast.asStateFlow()

    fun clearCoverToast() {
        _coverToast.value = null
    }

    fun setPlaylistFixedCoverFromLibrary(playlistId: String, coverArtId: String) {
        if (playlistId.isBlank() || coverArtId.isBlank()) return
        viewModelScope.launch {
            playlistRepo.setFixedCover(playlistId, CollectionCoverKind.NAVIDROME, coverArtId)
            loadPlaylists()
        }
    }

    fun setPlaylistFixedCoverFromCropped(playlistId: String, bitmap: android.graphics.Bitmap) {
        if (playlistId.isBlank()) {
            bitmap.recycle()
            return
        }
        val owned = bitmap
        val job = viewModelScope.launch {
            val relative = playlistRepo.setFixedCoverFromCroppedBitmap(playlistId, owned)
            if (relative == null) {
                _coverToast.value = "Could not import image"
            } else {
                loadPlaylists()
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause != null && !owned.isRecycled) owned.recycle()
        }
    }

    fun clearPlaylistFixedCover(playlistId: String) {
        if (playlistId.isBlank()) return
        viewModelScope.launch {
            playlistRepo.clearFixedCover(playlistId)
            loadPlaylists()
        }
    }

    fun setMixFixedCoverFromLibrary(mixId: Long, coverArtId: String) {
        if (coverArtId.isBlank()) return
        viewModelScope.launch {
            dailyMixRepository.setFixedCover(mixId, CollectionCoverKind.NAVIDROME, coverArtId)
            // Home mix cards refresh via existing mix flows / next load.
            refreshMixCardsAfterCoverChange()
        }
    }

    fun setMixFixedCoverFromCropped(mixId: Long, bitmap: android.graphics.Bitmap) {
        if (mixId <= 0L) {
            bitmap.recycle()
            return
        }
        val owned = bitmap
        val job = viewModelScope.launch {
            val relative = dailyMixRepository.setFixedCoverFromCroppedBitmap(mixId, owned)
            if (relative == null) {
                _coverToast.value = "Could not import image"
            } else {
                refreshMixCardsAfterCoverChange()
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause != null && !owned.isRecycled) owned.recycle()
        }
    }

    fun clearMixFixedCover(mixId: Long) {
        viewModelScope.launch {
            dailyMixRepository.clearFixedCover(mixId)
            refreshMixCardsAfterCoverChange()
        }
    }

    fun setPlaylistFixedCoverFromSaved(playlistId: String, relativePath: String) {
        if (playlistId.isBlank() || relativePath.isBlank()) return
        viewModelScope.launch {
            playlistRepo.setFixedCover(playlistId, CollectionCoverKind.LOCAL, relativePath)
            userCoverLibrary.touchByRelativePath(relativePath)
            loadPlaylists()
        }
    }

    fun setPlaylistFixedCoverFromBundled(playlistId: String, assetPath: String) {
        if (playlistId.isBlank() || assetPath.isBlank()) return
        viewModelScope.launch {
            playlistRepo.setFixedCover(playlistId, CollectionCoverKind.BUNDLED, assetPath)
            loadPlaylists()
        }
    }

    fun setMixFixedCoverFromSaved(mixId: Long, relativePath: String) {
        if (mixId <= 0L || relativePath.isBlank()) return
        viewModelScope.launch {
            dailyMixRepository.setFixedCover(mixId, CollectionCoverKind.LOCAL, relativePath)
            userCoverLibrary.touchByRelativePath(relativePath)
            refreshMixCardsAfterCoverChange()
        }
    }

    fun setMixFixedCoverFromBundled(mixId: Long, assetPath: String) {
        if (mixId <= 0L || assetPath.isBlank()) return
        viewModelScope.launch {
            dailyMixRepository.setFixedCover(mixId, CollectionCoverKind.BUNDLED, assetPath)
            refreshMixCardsAfterCoverChange()
        }
    }

    fun setGenreFixedCoverFromLibrary(genreName: String, coverArtId: String) {
        if (genreName.isBlank() || coverArtId.isBlank()) return
        viewModelScope.launch {
            genreCoverRepository.setFixedCover(genreName, CollectionCoverKind.NAVIDROME, coverArtId)
            refreshGenreCovers()
        }
    }

    fun setGenreFixedCoverFromCropped(genreName: String, bitmap: android.graphics.Bitmap) {
        if (genreName.isBlank()) {
            bitmap.recycle()
            return
        }
        val owned = bitmap
        val job = viewModelScope.launch {
            val relative = genreCoverRepository.setFixedCoverFromCroppedBitmap(genreName, owned)
            if (relative == null) {
                _coverToast.value = "Could not import image"
            } else {
                refreshGenreCovers()
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause != null && !owned.isRecycled) owned.recycle()
        }
    }

    fun setGenreFixedCoverFromSaved(genreName: String, relativePath: String) {
        if (genreName.isBlank() || relativePath.isBlank()) return
        viewModelScope.launch {
            genreCoverRepository.setFixedCover(genreName, CollectionCoverKind.LOCAL, relativePath)
            userCoverLibrary.touchByRelativePath(relativePath)
            refreshGenreCovers()
        }
    }

    fun setGenreFixedCoverFromBundled(genreName: String, assetPath: String) {
        if (genreName.isBlank() || assetPath.isBlank()) return
        viewModelScope.launch {
            genreCoverRepository.setFixedCover(genreName, CollectionCoverKind.BUNDLED, assetPath)
            refreshGenreCovers()
        }
    }

    fun clearGenreFixedCover(genreName: String) {
        if (genreName.isBlank()) return
        viewModelScope.launch {
            genreCoverRepository.clearFixedCover(genreName)
            refreshGenreCovers()
        }
    }

    fun notifyCoverCropLoadFailed() {
        _coverToast.value = "Could not load image for crop"
    }

    fun notifyCoverCropExportFailed() {
        _coverToast.value = "Could not save cropped cover"
    }

    fun refreshGenreCovers() {
        viewModelScope.launch { refreshGenreCoversInternal() }
    }

    private suspend fun refreshGenreCoversInternal() {
        val rows = withContext(ioDispatcher) { genreCoverRepository.getAll() }
        _state.value = _state.value.copy(
            genreCovers = rows.associateBy { it.genreName },
        )
    }

    private suspend fun refreshMixCardsAfterCoverChange() {
        // Reload mix card metadata from recipes so Home shelf fields update.
        try {
            mixCardsMutex.withLock {
                val recipes = dailyMixRepository.getAll()
                val cards = _state.value.mixCards.associateBy { it.id }
                val updated = recipes.mapNotNull { recipe ->
                    val existing = cards[recipe.id] ?: return@mapNotNull null
                    existing.copy(
                        name = recipe.name,
                        recipeGenres = recipe.filters.genres,
                        fixedCoverKind = recipe.fixedCoverKind,
                        fixedCoverValue = recipe.fixedCoverValue,
                    )
                }
                if (updated.isNotEmpty()) {
                    _state.value = _state.value.copy(mixCards = updated)
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("ftpmusic-library", "refreshMixCardsAfterCoverChange: ${e.message}")
        }
    }

    /**
     * Mix detail and Custom Mix editor persist covers on the recipe row.
     * Patch existing Home cards so the shelf updates without a full reload.
     */
    private fun observeMixRecipeCovers() {
        viewModelScope.launch {
            while (isActive) {
                try {
                    dailyMixRepository.observeAll()
                        .map { recipes ->
                            recipes.map { recipe ->
                                RecipeShelfFields(
                                    id = recipe.id,
                                    name = recipe.name,
                                    genres = recipe.filters.genres,
                                    fixedCoverKind = recipe.fixedCoverKind,
                                    fixedCoverValue = recipe.fixedCoverValue,
                                )
                            }
                        }
                        .distinctUntilChanged()
                        .collect {
                            refreshMixCardsAfterCoverChange()
                        }
                    break
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    android.util.Log.w("ftpmusic-library", "observeMixRecipeCovers: ${e.message}")
                    delay(MIX_RECIPE_OBSERVE_RETRY_MS)
                }
            }
        }
    }
}

/** Recipe identity for Home shelf patches: cover, name, and AUTO genres. */
private data class RecipeShelfFields(
    val id: Long,
    val name: String,
    val genres: List<String>,
    val fixedCoverKind: String?,
    val fixedCoverValue: String?,
)
