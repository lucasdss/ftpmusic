package com.lucasdss.ftpmusic.app.ui.library

import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.GenreDao
import com.lucasdss.ftpmusic.app.data.db.GenreEntity
import com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker
import com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeDao
import com.lucasdss.ftpmusic.app.data.db.PlaylistDao
import com.lucasdss.ftpmusic.app.data.db.PlaylistEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistSyncWorker
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository
import com.lucasdss.ftpmusic.app.data.repository.WaveformRepository
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.NetworkAvailabilityHolder
import com.lucasdss.ftpmusic.app.playback.DailyMixGenerationCoordinator
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {

    private val api: SubsonicApi = mockk()
    private val trackDao: TrackDao = mockk()
    private val genreDao: GenreDao = mockk()
    private val genreMixDao: com.lucasdss.ftpmusic.app.data.db.GenreMixDao = mockk(relaxed = true)
    private val playlistDao: PlaylistDao = mockk()
    private val pendingChangeDao: PendingPlaylistChangeDao = mockk(relaxed = true)
    private val metadataDao: com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao = mockk(relaxed = true)
    private val downloadManager: com.lucasdss.ftpmusic.app.data.cache.DownloadManager = mockk(relaxed = true)
    private val storage: SecureStorage = mockk(relaxed = true)
    private val playbackManager: PlaybackManager = mockk(relaxed = true)
    private val playlistRepo: com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository = mockk(relaxed = true)
    private val dailyMixRepository: com.lucasdss.ftpmusic.app.data.repository.DailyMixRepository =
        mockk(relaxed = true)

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var viewModel: LibraryViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        DailyMixGenerationCoordinator.resetForTest()
        every { storage.get(SecureStorage.KEY_USERNAME) } returns null
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns null
        every { dailyMixRepository.observeAll() } returns kotlinx.coroutines.flow.emptyFlow()
    }

    @After
    fun tearDown() {
        DailyMixGenerationCoordinator.resetForTest()
        Dispatchers.resetMain()
    }

    private fun buildArtistResponse(artists: List<Map<String, Any?>>): Map<String, Any> = mapOf(
        "subsonic-response" to mapOf(
            "artists" to mapOf(
                "index" to listOf(
                    mapOf("artist" to artists),
                ),
            ),
        ),
    )

    private fun buildAlbumListResponse(albums: List<Map<String, Any?>>): Map<String, Any> = mapOf(
        "subsonic-response" to mapOf(
            "albumList2" to mapOf(
                "album" to albums,
            ),
        ),
    )

    @Test
    fun `loadArtists populates artist list`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"

        val artistMaps = listOf(
            mapOf<String, Any?>("id" to "a1", "name" to "Artist One", "coverArt" to "ca-1", "albumCount" to 3),
            mapOf<String, Any?>("id" to "a2", "name" to "Artist Two", "coverArt" to null, "albumCount" to 1),
        )
        coEvery { api.getArtists(any()) } returns buildArtistResponse(artistMaps)

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        val state = viewModel.state.first { !it.isLoading && it.artists.isNotEmpty() }

        assertEquals(2, state.artists.size)
        assertEquals("Artist One", state.artists[0].name)
        assertEquals("a1", state.artists[0].id)
        assertEquals("ca-1", state.artists[0].coverArt)
    }

    @Test
    fun `loadArtists overlays cached albumCount over API count`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"

        // Cached data: AC/DC has 9 albums (recomputed by updateArtistAlbumCounts)
        coEvery { metadataDao.getAllArtists() } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.CachedArtistEntity(id = "acdc", name = "AC/DC", albumCount = 9),
        )
        // API refresh says 11 (all appearances incl. compilations) — must NOT win
        val artistMaps = listOf(
            mapOf<String, Any?>("id" to "acdc", "name" to "AC/DC", "coverArt" to null, "albumCount" to 11),
        )
        coEvery { api.getArtists(any()) } returns buildArtistResponse(artistMaps)

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                metadataDao,
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        val state = viewModel.state.first { !it.isLoading && it.artists.isNotEmpty() }

        assertEquals("Cached albumCount must override API count", 9, state.artists[0].albumCount)
    }

    @Test
    fun `loadArtists inserts missing artists into cached_artists for likes`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"

        // Empty cache — the Class A skew: API list with no cached_artists rows.
        coEvery { metadataDao.getAllArtists() } returns emptyList()
        val artistMaps = listOf(
            mapOf<String, Any?>("id" to "a1", "name" to "Artist One", "coverArt" to "ca-1", "albumCount" to 3),
            mapOf<String, Any?>("id" to "a2", "name" to "Artist Two", "coverArt" to null, "albumCount" to 1),
        )
        coEvery { api.getArtists(any()) } returns buildArtistResponse(artistMaps)
        coEvery { metadataDao.insertArtistsIgnore(any()) } just Runs

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDao,
                mockk(relaxed = true),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        val state = viewModel.state.first { !it.isLoading && it.artists.isNotEmpty() }
        advanceUntilIdle()

        assertEquals(2, state.artists.size)
        coVerify {
            metadataDao.insertArtistsIgnore(
                match { list ->
                    list.size == 2 &&
                        list.any { it.id == "a1" && it.name == "Artist One" && it.coverArt == "ca-1" } &&
                        list.any { it.id == "a2" && it.name == "Artist Two" }
                },
            )
        }
    }

    @Test
    fun `loadArtists skips cache insert when API returns empty artists`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getAllArtists() } returns emptyList()
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDao,
                mockk(relaxed = true),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.state.first { !it.isLoading && it.hasLoadedOnce }
        advanceUntilIdle()

        coVerify(exactly = 0) { metadataDao.insertArtistsIgnore(any()) }
    }

    @Test
    fun `loadAlbums inserts API-only albums into cached_albums for likes`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getAllAlbums() } returns emptyList()
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        val albumMaps = listOf(
            mapOf<String, Any?>("id" to "al-1", "name" to "Album One", "artist" to "A", "coverArt" to "c1"),
            mapOf<String, Any?>("id" to "al-2", "name" to "Album Two", "artist" to "B", "coverArt" to null),
        )
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(albumMaps)
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { metadataDao.insertAlbumsIgnore(any()) } just Runs

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDao,
                mockk(relaxed = true),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.state.first { !it.isLoading && it.albums.isNotEmpty() }
        advanceUntilIdle()

        coVerify {
            metadataDao.insertAlbumsIgnore(
                match { list ->
                    list.size == 2 &&
                        list.any { it.id == "al-1" && it.name == "Album One" } &&
                        list.any { it.id == "al-2" && it.name == "Album Two" }
                },
            )
        }
    }

    @Test
    fun `loadAlbums populates album list`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())

        val albumMaps = listOf(
            mapOf<String, Any?>(
                "id" to "al-1",
                "name" to "Album One",
                "artist" to "Artist A",
                "year" to 2023,
                "coverArt" to "cov-1",
            ),
            mapOf<String, Any?>(
                "id" to "al-2",
                "name" to "Album Two",
                "artist" to "Artist B",
                "year" to null,
                "coverArt" to null,
            ),
        )
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(albumMaps)
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        val state = viewModel.state.first { !it.isLoading && it.albums.isNotEmpty() }

        assertEquals(2, state.albums.size)
        assertEquals("Album One", state.albums[0].name)
        assertEquals("al-1", state.albums[0].id)
    }

    @Test
    fun `loadRandomAlbums populates random albums`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_SYNC_INTERVAL_HOURS) } returns "12"
        every { storage.get(SecureStorage.KEY_HOME_RECENT_TTL_MINUTES) } returns "5"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())

        val randomMaps = listOf(
            mapOf<String, Any?>(
                "id" to "ral-1",
                "name" to "Random Album",
                "artist" to "Random Artist",
                "coverArt" to "rc-1",
            ),
        )
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(randomMaps)
        val metadataSync = mockk<MetadataSyncWorker>(relaxed = true)
        val homeRev = MutableStateFlow(0L)
        every { metadataSync.homeRecentRevision } returns homeRev
        every { metadataSync.homeRecentIds() } returns emptyList()
        every { metadataSync.homeRecentFetchedMs() } returns 0L
        every { metadataSync.syncNowAsync(any(), any(), any()) } returns null

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataSync,
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        val state = viewModel.state.first { it.randomAlbums.isNotEmpty() }
        advanceUntilIdle()

        assertEquals(1, state.randomAlbums.size)
        assertEquals("Random Album", state.randomAlbums[0].name)
        verify { metadataSync.writeHomeRecentSnapshot(listOf("ral-1")) }
        verify {
            metadataSync.syncNowAsync(
                forceTrackResync = false,
                mode = com.lucasdss.ftpmusic.app.data.db.LibrarySyncMode.DELTA,
            )
        }
    }

    @Test
    fun `loadRandomAlbums fresh TTL skips network and delta`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_SYNC_INTERVAL_HOURS) } returns "12"
        every { storage.get(SecureStorage.KEY_HOME_RECENT_TTL_MINUTES) } returns "5"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2(any(), any(), any(), any()) } returns buildAlbumListResponse(emptyList())
        val metadataDaoLocal: CachedMetadataDao = mockk(relaxed = true)
        coEvery { metadataDaoLocal.getAllArtists() } returns emptyList()
        coEvery { metadataDaoLocal.getAlbumsByIds(listOf("cached-1")) } returns listOf(
            CachedAlbumEntity(id = "cached-1", name = "Cached Recent", artist = "A", coverArt = "c"),
        )
        val metadataSync = mockk<MetadataSyncWorker>(relaxed = true)
        every { metadataSync.homeRecentRevision } returns MutableStateFlow(0L)
        every { metadataSync.homeRecentIds() } returns listOf("cached-1")
        every { metadataSync.homeRecentFetchedMs() } returns System.currentTimeMillis()

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDaoLocal,
                metadataSync,
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        val state = viewModel.state.first { it.randomAlbums.isNotEmpty() }
        advanceUntilIdle()

        assertEquals("Cached Recent", state.randomAlbums[0].name)
        coVerify(exactly = 0) { api.getAlbumList2("newest", 10, 0, any()) }
        verify(exactly = 0) { metadataSync.syncNowAsync(any(), any(), any()) }
    }

    @Test
    fun `loadRandomAlbums empty newest stamps TTL backoff`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_SYNC_INTERVAL_HOURS) } returns "12"
        every { storage.get(SecureStorage.KEY_HOME_RECENT_TTL_MINUTES) } returns "5"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())
        val metadataDaoLocal: CachedMetadataDao = mockk(relaxed = true)
        coEvery { metadataDaoLocal.getAllArtists() } returns emptyList()
        coEvery { metadataDaoLocal.getAlbumsByIds(listOf("cached-1")) } returns listOf(
            CachedAlbumEntity(id = "cached-1", name = "Cached Recent", artist = "A", coverArt = "c"),
        )
        val metadataSync = mockk<MetadataSyncWorker>(relaxed = true)
        every { metadataSync.homeRecentRevision } returns MutableStateFlow(0L)
        every { metadataSync.homeRecentIds() } returns listOf("cached-1")
        // Stale TTL forces network; empty response must still stamp backoff (ADR-0112).
        every { metadataSync.homeRecentFetchedMs() } returns 0L

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDaoLocal,
                metadataSync,
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.state.first { it.randomAlbums.isNotEmpty() }
        advanceUntilIdle()

        verify { metadataSync.touchHomeRecentFetched() }
        verify(exactly = 0) { metadataSync.writeHomeRecentSnapshot(any()) }
        verify(exactly = 0) { metadataSync.syncNowAsync(any(), any(), any()) }
    }

    @Test
    fun `onHomeResume triggers recently added load`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_SYNC_INTERVAL_HOURS) } returns "12"
        every { storage.get(SecureStorage.KEY_HOME_RECENT_TTL_MINUTES) } returns "5"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2(any(), any(), any(), any()) } returns buildAlbumListResponse(emptyList())
        coEvery { trackDao.getRecentlyPlayed(any()) } returns emptyList()
        coEvery { playlistDao.getAll() } returns emptyList()
        val metadataDaoLocal: CachedMetadataDao = mockk(relaxed = true)
        coEvery { metadataDaoLocal.getAllArtists() } returns emptyList()
        coEvery { metadataDaoLocal.getAlbumsByIds(listOf("cached-1")) } returns listOf(
            CachedAlbumEntity(id = "cached-1", name = "Cached Recent", artist = "A", coverArt = "c"),
        )
        val metadataSync = mockk<MetadataSyncWorker>(relaxed = true)
        every { metadataSync.homeRecentRevision } returns MutableStateFlow(0L)
        every { metadataSync.homeRecentIds() } returns listOf("cached-1")
        every { metadataSync.homeRecentFetchedMs() } returns System.currentTimeMillis()

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDaoLocal,
                metadataSync,
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.state.first { it.randomAlbums.isNotEmpty() }
        advanceUntilIdle()
        clearMocks(api, answers = false, recordedCalls = true)

        // Capture Room query count after cold start before resume.
        coVerify(atLeast = 1) { metadataDaoLocal.getAlbumsByIds(listOf("cached-1")) }
        clearMocks(metadataDaoLocal, answers = false, recordedCalls = true)

        viewModel.onHomeResume()
        advanceUntilIdle()

        // Fresh TTL + same ids → no newest network and no Room re-paint (keeps ratings).
        coVerify(exactly = 0) { api.getAlbumList2("newest", 10, 0, any()) }
        coVerify(exactly = 0) { metadataDaoLocal.getAlbumsByIds(any()) }
    }

    @Test
    fun `fresh TTL resume preserves API rating without Room repaint`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_SYNC_INTERVAL_HOURS) } returns "12"
        every { storage.get(SecureStorage.KEY_HOME_RECENT_TTL_MINUTES) } returns "5"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        val rated = listOf(
            mapOf<String, Any?>(
                "id" to "ral-resume",
                "name" to "Rated Resume",
                "artist" to "A",
                "userRating" to 4,
            ),
        )
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(rated)
        val metadataDaoLocal: CachedMetadataDao = mockk(relaxed = true)
        coEvery { metadataDaoLocal.getAlbumsByIds(listOf("ral-resume")) } returns listOf(
            CachedAlbumEntity(id = "ral-resume", name = "Rated Resume", artist = "A"),
        )
        val metadataSync = mockk<MetadataSyncWorker>(relaxed = true)
        every { metadataSync.homeRecentRevision } returns MutableStateFlow(0L)
        every { metadataSync.homeRecentIds() } returnsMany listOf(emptyList(), listOf("ral-resume"))
        every { metadataSync.homeRecentFetchedMs() } returnsMany listOf(0L, System.currentTimeMillis())
        every { metadataSync.syncNowAsync(any(), any(), any()) } returns null

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDaoLocal,
                metadataSync,
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.state.first { it.randomAlbums.isNotEmpty() && it.randomAlbums[0].rating == 4 }
        advanceUntilIdle()
        every { metadataSync.homeRecentIds() } returns listOf("ral-resume")
        every { metadataSync.homeRecentFetchedMs() } returns System.currentTimeMillis()
        clearMocks(metadataDaoLocal, api, answers = false, recordedCalls = true)

        viewModel.onHomeResume()
        advanceUntilIdle()

        assertEquals(4, viewModel.state.value.randomAlbums[0].rating)
        coVerify(exactly = 0) { metadataDaoLocal.getAlbumsByIds(any()) }
        coVerify(exactly = 0) { api.getAlbumList2("newest", 10, 0, any()) }
    }

    @Test
    fun `home recent revision same ids preserves rating`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_SYNC_INTERVAL_HOURS) } returns "12"
        every { storage.get(SecureStorage.KEY_HOME_RECENT_TTL_MINUTES) } returns "5"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        val rated = listOf(
            mapOf<String, Any?>(
                "id" to "ral-1",
                "name" to "Rated Album",
                "artist" to "A",
                "userRating" to 5,
            ),
        )
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(rated)
        val metadataDaoLocal: CachedMetadataDao = mockk(relaxed = true)
        coEvery { metadataDaoLocal.getAlbumsByIds(listOf("ral-1")) } returns listOf(
            CachedAlbumEntity(id = "ral-1", name = "Rated Album", artist = "A"),
        )
        val homeRev = MutableStateFlow(0L)
        val metadataSync = mockk<MetadataSyncWorker>(relaxed = true)
        every { metadataSync.homeRecentRevision } returns homeRev
        every { metadataSync.homeRecentIds() } returnsMany listOf(emptyList(), listOf("ral-1"), listOf("ral-1"))
        every { metadataSync.homeRecentFetchedMs() } returns 0L
        every { metadataSync.syncNowAsync(any(), any(), any()) } returns null
        every { metadataSync.writeHomeRecentSnapshot(any()) } answers { homeRev.value = homeRev.value + 1 }

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDaoLocal,
                metadataSync,
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.state.first { it.randomAlbums.isNotEmpty() && it.randomAlbums[0].rating == 5 }
        advanceUntilIdle()

        // Self-bump already fired via writeHomeRecentSnapshot; rating must remain.
        assertEquals(5, viewModel.state.value.randomAlbums[0].rating)

        // Explicit same-id revision bump must not strip rating.
        every { metadataSync.homeRecentIds() } returns listOf("ral-1")
        homeRev.value = homeRev.value + 1
        advanceUntilIdle()
        assertEquals(5, viewModel.state.value.randomAlbums[0].rating)
        assertEquals("Rated Album", viewModel.state.value.randomAlbums[0].name)
    }

    @Test
    fun `home recent revision new ids repaints from room`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_SYNC_INTERVAL_HOURS) } returns "12"
        every { storage.get(SecureStorage.KEY_HOME_RECENT_TTL_MINUTES) } returns "5"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2(any(), any(), any(), any()) } returns buildAlbumListResponse(emptyList())
        val metadataDaoLocal: CachedMetadataDao = mockk(relaxed = true)
        coEvery { metadataDaoLocal.getAlbumsByIds(listOf("old-1")) } returns listOf(
            CachedAlbumEntity(id = "old-1", name = "Old", artist = "A"),
        )
        coEvery { metadataDaoLocal.getAlbumsByIds(listOf("new-1")) } returns listOf(
            CachedAlbumEntity(id = "new-1", name = "New From Sync", artist = "B"),
        )
        val homeRev = MutableStateFlow(0L)
        val metadataSync = mockk<MetadataSyncWorker>(relaxed = true)
        every { metadataSync.homeRecentRevision } returns homeRev
        every { metadataSync.homeRecentIds() } returns listOf("old-1")
        every { metadataSync.homeRecentFetchedMs() } returns System.currentTimeMillis()

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDaoLocal,
                metadataSync,
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.state.first { it.randomAlbums.any { a -> a.id == "old-1" } }
        advanceUntilIdle()

        every { metadataSync.homeRecentIds() } returns listOf("new-1")
        homeRev.value = homeRev.value + 1
        advanceUntilIdle()

        assertEquals("new-1", viewModel.state.value.randomAlbums[0].id)
        assertEquals("New From Sync", viewModel.state.value.randomAlbums[0].name)
        coVerify(exactly = 0) { api.getAlbumList2("newest", 10, 0, any()) }
    }

    @Test
    fun `home recent revision merges prior ratings by id`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_SYNC_INTERVAL_HOURS) } returns "12"
        every { storage.get(SecureStorage.KEY_HOME_RECENT_TTL_MINUTES) } returns "5"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        val rated = listOf(
            mapOf<String, Any?>(
                "id" to "keep-1",
                "name" to "Keep Rated",
                "artist" to "A",
                "userRating" to 4,
            ),
        )
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(rated)
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        val metadataDaoLocal: CachedMetadataDao = mockk(relaxed = true)
        coEvery { metadataDaoLocal.getAlbumsByIds(listOf("keep-1")) } returns listOf(
            CachedAlbumEntity(id = "keep-1", name = "Keep Rated", artist = "A"),
        )
        val homeRev = MutableStateFlow(0L)
        val metadataSync = mockk<MetadataSyncWorker>(relaxed = true)
        every { metadataSync.homeRecentRevision } returns homeRev
        every { metadataSync.homeRecentIds() } returnsMany listOf(emptyList(), listOf("keep-1"))
        every { metadataSync.homeRecentFetchedMs() } returns 0L
        every { metadataSync.syncNowAsync(any(), any(), any()) } returns null
        every { metadataSync.writeHomeRecentSnapshot(any()) } answers {
            every { metadataSync.homeRecentIds() } returns listOf("keep-1")
            homeRev.value = homeRev.value + 1
        }

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDaoLocal,
                metadataSync,
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.state.first { it.randomAlbums.any { a -> a.id == "keep-1" && a.rating == 4 } }
        advanceUntilIdle()
        assertEquals(4, viewModel.state.value.randomAlbums[0].rating)

        // External sync revision with same id — Room row has no rating; merge keeps API star.
        homeRev.value = homeRev.value + 1
        advanceUntilIdle()
        assertEquals(4, viewModel.state.value.randomAlbums[0].rating)
        assertEquals("Keep Rated", viewModel.state.value.randomAlbums[0].name)
    }

    @Test
    fun `loadRecentlyAddedHome single-flight skips concurrent resume`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_SYNC_INTERVAL_HOURS) } returns "12"
        every { storage.get(SecureStorage.KEY_HOME_RECENT_TTL_MINUTES) } returns "5"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val albums = listOf(
            mapOf<String, Any?>("id" to "sf-1", "name" to "Single Flight", "artist" to "A"),
        )
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } coAnswers {
            gate.await()
            buildAlbumListResponse(albums)
        }
        val metadataSync = mockk<MetadataSyncWorker>(relaxed = true)
        every { metadataSync.homeRecentRevision } returns MutableStateFlow(0L)
        every { metadataSync.homeRecentIds() } returns emptyList()
        every { metadataSync.homeRecentFetchedMs() } returns 0L
        every { metadataSync.syncNowAsync(any(), any(), any()) } returns null

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataSync,
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        // Start init fetch (hits gate) without advancing virtual time into withTimeout.
        testDispatcher.scheduler.runCurrent()
        viewModel.onHomeResume()
        testDispatcher.scheduler.runCurrent()
        // Second call must tryLock-fail before API; only one in-flight await.
        coVerify(exactly = 1) { api.getAlbumList2("newest", 10, 0, any()) }

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("sf-1", viewModel.state.value.randomAlbums.firstOrNull()?.id)
        coVerify(exactly = 1) { api.getAlbumList2("newest", 10, 0, any()) }
    }

    @Test
    fun `loadRecentlyPlayed returns cached tracks`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())

        val cachedTracks = listOf(
            TrackEntity(id = "t1", title = "Cached Track", durationSeconds = 200, playCount = 5),
            TrackEntity(id = "t2", title = "Another Cached", durationSeconds = 180, playCount = 3),
        )
        coEvery { trackDao.getRecentlyPlayed(20) } returns cachedTracks

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        val state = viewModel.state.first { it.recentlyPlayed.isNotEmpty() }

        assertEquals(2, state.recentlyPlayed.size)
        assertEquals("t1", state.recentlyPlayed[0].id)
        assertEquals("Cached Track", state.recentlyPlayed[0].title)
    }

    @Test
    fun `connect updates credentials and reloads`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"

        val artistMaps = listOf(
            mapOf<String, Any?>("id" to "a1", "name" to "Artist One", "coverArt" to null, "albumCount" to 1),
        )
        coEvery { api.getArtists(any()) } returns buildArtistResponse(artistMaps)
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { trackDao.getRecentlyPlayed(any()) } returns emptyList()

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )

        // Credentials come from SecureStorage / ServerConfigStore — reload library.
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "newuser"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "newpass"
        viewModel.loadArtists()
        viewModel.loadAlbums()
        viewModel.loadRandomAlbums()

        val state = viewModel.state.first { !it.isLoading && it.artists.isNotEmpty() }
        assertEquals("Artist One", state.artists[0].name)

        coVerify(atLeast = 1) { api.getArtists(any()) }
        coVerify(atLeast = 1) { api.getAlbumList2("newest", 50, 0, any()) }
        coVerify(atLeast = 1) { api.getAlbumList2("newest", 10, 0, any()) }
    }

    @Test
    fun `recentlyPlayed is empty when no tracks played`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { trackDao.getRecentlyPlayed(20) } returns emptyList()
        coEvery { genreDao.getAllByPopularity() } returns emptyList()
        coEvery { genreDao.getRecentlyPlayedGenres() } returns emptyList()

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        val state = viewModel.state.first { !it.isLoading }

        assertTrue(state.recentlyPlayed.isEmpty())
    }

    @Test
    fun `refreshRecentlyPlayed re-queries DAO`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { genreDao.getAllByPopularity() } returns emptyList()
        coEvery { genreDao.getRecentlyPlayedGenres() } returns emptyList()

        // First call returns empty, second returns data
        coEvery { trackDao.getRecentlyPlayed(20) } returns emptyList() andThen listOf(
            TrackEntity(id = "new", title = "New Track", durationSeconds = 300, playCount = 1),
        )

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        var state = viewModel.state.first { !it.isLoading }
        assertTrue(state.recentlyPlayed.isEmpty())

        viewModel.refreshRecentlyPlayed()
        state = viewModel.state.first { it.recentlyPlayed.isNotEmpty() }
        assertEquals(1, state.recentlyPlayed.size)
        assertEquals("New Track", state.recentlyPlayed[0].title)
    }

    @Test
    fun `recently played tracks include artist field`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { genreDao.getAllByPopularity() } returns emptyList()
        coEvery { genreDao.getRecentlyPlayedGenres() } returns emptyList()

        val tracks = listOf(
            TrackEntity(id = "t1", title = "Song", artist = "Band", durationSeconds = 240, playCount = 3),
            TrackEntity(id = "t2", title = "Song 2", artist = null, durationSeconds = 180, playCount = 1),
        )
        coEvery { trackDao.getRecentlyPlayed(20) } returns tracks

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        val state = viewModel.state.first { it.recentlyPlayed.isNotEmpty() }

        assertEquals(2, state.recentlyPlayed.size)
        assertEquals("Band", state.recentlyPlayed[0].artist)
        assertNull(state.recentlyPlayed[1].artist)
    }

    @Test
    fun `loadGenres populates genres from recently played tracks`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { trackDao.getRecentlyPlayed(20) } returns emptyList()

        coEvery { genreDao.getRecentlyPlayedGenres() } returns listOf("Rock", "Jazz", "Blues")
        coEvery { genreDao.getAllByPopularity() } returns emptyList()

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadGenres()
        val state = viewModel.state.first { it.genres.isNotEmpty() }

        assertEquals(listOf("Rock", "Jazz", "Blues"), state.genres)
    }

    @Test
    fun `loadGenres pads a single recent genre from popularity`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { trackDao.getRecentlyPlayed(20) } returns emptyList()

        coEvery { genreDao.getRecentlyPlayedGenres() } returns listOf("Ambient")
        coEvery { genreDao.getAllByPopularity() } returns listOf(
            GenreEntity(name = "Rock", songCount = 20),
            GenreEntity(name = "Ambient", songCount = 4),
            GenreEntity(name = "Jazz", songCount = 3),
        )

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadGenres()
        val state = viewModel.state.first { it.genres.size >= 2 }

        assertEquals(listOf("Ambient", "Rock", "Jazz"), state.genres)
    }

    // ── Radio stations tests ───────────────────────────────────────────────

    @Test
    fun `loadRadioStations populates state from API`() = runTest {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { trackDao.getRecentlyPlayed(20) } returns emptyList()
        coEvery { api.getUser(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "user" to mapOf("username" to "user", "adminRole" to false),
            ),
        )
        coEvery { api.getInternetRadioStations(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "internetRadioStations" to mapOf(
                    "internetRadioStation" to listOf(
                        mapOf(
                            "id" to "r1",
                            "name" to "Synthwave FM",
                            "streamUrl" to "https://stream.example.com/128",
                            "homePageUrl" to "https://example.com",
                        ),
                    ),
                ),
            ),
        )

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadRadioStations()
        val state = viewModel.state.first { it.radioStations.isNotEmpty() }

        assertEquals(1, state.radioStations.size)
        assertEquals("Synthwave FM", state.radioStations[0].name)
        assertEquals("https://stream.example.com/128", state.radioStations[0].streamUrl)
        assertFalse(state.isAdmin)
    }

    @Test
    fun `loadRadioStations handles empty response`() = runTest {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { trackDao.getRecentlyPlayed(20) } returns emptyList()
        coEvery { api.getUser(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "user" to mapOf("adminRole" to true),
            ),
        )
        coEvery { api.getInternetRadioStations(any()) } returns mapOf(
            "subsonic-response" to mapOf("internetRadioStations" to emptyMap<String, Any>()),
        )

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadRadioStations()
        advanceUntilIdle()

        assertTrue(viewModel.state.value.radioStations.isEmpty())
        assertTrue(viewModel.state.value.isAdmin)
    }

    @Test
    fun `loadRadioStations handles API failure gracefully`() = runTest {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { trackDao.getRecentlyPlayed(20) } returns emptyList()
        coEvery { api.getUser(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "user" to mapOf("adminRole" to false),
            ),
        )
        coEvery { api.getInternetRadioStations(any()) } throws RuntimeException("Network error")

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadRadioStations()
        advanceUntilIdle()

        // Should not crash, radioStations remains empty
        assertTrue(viewModel.state.value.radioStations.isEmpty())
    }

    @Test
    fun `loadRadioStations populates radio stations on success`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { trackDao.getRecentlyPlayed(20) } returns emptyList()
        coEvery { api.getUser(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "user" to mapOf("adminRole" to "true"),
            ),
        )
        coEvery { api.getInternetRadioStations(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "internetRadioStations" to mapOf(
                    "internetRadioStation" to listOf(
                        mapOf(
                            "id" to "r1",
                            "name" to "Jazz FM",
                            "streamUrl" to "http://jazz.fm/stream",
                            "homePageUrl" to "http://jazz.fm",
                        ),
                        mapOf("id" to "r2", "name" to "Rock Radio", "streamUrl" to "http://rock.radio/stream"),
                    ),
                ),
            ),
        )

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadRadioStations()
        advanceUntilIdle()

        val stations = viewModel.state.value.radioStations
        assertEquals(2, stations.size)
        assertEquals("Jazz FM", stations[0].name)
        assertEquals("http://jazz.fm/stream", stations[0].streamUrl)
        assertEquals("http://jazz.fm", stations[0].homePageUrl)
        assertEquals("r1", stations[0].id)
        assertTrue(viewModel.state.value.isAdmin)
    }

    @Test
    fun `createRadioStation reloads list and sets success`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.createInternetRadioStation(any(), any(), any(), any()) } returns mapOf(
            "subsonic-response" to mapOf("status" to "ok"),
        )
        coEvery { api.getInternetRadioStations(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "internetRadioStations" to mapOf(
                    "internetRadioStation" to listOf(
                        mapOf(
                            "id" to "r-new",
                            "name" to "New FM",
                            "streamUrl" to "https://new.fm/stream",
                        ),
                    ),
                ),
            ),
        )
        val favorites = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        viewModel = LibraryViewModel(
            api, trackDao, genreDao, genreMixDao, playlistDao,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true),
            downloadManager, storage, playbackManager,
            mockk(relaxed = true), favorites, mockk(relaxed = true),
            dailyMixRepository = dailyMixRepository,
            userCoverLibrary = mockk(relaxed = true),
            genreCoverRepository = mockk(relaxed = true),
            ioDispatcher = testDispatcher,
        )

        viewModel.createRadioStation("New FM", "https://new.fm/stream", "https://new.fm")
        advanceUntilIdle()

        coVerify {
            api.createInternetRadioStation(
                any(),
                streamUrl = "https://new.fm/stream",
                name = "New FM",
                homepageUrl = "https://new.fm",
            )
        }
        assertTrue(viewModel.state.value.radioMutationSuccess)
        assertNull(viewModel.state.value.radioMutationError)
        assertEquals(1, viewModel.state.value.radioStations.size)
        assertEquals("New FM", viewModel.state.value.radioStations[0].name)
    }

    @Test
    fun `createRadioStation maps error 50 to admin message`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.createInternetRadioStation(any(), any(), any(), any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "failed",
                "error" to mapOf("code" to 50, "message" to "User is not authorized"),
            ),
        )
        viewModel = LibraryViewModel(
            api, trackDao, genreDao, genreMixDao, playlistDao,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true),
            downloadManager, storage, playbackManager,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            dailyMixRepository = dailyMixRepository,
            userCoverLibrary = mockk(relaxed = true),
            genreCoverRepository = mockk(relaxed = true),
            ioDispatcher = testDispatcher,
        )

        viewModel.createRadioStation("X", "https://x.example/stream")
        advanceUntilIdle()

        assertFalse(viewModel.state.value.radioMutationSuccess)
        assertEquals(
            "Admin privileges required to manage radio stations",
            viewModel.state.value.radioMutationError,
        )
    }

    @Test
    fun `deleteRadioStation cleans bookmark and reloads`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.deleteInternetRadioStation(any(), "r1") } returns mapOf(
            "subsonic-response" to mapOf("status" to "ok"),
        )
        coEvery { api.getInternetRadioStations(any()) } returns mapOf(
            "subsonic-response" to mapOf("internetRadioStations" to emptyMap<String, Any>()),
        )
        val favorites = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        viewModel = LibraryViewModel(
            api, trackDao, genreDao, genreMixDao, playlistDao,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true),
            downloadManager, storage, playbackManager,
            mockk(relaxed = true), favorites, mockk(relaxed = true),
            dailyMixRepository = dailyMixRepository,
            userCoverLibrary = mockk(relaxed = true),
            genreCoverRepository = mockk(relaxed = true),
            ioDispatcher = testDispatcher,
        )

        viewModel.deleteRadioStation("r1")
        advanceUntilIdle()

        coVerify { api.deleteInternetRadioStation(any(), "r1") }
        coVerify { favorites.unbookmarkRadio("r1") }
        assertTrue(viewModel.state.value.radioMutationSuccess)
        assertTrue(viewModel.state.value.radioStations.isEmpty())
    }

    @Test
    fun `updateRadioStation calls API and reloads`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.updateInternetRadioStation(any(), any(), any(), any(), any()) } returns mapOf(
            "subsonic-response" to mapOf("status" to "ok"),
        )
        coEvery { api.getInternetRadioStations(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "internetRadioStations" to mapOf(
                    "internetRadioStation" to mapOf(
                        "id" to "r1",
                        "name" to "Renamed",
                        "streamUrl" to "https://renamed.example/stream",
                    ),
                ),
            ),
        )
        viewModel = LibraryViewModel(
            api, trackDao, genreDao, genreMixDao, playlistDao,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true),
            downloadManager, storage, playbackManager,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            dailyMixRepository = dailyMixRepository,
            userCoverLibrary = mockk(relaxed = true),
            genreCoverRepository = mockk(relaxed = true),
            ioDispatcher = testDispatcher,
        )

        viewModel.updateRadioStation("r1", "Renamed", "https://renamed.example/stream")
        advanceUntilIdle()

        coVerify {
            api.updateInternetRadioStation(
                any(),
                id = "r1",
                streamUrl = "https://renamed.example/stream",
                name = "Renamed",
                homepageUrl = null,
            )
        }
        assertEquals("Renamed", viewModel.state.value.radioStations.single().name)
        assertTrue(viewModel.state.value.radioMutationSuccess)
    }

    @Test
    fun `parseAdminRole accepts boolean string and number`() {
        assertTrue(parseAdminRole(true))
        assertTrue(parseAdminRole("true"))
        assertTrue(parseAdminRole(1))
        assertFalse(parseAdminRole(false))
        assertFalse(parseAdminRole("false"))
        assertFalse(parseAdminRole(null))
        assertFalse(parseAdminRole(0))
    }

    // ── New methods: searchAlbums, searchArtists, importPlaylist, loadServerPlaylists ──

    @Test
    fun `searchAlbums queries metadataDao and updates state`() = runTest {
        val metadataDao: com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao = mockk(relaxed = true)
        val albums = listOf(
            com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity(id = "al-1", name = "Abbey Road", artist = "Beatles"),
        )
        coEvery { metadataDao.searchAlbums("Abbey") } returns albums

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                metadataDao,
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.searchAlbums("Abbey")
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(0, state.albums.size)
        assertEquals(1, state.albumSearchResults?.size)
        assertEquals("Abbey Road", state.albumSearchResults!![0].name)
    }

    @Test
    fun `clearAlbumSearch restores browse without reload`() = runTest {
        val metadataDao: com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao = mockk(relaxed = true)
        val browse = listOf(
            com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity(id = "a0", name = "Browse Album", artist = "X"),
        )
        val hit = listOf(
            com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity(id = "a1", name = "Abbey Road", artist = "Beatles"),
        )
        coEvery { metadataDao.getAlbumsPaged(any(), any()) } returns browse
        coEvery { metadataDao.searchAlbums("Abbey") } returns hit

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDao,
                mockk(relaxed = true),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadAlphaAlbums()
        advanceUntilIdle()
        assertEquals(1, viewModel.state.value.albums.size)
        assertEquals("Browse Album", viewModel.state.value.albums[0].name)

        viewModel.searchAlbums("Abbey")
        advanceUntilIdle()
        assertEquals(1, viewModel.state.value.albums.size)
        assertEquals("Browse Album", viewModel.state.value.albums[0].name)
        assertEquals("Abbey Road", viewModel.state.value.albumSearchResults!![0].name)

        viewModel.clearAlbumSearch()
        advanceUntilIdle()
        assertNull(viewModel.state.value.albumSearchResults)
        assertEquals(1, viewModel.state.value.albums.size)
        assertEquals("Browse Album", viewModel.state.value.albums[0].name)
        coVerify(atLeast = 1) { metadataDao.getAlbumsPaged(any(), any()) }
    }

    @Test
    fun `searchArtists queries metadataDao and updates state`() = runTest {
        val metadataDao: com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao = mockk(relaxed = true)
        val artists = listOf(
            com.lucasdss.ftpmusic.app.data.db.CachedArtistEntity(id = "ar-1", name = "Adele"),
        )
        coEvery { metadataDao.searchArtists("Ade") } returns artists

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                metadataDao,
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.searchArtists("Ade")
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(0, state.artists.size)
        assertEquals(1, state.artistSearchResults?.size)
        assertEquals("Adele", state.artistSearchResults!![0].name)
    }

    @Test
    fun `importPlaylist saves playlist metadata entries and tracks to DB`() = runTest {
        val playlistRepo: PlaylistRepository = mockk(relaxed = true)
        coEvery { playlistRepo.importPlaylist("pl-import") } returns Unit

        // Need a fresh ViewModel with the specific playlistRepo mock
        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                playlistRepo,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.importPlaylist("pl-import")
        advanceUntilIdle()

        coVerify { playlistRepo.importPlaylist("pl-import") }
    }

    @Test
    fun `loadPlaylists shows local DB playlists only`() = runTest {
        val local = listOf(
            com.lucasdss.ftpmusic.app.data.db.PlaylistEntity(
                id = "pl-1",
                name = "My Mix",
                trackCount = 12,
                coverArt = "ca-1",
            ),
            com.lucasdss.ftpmusic.app.data.db.PlaylistEntity(id = "pl-2", name = "Favorites", trackCount = 8),
        )
        coEvery { playlistDao.getAll() } returns local
        coEvery { playlistDao.getEntries(any()) } returns emptyList()
        coEvery { trackDao.getTracksByIds(any()) } returns emptyList()

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadPlaylists()
        advanceUntilIdle()

        val playlists = viewModel.state.value.playlists
        assertEquals(2, playlists.size)
        assertEquals("My Mix", playlists[0].name)
        assertEquals("pl-1", playlists[0].id)
        assertEquals(12, playlists[0].trackCount)
        assertEquals("Favorites", playlists[1].name)
    }

    @Test
    fun `createPlaylist saves locally immediately and enqueues sync`() = runTest {
        val playlistRepo: PlaylistRepository = mockk(relaxed = true)
        coEvery { playlistRepo.createPlaylist("My New Playlist") } returns "new-temp-id"

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                playlistRepo,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.createPlaylist("My New Playlist")
        advanceUntilIdle()

        coVerify { playlistRepo.createPlaylist("My New Playlist") }
        assertEquals("My New Playlist", viewModel.state.value.playlists[0].name)
        assertTrue(viewModel.state.value.playlistCreated)
    }

    @Test
    fun `loadPlaylists returns empty when no local playlists`() = runTest {
        coEvery { playlistDao.getAll() } returns emptyList()

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadPlaylists()
        advanceUntilIdle()

        assertTrue(viewModel.state.value.playlists.isEmpty())
    }

    @Test
    fun `loadPlaylists does NOT call API`() = runTest {
        coEvery { playlistDao.getAll() } returns emptyList()

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadPlaylists()
        advanceUntilIdle()

        coVerify(exactly = 0) { api.getPlaylists(any()) }
    }

    @Test
    fun `loadServerPlaylists filters out already-imported`() = runTest {
        val playlistRepo: PlaylistRepository = mockk(relaxed = true)
        coEvery { playlistRepo.loadServerPlaylists() } returns listOf(
            PlaylistView(id = "server-2", name = "Server Only", trackCount = 10),
        )

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                playlistRepo,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadServerPlaylists()
        advanceUntilIdle()

        val serverList =
            (viewModel.serverPlaylistPickerState.value as ServerPlaylistPickerState.Ready).playlists
        assertEquals(1, serverList.size)
        assertEquals("Server Only", serverList[0].name)
        assertEquals("server-2", serverList[0].id)

        coEvery { playlistRepo.loadServerPlaylists() } throws RuntimeException("offline")
        viewModel.loadServerPlaylists()
        advanceUntilIdle()
        assertTrue(viewModel.serverPlaylistPickerState.value is ServerPlaylistPickerState.Failed)
    }

    @Test
    fun `resyncAll does NOT overwrite local playlists with server data`() = runTest {
        val localPlaylists = listOf(
            com.lucasdss.ftpmusic.app.data.db.PlaylistEntity(id = "local-1", name = "My Mix", trackCount = 5),
        )
        coEvery { playlistDao.getAll() } returns localPlaylists
        coEvery { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        coEvery { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadPlaylists()
        advanceUntilIdle()
        assertEquals(1, viewModel.state.value.playlists.size)

        viewModel.resyncAll()
        advanceUntilIdle()

        // resyncAll should NOT call getPlaylists (local-first — no server override)
        coVerify(exactly = 0) { api.getPlaylists(any()) }
        // Local playlists remain unchanged after resync
        assertEquals(1, viewModel.state.value.playlists.size)
        assertEquals("My Mix", viewModel.state.value.playlists[0].name)
    }

    // ── Alpha Albums DB-first ────────────────────────────────────────────────

    @Test
    fun `loadAlphaAlbums loads from cached_albums DB first`() = runTest {
        val metadataDao: com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao = mockk(relaxed = true)
        val cachedAlbums = listOf(
            com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity(
                id = "al-1",
                name = "Abbey Road",
                artist = "The Beatles",
                year = 1969,
                coverArt = "ca-1",
                songCount = 17,
            ),
            com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity(
                id = "al-2",
                name = "Back in Black",
                artist = "AC/DC",
                year = 1980,
                coverArt = "ca-2",
                songCount = 10,
            ),
        )
        coEvery { metadataDao.getAlbumsPaged(any(), any()) } returns cachedAlbums

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                metadataDao,
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadAlphaAlbums()
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(2, state.albums.size)
        assertEquals("Abbey Road", state.albums[0].name)
        assertEquals("Back in Black", state.albums[1].name)
        // alphaLetters scrubber removed — field stays empty default
        assertTrue(state.alphaLetters.isEmpty())
        coVerify(atLeast = 1) { metadataDao.getAlbumsPaged(any(), any()) }
    }

    @Test
    fun `loadMoreAlbums is a no-op after loadAlphaAlbums`() = runTest {
        val metadataDao: com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao = mockk(relaxed = true)
        val cachedAlbums = listOf(
            com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity(
                id = "al-1",
                name = "Abbey Road",
                artist = "The Beatles",
                year = 1969,
                coverArt = "ca-1",
                songCount = 17,
            ),
        )
        coEvery { metadataDao.getAlbumsPaged(any(), any()) } returns cachedAlbums
        coEvery { api.getAlbumList2(any(), any(), any(), any()) } returns buildAlbumListResponse(emptyList())

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDao,
                mockk(relaxed = true),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadAlphaAlbums()
        advanceUntilIdle()
        val sizeBefore = viewModel.state.value.albums.size
        clearMocks(api, answers = false, recordedCalls = true)

        viewModel.loadMoreAlbums()
        advanceUntilIdle()

        assertEquals(sizeBefore, viewModel.state.value.albums.size)
        coVerify(exactly = 0) { api.getAlbumList2("newest", any(), any(), any()) }
    }

    @Test
    fun `loadAlphaAlbums emits empty state when cache is empty`() = runTest {
        val metadataDao: com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao = mockk(relaxed = true)
        coEvery { metadataDao.getAlbumsPaged(any(), any()) } returns emptyList()

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                metadataDao,
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        // Seed a stale dump then clear via empty alpha page.
        viewModel.state.value // touch
        viewModel.loadAlphaAlbums()
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(0, state.albums.size)
        assertEquals(0, state.alphaLetters.size)
    }

    @Test
    fun `loadAlbums does not stomp albums after loadAlphaAlbums`() = runTest {
        val metadataDao: com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao = mockk(relaxed = true)
        val page = listOf(
            com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity(id = "a1", name = "Alpha One", artist = "A"),
        )
        val dump = listOf(
            com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity(id = "z9", name = "Dump Album", artist = "Z"),
        )
        coEvery { metadataDao.getAlbumsPaged(any(), any()) } returns page
        coEvery { metadataDao.getAllAlbums() } returns dump

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDao,
                mockk(relaxed = true),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadAlphaAlbums()
        advanceUntilIdle()
        assertEquals("Alpha One", viewModel.state.value.albums.single().name)

        viewModel.loadAlbums()
        advanceUntilIdle()
        assertEquals(1, viewModel.state.value.albums.size)
        assertEquals("Alpha One", viewModel.state.value.albums.single().name)
    }

    @Test
    fun `loadMoreAlphaAlbums appends next page`() = runTest {
        val metadataDao: com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao = mockk(relaxed = true)
        val page1 = (1..LibraryPaging.ALPHA_PAGE_SIZE).map { i ->
            com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity(
                id = "a$i",
                name = "Album $i",
                artist = "A",
            )
        }
        val page2 = listOf(
            com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity(id = "a-next", name = "Next", artist = "B"),
        )
        coEvery { metadataDao.getAlbumsPaged(LibraryPaging.ALPHA_PAGE_SIZE, 0) } returns page1
        coEvery {
            metadataDao.getAlbumsPaged(LibraryPaging.ALPHA_PAGE_SIZE, LibraryPaging.ALPHA_PAGE_SIZE)
        } returns page2
        coEvery { api.getAlbumList2(any(), any(), any(), any()) } returns buildAlbumListResponse(emptyList())

        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                metadataDao,
                mockk(relaxed = true),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )
        viewModel.loadAlphaAlbums()
        advanceUntilIdle()
        assertEquals(LibraryPaging.ALPHA_PAGE_SIZE, viewModel.state.value.albums.size)

        viewModel.loadMoreAlphaAlbums()
        advanceUntilIdle()
        assertEquals(LibraryPaging.ALPHA_PAGE_SIZE + 1, viewModel.state.value.albums.size)
        assertEquals("Next", viewModel.state.value.albums.last().name)
    }

    // ── Custom Daily Mix cards (v47) ───────────────────────────────────────

    private fun idleWorker(): com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker {
        val w = mockk<com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker>(relaxed = true)
        every { w.status } returns kotlinx.coroutines.flow.MutableStateFlow(
            com.lucasdss.ftpmusic.app.data.db.SyncStatus(),
        )
        return w
    }

    private fun mixVm(
        repo: com.lucasdss.ftpmusic.app.data.repository.DailyMixRepository,
        worker: com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker = idleWorker(),
    ): LibraryViewModel = LibraryViewModel(
        api, trackDao, genreDao, genreMixDao, playlistDao,
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        metadataDao,
        worker,
        downloadManager, storage, playbackManager,
        mockk<OfflineModeManager>(relaxed = true),
        mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true),
        mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true),
        repo,
        mockk(relaxed = true), // userCoverLibrary
        mockk(relaxed = true), // genreCoverRepository
        ioDispatcher = testDispatcher,
    )

    private fun stubVisibleRockShelf() {
        coEvery { metadataDao.albumCount() } returns 1
        coEvery { dailyMixRepository.anyMixNeedsRegeneration() } returns false
        val today = java.time.LocalDate.now().toString()
        coEvery { genreMixDao.getActiveDailyMixesForRecipes(listOf(1L)) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.DailyMixEntity(
                id = 10,
                date = today,
                mixId = 1L,
                version = 1,
            ),
        )
        coEvery { genreMixDao.getDailyMixTrackCounts(listOf(10)) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.DailyMixTrackCount(mixId = 10, trackCount = 2),
        )
        coEvery { genreMixDao.getDailyMixCovers(10) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.CoverArtProjection("ca-1"),
        )
        coEvery { genreMixDao.getDailyMixPrimaryCoverMeta(10) } returns null
    }

    private fun rockMix(id: Long = 1L) = com.lucasdss.ftpmusic.app.data.repository.CustomMix(
        id = id,
        name = "Rock Mix",
        filters = com.lucasdss.ftpmusic.app.data.repository.MixFilters(genres = listOf("Rock")),
        autoCache = false,
        isDefault = true,
    )

    private fun generatedAll(
        produced: Int = 0,
        skippedFresh: Int = 0,
        emptyEligible: Int = 0,
    ): com.lucasdss.ftpmusic.app.data.repository.DailyMixRepository.GenerateAllResult =
        com.lucasdss.ftpmusic.app.data.repository.DailyMixRepository.GenerateAllResult(
            produced = produced,
            skippedFresh = skippedFresh,
            emptyEligible = emptyEligible,
        )

    @Test
    fun `loadDailyMixes keeps sticky cards when albumCount is zero`() = runTest(testDispatcher) {
        // DM-16: albumCount==0 must not wipe published/active cards.
        coEvery { metadataDao.albumCount() } returns 0
        coEvery { dailyMixRepository.getAll() } returns listOf(rockMix())
        coEvery { dailyMixRepository.anyMixNeedsRegeneration() } returns false
        val today = java.time.LocalDate.now().toString()
        coEvery { genreMixDao.getActiveDailyMixesForRecipes(listOf(1L)) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.DailyMixEntity(
                id = 10,
                date = today,
                mixId = 1L,
                version = 1,
            ),
        )
        coEvery { genreMixDao.getDailyMixTrackCounts(listOf(10)) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.DailyMixTrackCount(mixId = 10, trackCount = 2),
        )
        coEvery { genreMixDao.getDailyMixCovers(10) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.CoverArtProjection("ca-1"),
        )
        coEvery { genreMixDao.getDailyMixPrimaryCoverMeta(10) } returns null
        val vm = mixVm(dailyMixRepository)

        vm.loadDailyMixes()
        advanceUntilIdle()

        coVerify(exactly = 2) { dailyMixRepository.getAll() }
        assertEquals(1, vm.state.value.mixCards.size)
    }

    @Test
    fun `loadDailyMixes reads existing mixes without lazy generation`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1
        coEvery { dailyMixRepository.getAll() } returns listOf(rockMix())
        coEvery { dailyMixRepository.anyMixNeedsRegeneration() } returns false
        val today = java.time.LocalDate.now().toString()
        coEvery { genreMixDao.getActiveDailyMixesForRecipes(listOf(1L)) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.DailyMixEntity(
                id = 10,
                date = today,
                mixId = 1L,
                version = 2,
            ),
        )
        coEvery { genreMixDao.getDailyMixTrackCounts(listOf(10)) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.DailyMixTrackCount(mixId = 10, trackCount = 2),
        )
        coEvery { genreMixDao.getDailyMixCovers(10) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.CoverArtProjection("ca-1"),
        )
        coEvery { genreMixDao.getDailyMixPrimaryCoverMeta(10) } returns null
        val vm = mixVm(dailyMixRepository)

        vm.loadDailyMixes()
        advanceUntilIdle()

        coVerify(exactly = 0) {
            dailyMixRepository.generateAllOutcome(any(), any(), any(), any())
        }
        assertEquals(1, vm.state.value.mixCards.size)
        assertEquals("Rock Mix", vm.state.value.mixCards[0].name)
        assertEquals(2, vm.state.value.mixCards[0].songCount)
        assertEquals(listOf("ca-1"), vm.state.value.mixCards[0].coverArts)
        assertEquals(2, vm.state.value.mixCards[0].activeVersion)
    }

    @Test
    fun `loadDailyMixes keeps zero-track active cards sticky`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1
        coEvery { dailyMixRepository.getAll() } returns listOf(rockMix(1L), rockMix(2L).copy(name = "Empty Mix"))
        coEvery { dailyMixRepository.anyMixNeedsRegeneration() } returns false
        val today = java.time.LocalDate.now().toString()
        coEvery { genreMixDao.getActiveDailyMixesForRecipes(listOf(1L, 2L)) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.DailyMixEntity(id = 10, date = today, mixId = 1L),
            com.lucasdss.ftpmusic.app.data.db.DailyMixEntity(id = 20, date = today, mixId = 2L),
        )
        coEvery { genreMixDao.getDailyMixTrackCounts(listOf(10, 20)) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.DailyMixTrackCount(mixId = 10, trackCount = 1),
        )
        coEvery { genreMixDao.getDailyMixCovers(10) } returns emptyList()
        coEvery { genreMixDao.getDailyMixCovers(20) } returns emptyList()
        coEvery { genreMixDao.getDailyMixPrimaryCoverMeta(10) } returns null
        coEvery { genreMixDao.getDailyMixPrimaryCoverMeta(20) } returns null
        val vm = mixVm(dailyMixRepository)

        vm.loadDailyMixes()
        advanceUntilIdle()

        // DM-16 sticky: active pointer alone is enough — zero tracks stay visible.
        assertEquals(2, vm.state.value.mixCards.size)
        assertEquals(setOf(1L, 2L), vm.state.value.mixCards.map { it.id }.toSet())
        assertEquals(0, vm.state.value.mixCards.first { it.id == 2L }.songCount)
    }

    @Test
    fun `loadDailyMixes generates when no visible mixes exist`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1
        coEvery { dailyMixRepository.getAll() } returns listOf(rockMix())
        coEvery { dailyMixRepository.anyMixNeedsRegeneration() } returns true
        coEvery { genreMixDao.getActiveDailyMixesForRecipes(any()) } returns emptyList()
        coEvery {
            dailyMixRepository.generateAllOutcome(any(), false, false, any())
        } returns generatedAll(produced = 1)
        val vm = mixVm(dailyMixRepository)

        vm.loadDailyMixes()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            dailyMixRepository.generateAllOutcome(any(), false, false, any())
        }
        assertFalse(vm.state.value.isGeneratingMixes)
    }

    @Test
    fun `loadDailyMixes generates when some mixes lack a tracklist`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1
        coEvery { dailyMixRepository.getAll() } returns listOf(rockMix(1L), rockMix(2L).copy(name = "New Mix"))
        coEvery { dailyMixRepository.anyMixNeedsRegeneration() } returns false
        val today = java.time.LocalDate.now().toString()
        // Only mix 1 has an active tracklist → partial set must trigger generation.
        coEvery { genreMixDao.getActiveDailyMixesForRecipes(listOf(1L, 2L)) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.DailyMixEntity(id = 10, date = today, mixId = 1L),
        )
        coEvery { genreMixDao.getDailyMixTrackCounts(listOf(10)) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.DailyMixTrackCount(mixId = 10, trackCount = 1),
        )
        coEvery { genreMixDao.getDailyMixCovers(10) } returns emptyList()
        coEvery { genreMixDao.getDailyMixPrimaryCoverMeta(10) } returns null
        coEvery {
            dailyMixRepository.generateAllOutcome(any(), false, false, any())
        } returns generatedAll(produced = 1)
        val vm = mixVm(dailyMixRepository)

        vm.loadDailyMixes()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            dailyMixRepository.generateAllOutcome(any(), false, false, any())
        }
    }

    @Test
    fun `loadDailyMixes skips generation while worker sync is running`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1
        coEvery { dailyMixRepository.getAll() } returns listOf(rockMix())
        val worker = mockk<com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker>(relaxed = true)
        every { worker.status } returns kotlinx.coroutines.flow.MutableStateFlow(
            com.lucasdss.ftpmusic.app.data.db.SyncStatus(isRunning = true),
        )
        val vm = mixVm(dailyMixRepository, worker)

        vm.loadDailyMixes()
        advanceUntilIdle()

        coVerify(exactly = 0) { dailyMixRepository.generateAllOutcome(any(), any(), any()) }
    }

    @Test
    fun `loadDailyMixes does not retry same-day after an empty outcome`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1
        coEvery { dailyMixRepository.getAll() } returns listOf(rockMix())
        coEvery { dailyMixRepository.generateAllOutcome(any(), false, false, any()) } returns
            generatedAll(emptyEligible = 1)
        val vm = mixVm(dailyMixRepository)

        vm.loadDailyMixes()
        advanceUntilIdle()
        vm.loadDailyMixes()
        advanceUntilIdle()

        coVerify(exactly = 1) { dailyMixRepository.generateAllOutcome(any(), false, false, any()) }
    }

    @Test
    fun `loadDailyMixes retries when every mix was skipped as fresh`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1
        coEvery { dailyMixRepository.getAll() } returns listOf(rockMix())
        coEvery { dailyMixRepository.generateAllOutcome(any(), false, false, any()) } returns
            generatedAll(skippedFresh = 1)
        val vm = mixVm(dailyMixRepository)

        // A missing card with a still-fresh list is not an empty outcome: the
        // list can cross the age threshold later today, so a second load must
        // be allowed to retry (DM-14).
        vm.loadDailyMixes()
        advanceUntilIdle()
        vm.loadDailyMixes()
        advanceUntilIdle()

        coVerify(exactly = 2) { dailyMixRepository.generateAllOutcome(any(), false, false, any()) }
    }

    @Test
    fun `loadDailyMixes retries when fresh and empty outcomes are mixed`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1
        coEvery { dailyMixRepository.getAll() } returns listOf(rockMix(1L), rockMix(2L))
        coEvery { dailyMixRepository.generateAllOutcome(any(), false, false, any()) } returns
            generatedAll(skippedFresh = 1, emptyEligible = 1)
        val vm = mixVm(dailyMixRepository)

        vm.loadDailyMixes()
        advanceUntilIdle()
        vm.loadDailyMixes()
        advanceUntilIdle()

        coVerify(exactly = 2) { dailyMixRepository.generateAllOutcome(any(), false, false, any()) }
    }

    @Test
    fun `loadDailyMixes does not double generate when coordinator is busy`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1
        coEvery { dailyMixRepository.getAll() } returns listOf(rockMix())
        DailyMixGenerationCoordinator.tryBegin()
        val vm = mixVm(dailyMixRepository)

        vm.loadDailyMixes()
        advanceUntilIdle()

        coVerify(exactly = 0) { dailyMixRepository.generateAllOutcome(any(), any(), any()) }
    }

    @Test
    fun `refreshMix regenerates one mix and reloads`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1
        coEvery { dailyMixRepository.getAll() } returns emptyList()
        val vm = mixVm(dailyMixRepository)

        vm.refreshMix(5L)
        advanceUntilIdle()

        coVerify(exactly = 1) { dailyMixRepository.generateOne(5L, manual = true) }
        coVerify(atLeast = 1) { dailyMixRepository.getAll() }
    }

    @Test
    fun `refreshAllMixes regenerates all mixes manually`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1
        coEvery { dailyMixRepository.getAll() } returns emptyList()
        val vm = mixVm(dailyMixRepository)

        vm.refreshAllMixes()
        advanceUntilIdle()

        coVerify(exactly = 1) { dailyMixRepository.generateAll(any(), true, any()) }
    }

    @Test
    fun `recipe cover Flow patches mix card fixed cover without dropping cards`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1
        val recipes = MutableStateFlow(listOf(rockMix()))
        every { dailyMixRepository.observeAll() } returns recipes
        coEvery { dailyMixRepository.getAll() } answers { recipes.value }
        coEvery { dailyMixRepository.anyMixNeedsRegeneration() } returns false
        val today = java.time.LocalDate.now().toString()
        coEvery { genreMixDao.getActiveDailyMixesForRecipes(listOf(1L)) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.DailyMixEntity(
                id = 10,
                date = today,
                mixId = 1L,
                version = 1,
            ),
        )
        coEvery { genreMixDao.getDailyMixTrackCounts(listOf(10)) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.DailyMixTrackCount(mixId = 10, trackCount = 2),
        )
        coEvery { genreMixDao.getDailyMixCovers(10) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.CoverArtProjection("ca-1"),
        )
        coEvery { genreMixDao.getDailyMixPrimaryCoverMeta(10) } returns null
        val vm = mixVm(dailyMixRepository)

        vm.loadDailyMixes()
        advanceUntilIdle()
        assertEquals(1, vm.state.value.mixCards.size)
        assertEquals(null, vm.state.value.mixCards[0].fixedCoverValue)

        recipes.value = listOf(
            rockMix().copy(
                fixedCoverKind = com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind.NAVIDROME,
                fixedCoverValue = "al-picked",
            ),
        )
        advanceUntilIdle()

        assertEquals(1, vm.state.value.mixCards.size)
        assertEquals("Rock Mix", vm.state.value.mixCards[0].name)
        assertEquals(listOf("ca-1"), vm.state.value.mixCards[0].coverArts)
        assertEquals(2, vm.state.value.mixCards[0].songCount)
        assertEquals(
            com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind.NAVIDROME,
            vm.state.value.mixCards[0].fixedCoverKind,
        )
        assertEquals("al-picked", vm.state.value.mixCards[0].fixedCoverValue)
        coVerify(exactly = 1) { genreMixDao.getActiveDailyMixesForRecipes(listOf(1L)) }
        coVerify(exactly = 0) {
            dailyMixRepository.generateAllOutcome(any(), any(), any(), any())
        }
    }

    @Test
    fun `recipe cover Flow clear restores auto cover on existing cards`() = runTest(testDispatcher) {
        stubVisibleRockShelf()
        val pinned = rockMix().copy(
            fixedCoverKind = com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind.NAVIDROME,
            fixedCoverValue = "al-picked",
        )
        val recipes = MutableStateFlow(listOf(pinned))
        every { dailyMixRepository.observeAll() } returns recipes
        coEvery { dailyMixRepository.getAll() } answers { recipes.value }
        val vm = mixVm(dailyMixRepository)

        vm.loadDailyMixes()
        advanceUntilIdle()
        assertEquals("al-picked", vm.state.value.mixCards[0].fixedCoverValue)

        recipes.value = listOf(rockMix())
        advanceUntilIdle()

        assertEquals(1, vm.state.value.mixCards.size)
        assertEquals(null, vm.state.value.mixCards[0].fixedCoverKind)
        assertEquals(null, vm.state.value.mixCards[0].fixedCoverValue)
        assertEquals(listOf("Rock"), vm.state.value.mixCards[0].recipeGenres)
        assertEquals(listOf("ca-1"), vm.state.value.mixCards[0].coverArts)
        coVerify(exactly = 1) { genreMixDao.getActiveDailyMixesForRecipes(listOf(1L)) }
    }

    @Test
    fun `recipe Flow patches name and genres used by auto covers`() = runTest(testDispatcher) {
        stubVisibleRockShelf()
        val recipes = MutableStateFlow(listOf(rockMix()))
        every { dailyMixRepository.observeAll() } returns recipes
        coEvery { dailyMixRepository.getAll() } answers { recipes.value }
        val vm = mixVm(dailyMixRepository)

        vm.loadDailyMixes()
        advanceUntilIdle()

        recipes.value = listOf(
            rockMix().copy(
                name = "Late Night",
                filters = com.lucasdss.ftpmusic.app.data.repository.MixFilters(genres = listOf("Jazz")),
            ),
        )
        advanceUntilIdle()

        assertEquals("Late Night", vm.state.value.mixCards[0].name)
        assertEquals(listOf("Jazz"), vm.state.value.mixCards[0].recipeGenres)
        assertEquals(null, vm.state.value.mixCards[0].fixedCoverValue)
        assertEquals(listOf("ca-1"), vm.state.value.mixCards[0].coverArts)
        coVerify(exactly = 1) { genreMixDao.getActiveDailyMixesForRecipes(listOf(1L)) }
    }

    @Test
    fun `recipe cover Flow is a no-op while the home shelf is empty`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1
        val recipes = MutableStateFlow(listOf(rockMix()))
        every { dailyMixRepository.observeAll() } returns recipes
        coEvery { dailyMixRepository.getAll() } answers { recipes.value }
        coEvery { dailyMixRepository.anyMixNeedsRegeneration() } returns false
        coEvery { genreMixDao.getActiveDailyMixesForRecipes(any()) } returns emptyList()
        val vm = mixVm(dailyMixRepository)
        advanceUntilIdle()
        assertTrue(vm.state.value.mixCards.isEmpty())

        recipes.value = listOf(
            rockMix().copy(
                fixedCoverKind = com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind.BUNDLED,
                fixedCoverValue = "packs/default/mix.jpg",
            ),
        )
        advanceUntilIdle()

        assertTrue(vm.state.value.mixCards.isEmpty())
        coVerify(exactly = 0) { dailyMixRepository.generateAllOutcome(any(), any(), any(), any()) }
    }

    @Test
    fun `recipe cover Flow patches bundled local and derived pins`() = runTest(testDispatcher) {
        stubVisibleRockShelf()
        val recipes = MutableStateFlow(listOf(rockMix()))
        every { dailyMixRepository.observeAll() } returns recipes
        coEvery { dailyMixRepository.getAll() } answers { recipes.value }
        val vm = mixVm(dailyMixRepository)

        vm.loadDailyMixes()
        advanceUntilIdle()

        val pins = listOf(
            com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind.BUNDLED to "packs/rock.jpg",
            com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind.LOCAL to "library/mix.jpg",
            com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind.DERIVED to null,
        )
        for ((kind, value) in pins) {
            recipes.value = listOf(rockMix().copy(fixedCoverKind = kind, fixedCoverValue = value))
            advanceUntilIdle()
            assertEquals(kind, vm.state.value.mixCards[0].fixedCoverKind)
            assertEquals(value, vm.state.value.mixCards[0].fixedCoverValue)
            assertEquals(listOf("ca-1"), vm.state.value.mixCards[0].coverArts)
            assertEquals(2, vm.state.value.mixCards[0].songCount)
        }
        coVerify(exactly = 1) { genreMixDao.getActiveDailyMixesForRecipes(listOf(1L)) }
    }

    @Test
    fun `in-flight mix load keeps a cover written after the recipe snapshot`() = runTest(testDispatcher) {
        stubVisibleRockShelf()
        val recipes = MutableStateFlow(listOf(rockMix()))
        every { dailyMixRepository.observeAll() } returns recipes
        val snapshotGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var blockLoadSnapshot = false
        coEvery { dailyMixRepository.getAll() } coAnswers {
            val snapshot = recipes.value
            if (blockLoadSnapshot) {
                blockLoadSnapshot = false
                snapshotGate.await()
            }
            snapshot
        }
        val vm = mixVm(dailyMixRepository)

        vm.loadDailyMixes()
        advanceUntilIdle()
        assertEquals(null, vm.state.value.mixCards[0].fixedCoverValue)

        blockLoadSnapshot = true
        vm.loadDailyMixes()
        advanceUntilIdle()

        recipes.value = listOf(
            rockMix().copy(
                fixedCoverKind = com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind.NAVIDROME,
                fixedCoverValue = "al-picked",
            ),
        )
        advanceUntilIdle()
        assertEquals("al-picked", vm.state.value.mixCards[0].fixedCoverValue)

        snapshotGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, vm.state.value.mixCards.size)
        assertEquals("al-picked", vm.state.value.mixCards[0].fixedCoverValue)
        assertEquals(listOf("ca-1"), vm.state.value.mixCards[0].coverArts)
        assertEquals(2, vm.state.value.mixCards[0].songCount)
    }

    @Test
    fun `empty shelf load overlays a cover written while the recipe snapshot waited`() = runTest(testDispatcher) {
        stubVisibleRockShelf()
        val recipes = MutableStateFlow(listOf(rockMix()))
        every { dailyMixRepository.observeAll() } returns recipes
        val snapshotGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var blockLoadSnapshot = false
        coEvery { dailyMixRepository.getAll() } coAnswers {
            val snapshot = recipes.value
            if (blockLoadSnapshot) {
                blockLoadSnapshot = false
                snapshotGate.await()
            }
            snapshot
        }
        val vm = mixVm(dailyMixRepository)
        advanceUntilIdle()
        assertTrue(vm.state.value.mixCards.isEmpty())

        blockLoadSnapshot = true
        vm.loadDailyMixes()
        advanceUntilIdle()

        recipes.value = listOf(
            rockMix().copy(
                fixedCoverKind = com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind.NAVIDROME,
                fixedCoverValue = "al-picked",
            ),
        )
        advanceUntilIdle()
        assertTrue(vm.state.value.mixCards.isEmpty())

        snapshotGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, vm.state.value.mixCards.size)
        assertEquals("al-picked", vm.state.value.mixCards[0].fixedCoverValue)
    }

    @Test
    fun `recipe cover observer retries after a transient flow error`() = runTest(testDispatcher) {
        stubVisibleRockShelf()
        val recipes = MutableStateFlow(listOf(rockMix()))
        var observeCalls = 0
        every { dailyMixRepository.observeAll() } answers {
            observeCalls += 1
            if (observeCalls == 1) {
                flow { throw IllegalStateException("recipe flow failed") }
            } else {
                recipes
            }
        }
        coEvery { dailyMixRepository.getAll() } answers { recipes.value }
        val vm = mixVm(dailyMixRepository)
        advanceUntilIdle()

        vm.loadDailyMixes()
        advanceUntilIdle()
        recipes.value = listOf(
            rockMix().copy(
                fixedCoverKind = com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind.NAVIDROME,
                fixedCoverValue = "al-picked",
            ),
        )
        advanceUntilIdle()

        assertTrue(observeCalls >= 2)
        assertEquals("al-picked", vm.state.value.mixCards[0].fixedCoverValue)
    }

    // ── Surprise Me offline fallback ───────────────────────────────────

    private fun offlineVm(): Pair<LibraryViewModel, OfflineModeManager> {
        // put() is Boolean fail-closed; relaxed MockK returns false and enable() no-ops.
        val offlineStorage =
            mockk<com.lucasdss.ftpmusic.app.data.security.SecureStorage>(relaxed = true)
        every { offlineStorage.put(any(), any()) } returns true
        every { offlineStorage.putAll(any()) } returns true
        val offlineManager = OfflineModeManager(offlineStorage)
        val vm = LibraryViewModel(
            api, trackDao, genreDao, genreMixDao, playlistDao,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), metadataDao,
            mockk(
                relaxed = true,
            ),
            downloadManager, storage, playbackManager, offlineManager,
            mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                relaxed = true,
            ),
            mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true),
            dailyMixRepository,
            mockk(relaxed = true), // userCoverLibrary
            mockk(relaxed = true), // genreCoverRepository
        )
        return vm to offlineManager
    }

    private fun cachedEntity(id: String) = TrackEntity(
        id = id,
        title = "Song $id",
        artist = "Artist",
        coverArtUrl = "ca-$id",
        contentType = "audio/mpeg",
        suffix = "mp3",
    )

    @Test
    fun `playSurpriseMe local-only via OS network loss uses cached tracks`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        val (vm, offlineManager) = offlineVm()
        offlineManager.disable()
        NetworkAvailabilityHolder.resetForTests(false)
        try {
            assertTrue(vm.isLocalOnly())
            assertFalse(vm.isOffline())
            coEvery { trackDao.getRandomCachedTracks(50) } returns listOf(cachedEntity("t1"))
            PlayerHolder.player = null

            vm.playSurpriseMe()
            advanceUntilIdle()

            coVerify(exactly = 1) { trackDao.getRandomCachedTracks(50) }
            coVerify(exactly = 0) { api.getRandomSongs(any(), size = 50) }
        } finally {
            NetworkAvailabilityHolder.resetForTests(true)
        }
    }

    @Test
    fun `OS network flip mid-session reloads offline artists`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getOfflineArtists() } returns emptyList()
        coEvery { metadataDao.getOfflineAlbums() } returns emptyList()
        coEvery { metadataDao.getAllArtists() } returns emptyList()
        coEvery { metadataDao.getAllAlbums() } returns emptyList()
        val (vm, _) = offlineVm()
        advanceUntilIdle()
        NetworkAvailabilityHolder.resetForTests(false)
        advanceUntilIdle()
        assertTrue(vm.isLocalOnly())
        coVerify(atLeast = 1) { metadataDao.getOfflineArtists() }
        NetworkAvailabilityHolder.resetForTests(true)
        advanceUntilIdle()
        assertFalse(vm.isLocalOnly())
    }

    @Test
    fun `playSurpriseMe offline uses cached tracks and skips API`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        val (vm, offlineManager) = offlineVm()
        offlineManager.enable()
        coEvery { trackDao.getRandomCachedTracks(50) } returns listOf(cachedEntity("t1"), cachedEntity("t2"))
        PlayerHolder.player = null

        vm.playSurpriseMe()
        advanceUntilIdle()

        coVerify(exactly = 1) { trackDao.getRandomCachedTracks(50) }
        coVerify(exactly = 0) { api.getRandomSongs(any(), size = 50) }
        coVerify(exactly = 1) {
            playbackManager.tryStartContext(
                match { it.size == 2 },
                any(),
                0,
                "random",
                "surprise-me",
                "Surprise Me",
            )
        }
    }

    @Test
    fun `playSurpriseMe offline with no cached tracks is a no-op`() = runTest(testDispatcher) {
        val (vm, offlineManager) = offlineVm()
        offlineManager.enable()
        coEvery { trackDao.getRandomCachedTracks(50) } returns emptyList()

        vm.playSurpriseMe()
        advanceUntilIdle()

        coVerify(exactly = 0) { playbackManager.playAlbum(any(), any()) }
        coVerify(exactly = 0) { playbackManager.addAllToQueue(any(), any()) }
    }

    @Test
    fun `playSurpriseMe offline uses tryStartContext even when already playing`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        val (vm, offlineManager) = offlineVm()
        offlineManager.enable()
        coEvery { trackDao.getRandomCachedTracks(50) } returns listOf(cachedEntity("t1"))
        val mockPlayer = mockk<androidx.media3.common.Player>(relaxed = true)
        every { mockPlayer.isPlaying } returns true
        every { mockPlayer.mediaItemCount } returns 5
        PlayerHolder.player = mockPlayer

        vm.playSurpriseMe()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            playbackManager.tryStartContext(
                any(),
                any(),
                0,
                "random",
                "surprise-me",
                "Surprise Me",
            )
        }
        coVerify(exactly = 0) { playbackManager.addAllToQueue(any(), any()) }
    }

    @Test
    fun `playSurpriseMe online calls tryStartContext when already playing`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        val (vm, offlineManager) = offlineVm()
        offlineManager.disable()
        coEvery { api.getRandomSongs(any(), size = 50) } returns mapOf(
            "subsonic-response" to mapOf(
                "randomSongs" to mapOf(
                    "song" to listOf(
                        mapOf<String, Any?>("id" to "r1", "title" to "Rand 1"),
                        mapOf<String, Any?>("id" to "r2", "title" to "Rand 2"),
                    ),
                ),
            ),
        )
        val mockPlayer = mockk<androidx.media3.common.Player>(relaxed = true)
        every { mockPlayer.isPlaying } returns true
        every { mockPlayer.mediaItemCount } returns 5
        PlayerHolder.player = mockPlayer

        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
        every {
            playbackManager.tryStartContext(any(), any(), any(), any(), any(), any())
        } returns true

        vm.playSurpriseMe()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            playbackManager.tryStartContext(
                match { it.size == 2 },
                any(),
                0,
                "random",
                "surprise-me",
                "Surprise Me",
            )
        }
        coVerify(exactly = 0) { playbackManager.addAllToQueue(any(), any()) }
        val snap = com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.snapshot(
            mockk(relaxed = true),
            offline = false,
            reachable = true,
        )
        assertTrue(snap.contains("surpriseMe count=2 offline=false started=true"))
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
    }

    @Test
    fun `playSurpriseMe online still calls API when not offline`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        val (vm, offlineManager) = offlineVm()
        offlineManager.disable()
        coEvery { api.getRandomSongs(any(), size = 50) } returns mapOf(
            "subsonic-response" to mapOf(
                "randomSongs" to mapOf("song" to listOf<Map<String, Any?>>()),
            ),
        )

        vm.playSurpriseMe()
        advanceUntilIdle()

        coVerify(exactly = 1) { api.getRandomSongs(any(), size = 50) }
        coVerify(exactly = 0) { trackDao.getRandomCachedTracks(50) }
    }

    // ── resyncAll internal loaders (coverage of *Internal parse paths) ──

    @Test
    fun `resyncAll populates all scopes through internal loaders`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(
            listOf(
                mapOf<String, Any?>("id" to "a1", "name" to "Artist One", "coverArt" to "ca-1", "albumCount" to 3),
            ),
        )
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(
            listOf(
                mapOf<String, Any?>(
                    "id" to "al-1",
                    "name" to "Album One",
                    "artist" to "A",
                    "year" to 2023,
                    "coverArt" to "c1",
                    "userRating" to 5,
                ),
            ),
        )
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(
            listOf(
                mapOf<String, Any?>("id" to "ra-1", "name" to "Random Album", "artist" to "R", "coverArt" to "rc"),
            ),
        )
        coEvery { api.getGenres(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "genres" to mapOf(
                    "genre" to listOf(
                        mapOf<String, Any?>("value" to "Rock", "songCount" to 42, "albumCount" to 5),
                    ),
                ),
            ),
        )
        coEvery { genreDao.getRecentlyPlayedGenres() } returns emptyList()
        coEvery { genreDao.getAllByPopularity() } returns emptyList()
        coEvery { genreDao.upsertAll(any()) } returns Unit
        coEvery { trackDao.getRecentlyPlayed(20) } returns emptyList()
        coEvery { trackDao.getTracksByAlbumIds(any()) } returns emptyList()

        viewModel = LibraryViewModel(
            api, trackDao, genreDao, genreMixDao, playlistDao,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), metadataDao,
            mockk(relaxed = true), downloadManager, storage, playbackManager,
            mockk<com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager>(
                relaxed = true,
            ),
            mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                relaxed = true,
            ),
            mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true),
            dailyMixRepository,
            mockk(relaxed = true), // userCoverLibrary
            mockk(relaxed = true), // genreCoverRepository
        )
        viewModel.resyncAll()
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals("Artists from internal loader", 1, state.artists.size)
        assertEquals("Albums from internal loader", 1, state.albums.size)
        assertEquals("Random albums from internal loader", 1, state.randomAlbums.size)
        coVerify(exactly = 1) { api.getGenres(any()) }
        coVerify(exactly = 1) { genreDao.upsertAll(any()) }
        // Init runs the public loaders AND resyncAll runs the internal ones → ≥1
        coVerify(atLeast = 1) { trackDao.getRecentlyPlayed(20) }
        assertFalse("Resync flag cleared", state.isResyncing)
    }

    @Test
    fun `resyncAll with cached genres triggers throttled background sync`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getAlbumList2("newest", 10, 0, any()) } returns buildAlbumListResponse(emptyList())
        coEvery { api.getGenres(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "genres" to mapOf(
                    "genre" to listOf(
                        mapOf<String, Any?>("value" to "Jazz", "songCount" to 12, "albumCount" to 3),
                    ),
                ),
            ),
        )
        coEvery { genreDao.getRecentlyPlayedGenres() } returns emptyList()
        coEvery { genreDao.getAllByPopularity() } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.GenreEntity(name = "Rock", songCount = 1, albumCount = 1),
        )
        coEvery { genreDao.upsertAll(any()) } returns Unit
        coEvery { trackDao.getRecentlyPlayed(20) } returns emptyList()

        viewModel = LibraryViewModel(
            api, trackDao, genreDao, genreMixDao, playlistDao,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), metadataDao,
            mockk(relaxed = true), downloadManager, storage, playbackManager,
            mockk<com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager>(
                relaxed = true,
            ),
            mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                relaxed = true,
            ),
            mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true),
            dailyMixRepository,
            mockk(relaxed = true), // userCoverLibrary
            mockk(relaxed = true), // genreCoverRepository
        )
        viewModel.resyncAll()
        advanceUntilIdle()
        assertEquals("Cached genres shown immediately", listOf("Rock"), viewModel.state.value.genres)
        coVerify(exactly = 1) { genreDao.upsertAll(any()) } // background sync ran

        // Second resync: genre hash identical + 1h throttle → sync skipped
        viewModel.resyncAll()
        advanceUntilIdle()
        coVerify(exactly = 1) { genreDao.upsertAll(any()) } // still exactly once
    }

    // ── v43: Favorites (starred albums/artists, bookmarked radio) ─────────

    private fun favoritesVm(
        favoriteRepository: com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository,
        radioFavoriteDao: com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao,
    ): LibraryViewModel = LibraryViewModel(
        api, trackDao, genreDao, genreMixDao, playlistDao,
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), metadataDao,
        mockk(relaxed = true), downloadManager, storage, playbackManager,
        mockk<OfflineModeManager>(relaxed = true), favoriteRepository, radioFavoriteDao,
        dailyMixRepository = dailyMixRepository,
        userCoverLibrary = mockk(relaxed = true),
        genreCoverRepository = mockk(relaxed = true),
        ioDispatcher = testDispatcher,
    )

    @Test
    fun `loadFavorites populates starred entities and id sets`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        coEvery { metadataDao.getStarredAlbums(50, 0) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.AlbumEntity(id = "al-1", name = "Album One", artist = "Artist One"),
        )
        coEvery { metadataDao.getStarredArtists(50, 0) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.ArtistEntity(id = "ar-1", name = "Artist One"),
        )
        coEvery { metadataDao.getStarredAlbumIds() } returns listOf("al-1")
        coEvery { metadataDao.getStarredArtistIds() } returns listOf("ar-1")
        coEvery { radioDao.getAll() } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.RadioFavoriteEntity(
                stationId = "st-1",
                name = "Retro",
                streamUrl = "https://s",
            ),
        )
        coEvery { metadataDao.getDislikedAlbumIds() } returns emptyList()
        coEvery { metadataDao.getDislikedArtistIds() } returns emptyList()

        val vm = favoritesVm(favRepo, radioDao)
        vm.loadFavorites()
        advanceUntilIdle()

        val s = vm.state.value
        assertEquals(1, s.starredAlbums.size)
        assertEquals("Album One", s.starredAlbums[0].name)
        assertEquals(1, s.starredArtists.size)
        assertEquals(1, s.bookmarkedRadio.size)
        assertEquals(setOf("al-1"), s.likedAlbumIds)
        assertEquals(setOf("ar-1"), s.likedArtistIds)
        assertEquals(setOf("st-1"), s.bookmarkedStationIds)
    }

    @Test
    fun `toggleAlbumLike likes optimistically and persists`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)

        vm.toggleAlbumLike("al-9")

        assertTrue(vm.state.value.likedAlbumIds.contains("al-9"))
        advanceUntilIdle()
        coVerify { favRepo.likeAlbum("al-9") }
    }

    @Test
    fun `toggleAlbumLike like then unlike ends unstarred`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)

        vm.toggleAlbumLike("al-toggle")
        assertTrue(vm.state.value.likedAlbumIds.contains("al-toggle"))
        vm.toggleAlbumLike("al-toggle")
        assertFalse("second tap must unlike", vm.state.value.likedAlbumIds.contains("al-toggle"))
        advanceUntilIdle()

        coVerify { favRepo.likeAlbum("al-toggle") }
        coVerify { favRepo.unlikeAlbum("al-toggle") }
        assertFalse(vm.state.value.likedAlbumIds.contains("al-toggle"))
    }

    @Test
    fun `toggleAlbumLike rolls back on repository failure`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        coEvery { favRepo.likeAlbum("al-9") } throws RuntimeException("offline")
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)

        vm.toggleAlbumLike("al-9")
        advanceUntilIdle()

        assertFalse(vm.state.value.likedAlbumIds.contains("al-9"))
    }

    @Test
    fun `toggleAlbumDislike clears a like`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        coEvery { metadataDao.getStarredAlbums(50, 0) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.AlbumEntity(id = "al-9", name = "Album Nine"),
        )
        coEvery { metadataDao.getStarredAlbumIds() } returns listOf("al-9")
        coEvery { metadataDao.getStarredArtistIds() } returns emptyList()
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)
        vm.loadFavorites()
        advanceUntilIdle()

        vm.toggleAlbumDislike("al-9")

        assertTrue(vm.state.value.dislikedAlbumIds.contains("al-9"))
        assertFalse(vm.state.value.likedAlbumIds.contains("al-9"))
        advanceUntilIdle()
        coVerify { favRepo.dislikeAlbum("al-9") }
    }

    @Test
    fun `toggleArtistLike and dislike are mutually exclusive`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)

        vm.toggleArtistLike("ar-7")
        vm.toggleArtistDislike("ar-7")

        assertTrue(vm.state.value.dislikedArtistIds.contains("ar-7"))
        assertFalse(vm.state.value.likedArtistIds.contains("ar-7"))
        advanceUntilIdle()
        coVerify { favRepo.dislikeArtist("ar-7") }
    }

    @Test
    fun `toggleArtistLike second tap unlikes and rolls back on failure`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)

        vm.toggleArtistLike("ar-8")
        advanceUntilIdle()
        assertTrue(vm.state.value.likedArtistIds.contains("ar-8"))
        coVerify { favRepo.likeArtist("ar-8") }

        vm.toggleArtistLike("ar-8")
        advanceUntilIdle()
        assertFalse(vm.state.value.likedArtistIds.contains("ar-8"))
        coVerify { favRepo.unlikeArtist("ar-8") }

        coEvery { favRepo.likeArtist("ar-9") } throws RuntimeException("db down")
        vm.toggleArtistLike("ar-9")
        advanceUntilIdle()
        assertFalse(vm.state.value.likedArtistIds.contains("ar-9"))
    }

    @Test
    fun `toggleArtistDislike second tap clears and rolls back on failure`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)

        vm.toggleArtistDislike("ar-10")
        advanceUntilIdle()
        assertTrue(vm.state.value.dislikedArtistIds.contains("ar-10"))
        coVerify { favRepo.dislikeArtist("ar-10") }

        vm.toggleArtistDislike("ar-10")
        advanceUntilIdle()
        assertFalse(vm.state.value.dislikedArtistIds.contains("ar-10"))
        coVerify { favRepo.clearDislikeArtist("ar-10") }

        coEvery { favRepo.dislikeArtist("ar-11") } throws RuntimeException("db down")
        vm.toggleArtistDislike("ar-11")
        advanceUntilIdle()
        assertFalse(vm.state.value.dislikedArtistIds.contains("ar-11"))
    }

    @Test
    fun `toggleArtistLike from disliked restores dislike on rollback`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        coEvery { favRepo.likeArtist("ar-12") } throws RuntimeException("db down")
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)
        // Seed disliked so wasDisliked=true on like toggle.
        vm.toggleArtistDislike("ar-12")
        advanceUntilIdle()
        assertTrue(vm.state.value.dislikedArtistIds.contains("ar-12"))

        vm.toggleArtistLike("ar-12")
        advanceUntilIdle()

        assertFalse(vm.state.value.likedArtistIds.contains("ar-12"))
        assertTrue(vm.state.value.dislikedArtistIds.contains("ar-12"))
    }

    @Test
    fun `toggleArtistLike unlike restores starred row on rollback`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        coEvery { favRepo.unlikeArtist("ar-14") } throws RuntimeException("db down")
        coEvery { metadataDao.getStarredArtists(50, 0) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.ArtistEntity(id = "ar-14", name = "Artist Fourteen"),
        )
        coEvery { metadataDao.getStarredArtistIds() } returns listOf("ar-14")
        coEvery { metadataDao.getStarredAlbumIds() } returns emptyList()
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)
        vm.loadFavorites()
        advanceUntilIdle()
        assertTrue(vm.state.value.starredArtists.any { it.id == "ar-14" })

        vm.toggleArtistLike("ar-14")
        advanceUntilIdle()

        assertTrue(vm.state.value.likedArtistIds.contains("ar-14"))
        assertTrue(vm.state.value.starredArtists.any { it.id == "ar-14" })
    }

    @Test
    fun `toggleArtistLike unlike rollback without starred row keeps empty list`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)
        vm.toggleArtistLike("ar-15")
        advanceUntilIdle()
        assertTrue(vm.state.value.likedArtistIds.contains("ar-15"))
        assertTrue(vm.state.value.starredArtists.none { it.id == "ar-15" })
        coEvery { favRepo.unlikeArtist("ar-15") } throws RuntimeException("db down")

        vm.toggleArtistLike("ar-15")
        advanceUntilIdle()

        assertTrue(vm.state.value.likedArtistIds.contains("ar-15"))
        assertTrue(vm.state.value.starredArtists.none { it.id == "ar-15" })
    }

    @Test
    fun `toggleArtistDislike from liked restores like row on rollback`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        coEvery { favRepo.dislikeArtist("ar-13") } throws RuntimeException("db down")
        coEvery { metadataDao.getStarredArtists(50, 0) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.ArtistEntity(id = "ar-13", name = "Artist Thirteen"),
        )
        coEvery { metadataDao.getStarredArtistIds() } returns listOf("ar-13")
        coEvery { metadataDao.getStarredAlbumIds() } returns emptyList()
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)
        vm.loadFavorites()
        advanceUntilIdle()
        assertTrue(vm.state.value.likedArtistIds.contains("ar-13"))
        assertTrue(vm.state.value.starredArtists.any { it.id == "ar-13" })

        vm.toggleArtistDislike("ar-13")
        advanceUntilIdle()

        assertTrue(vm.state.value.likedArtistIds.contains("ar-13"))
        assertFalse(vm.state.value.dislikedArtistIds.contains("ar-13"))
        assertTrue(vm.state.value.starredArtists.any { it.id == "ar-13" })
    }

    @Test
    fun `toggleRadioBookmark bookmarks then unbookmarks`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        // DB round-trip: empty → bookmarked → empty (mirrors upsert/delete)
        coEvery { radioDao.getAll() } returnsMany listOf(
            emptyList(),
            listOf(
                com.lucasdss.ftpmusic.app.data.db.RadioFavoriteEntity(
                    stationId = "st-1",
                    name = "Retro",
                    streamUrl = "https://s",
                ),
            ),
            emptyList(),
        )
        val vm = favoritesVm(favRepo, radioDao)
        val station = RadioStation(id = "st-1", name = "Retro", streamUrl = "https://s")

        vm.toggleRadioBookmark(station)
        advanceUntilIdle()
        assertTrue(vm.state.value.bookmarkedStationIds.contains("st-1"))
        coVerify { favRepo.bookmarkRadio("st-1", "Retro", "https://s", null) }

        vm.toggleRadioBookmark(station)
        advanceUntilIdle()
        assertFalse(vm.state.value.bookmarkedStationIds.contains("st-1"))
        coVerify { favRepo.unbookmarkRadio("st-1") }
    }

    @Test
    fun `refreshHomePrefs reads visibility toggles from storage`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_HOME_SHOW_PLAYLISTS) } returns "false"
        every { storage.get(SecureStorage.KEY_HOME_SHOW_FAV_ARTISTS) } returns "true"
        every { storage.get(SecureStorage.KEY_HOME_SHOW_FAV_ALBUMS) } returns "false"
        every { storage.get(SecureStorage.KEY_HOME_SHOW_FAV_RADIO) } returns "true"
        val vm = favoritesVm(mockk(relaxed = true), mockk(relaxed = true))

        vm.refreshHomePrefs()

        assertFalse(vm.state.value.showPlaylistsOnHome)
        assertTrue(vm.state.value.showFavArtistsSection)
        assertFalse(vm.state.value.showFavAlbumsSection)
        assertTrue(vm.state.value.showFavRadioSection)
    }

    @Test
    fun `loadPlaylistMontages builds montage and falls back to single cover`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        coEvery { playlistDao.getAll() } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.PlaylistEntity(
                id = "pl-1",
                serverId = "",
                name = "Mix",
                lastSyncedAt = 123L,
            ),
            com.lucasdss.ftpmusic.app.data.db.PlaylistEntity(
                id = "pl-2",
                serverId = "",
                name = "Empty",
                coverArt = "ca-fallback",
                lastSyncedAt = 456L,
            ),
        )
        coEvery { playlistDao.getEntries("pl-1") } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.PlaylistEntryEntity(playlistId = "pl-1", trackId = "t1", position = 0),
        )
        coEvery { playlistDao.getEntries("pl-2") } returns emptyList()
        coEvery { trackDao.getTracksByIds(any()) } returns emptyList()
        coEvery { metadataDao.getPlaylistMontageCovers(listOf("t1")) } returns listOf("ca-1", "ca-2")
        coEvery { metadataDao.getPlaylistPrimaryCoverMeta(listOf("t1")) } returns
            com.lucasdss.ftpmusic.app.data.db.MixCoverMetaProjection(
                artist = "Artist A",
                album = "Album A",
                coverArtUrl = "ca-1",
            )
        val vm = favoritesVm(favRepo, radioDao)

        vm.loadPlaylists()
        advanceUntilIdle()

        assertEquals(listOf("ca-1", "ca-2"), vm.state.value.playlistMontages["pl-1"])
        assertNull(vm.state.value.playlistMontages["pl-2"])
        val pl1 = vm.state.value.playlists.first { it.id == "pl-1" }
        assertEquals("Artist A", pl1.primaryArtist)
        assertEquals("Album A", pl1.primaryAlbum)
    }

    // ── v44: ledger healing (network-free fix-up) ────────────────────────

    @Test
    fun `healEmptyLedger populates albums and artists ledgers when sparse`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        coEvery { metadataDao.albumCount() } returns 100
        coEvery { metadataDao.artistCount() } returns 50
        coEvery { metadataDao.ledgerAlbumCount() } returns 3
        coEvery { metadataDao.ledgerArtistCount() } returns 2
        val vm = favoritesVm(favRepo, radioDao)

        vm.healEmptyLedger()
        advanceUntilIdle()

        coVerify(exactly = 1) { metadataDao.syncAlbumLedger() }
        coVerify(exactly = 1) { metadataDao.syncArtistLedger() }
    }

    @Test
    fun `healEmptyLedger skips when ledger already covers cached metadata`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        coEvery { metadataDao.albumCount() } returns 100
        coEvery { metadataDao.ledgerAlbumCount() } returns 100
        coEvery { metadataDao.ledgerArtistCount() } returns 50
        val vm = favoritesVm(favRepo, radioDao)

        vm.healEmptyLedger()
        advanceUntilIdle()

        coVerify(exactly = 0) { metadataDao.syncAlbumLedger() }
        coVerify(exactly = 0) { metadataDao.syncArtistLedger() }
    }

    // ── v45: reactive favorites (Room Flow observation) ──────────────────

    @Test
    fun `observeFavorites updates state live when flows emit`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        coEvery { metadataDao.getStarredAlbumsFlow(50, 0) } returns kotlinx.coroutines.flow.flowOf(
            listOf(com.lucasdss.ftpmusic.app.data.db.AlbumEntity(id = "al-1", name = "Album One", artist = "Artist A")),
        )
        coEvery { metadataDao.getStarredArtistsFlow(50, 0) } returns kotlinx.coroutines.flow.flowOf(
            listOf(com.lucasdss.ftpmusic.app.data.db.ArtistEntity(id = "ar-1", name = "Artist A")),
        )
        coEvery { metadataDao.getStarredAlbumIdsFlow() } returns kotlinx.coroutines.flow.flowOf(listOf("al-1"))
        coEvery { metadataDao.getStarredArtistIdsFlow() } returns kotlinx.coroutines.flow.flowOf(listOf("ar-1"))
        coEvery { metadataDao.getDislikedAlbumIdsFlow() } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { metadataDao.getDislikedArtistIdsFlow() } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { radioDao.getAllFlow() } returns kotlinx.coroutines.flow.flowOf(
            listOf(
                com.lucasdss.ftpmusic.app.data.db.RadioFavoriteEntity(
                    stationId = "st-1",
                    name = "Retro",
                    streamUrl = "https://s",
                ),
            ),
        )
        val vm = favoritesVm(favRepo, radioDao)
        vm.observeFavorites()
        advanceUntilIdle()

        val s = vm.state.value
        assertEquals(1, s.starredAlbums.size)
        assertEquals(1, s.starredArtists.size)
        assertEquals(1, s.bookmarkedRadio.size)
        assertEquals(setOf("ar-1"), s.likedArtistIds)
    }

    @Test
    fun `observeFavorites reacts to a second flow emission`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val albumsFlow = kotlinx.coroutines.flow.MutableStateFlow<List<com.lucasdss.ftpmusic.app.data.db.AlbumEntity>>(
            emptyList(),
        )
        val albumIdsFlow = kotlinx.coroutines.flow.MutableStateFlow<List<String>>(emptyList())
        coEvery { metadataDao.getStarredAlbumsFlow(50, 0) } returns albumsFlow
        coEvery { metadataDao.getStarredArtistsFlow(50, 0) } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { metadataDao.getStarredAlbumIdsFlow() } returns albumIdsFlow
        coEvery { metadataDao.getStarredArtistIdsFlow() } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { metadataDao.getDislikedAlbumIdsFlow() } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { metadataDao.getDislikedArtistIdsFlow() } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { radioDao.getAllFlow() } returns kotlinx.coroutines.flow.flowOf(emptyList())
        val vm = favoritesVm(favRepo, radioDao)
        vm.observeFavorites()
        advanceUntilIdle()
        assertTrue(vm.state.value.starredAlbums.isEmpty())

        // New emission (e.g. a like from another screen) → state updates without
        // any loadFavorites call.
        albumsFlow.value = listOf(com.lucasdss.ftpmusic.app.data.db.AlbumEntity(id = "al-2", name = "Album Two"))
        albumIdsFlow.value = listOf("al-2")
        advanceUntilIdle()

        assertEquals(1, vm.state.value.starredAlbums.size)
        assertEquals(setOf("al-2"), vm.state.value.likedAlbumIds)
    }

    @Test
    fun `pending album like survives stale observeFavorites emit`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val albumIdsFlow = kotlinx.coroutines.flow.MutableStateFlow<List<String>>(emptyList())
        coEvery { metadataDao.getStarredAlbumsFlow(50, 0) } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { metadataDao.getStarredArtistsFlow(50, 0) } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { metadataDao.getStarredAlbumIdsFlow() } returns albumIdsFlow
        coEvery { metadataDao.getStarredArtistIdsFlow() } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { metadataDao.getDislikedAlbumIdsFlow() } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { metadataDao.getDislikedArtistIdsFlow() } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { radioDao.getAllFlow() } returns kotlinx.coroutines.flow.flowOf(emptyList())
        // Hang the repo write so pending stays active while Flow re-emits.
        coEvery { favRepo.likeAlbum("al-pending") } coAnswers {
            kotlinx.coroutines.delay(10_000)
        }
        val vm = favoritesVm(favRepo, radioDao)
        vm.observeFavorites()
        advanceUntilIdle()
        vm.toggleAlbumLike("al-pending")
        assertTrue(vm.state.value.likedAlbumIds.contains("al-pending"))
        // Stale Room emission without the id
        albumIdsFlow.value = emptyList()
        advanceUntilIdle()
        assertTrue(vm.state.value.likedAlbumIds.contains("al-pending"))
        // Catch-up
        albumIdsFlow.value = listOf("al-pending")
        advanceUntilIdle()
        assertTrue(vm.state.value.likedAlbumIds.contains("al-pending"))
    }

    @Test
    fun `album like fail rollback does not clobber unrelated liked id`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        coEvery { favRepo.likeAlbum("al-fail") } throws RuntimeException("offline")
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)
        // Seed unrelated like
        vm.toggleAlbumLike("al-keep")
        advanceUntilIdle()
        assertTrue(vm.state.value.likedAlbumIds.contains("al-keep"))
        vm.toggleAlbumLike("al-fail")
        advanceUntilIdle()
        assertFalse(vm.state.value.likedAlbumIds.contains("al-fail"))
        assertTrue(vm.state.value.likedAlbumIds.contains("al-keep"))
    }

    @Test
    fun `unlike fail restores starred album row and keeps unrelated id`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        coEvery { favRepo.unlikeAlbum("al-1") } throws RuntimeException("offline")
        coEvery { metadataDao.getStarredAlbums(50, 0) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.AlbumEntity(id = "al-1", name = "Album One"),
            com.lucasdss.ftpmusic.app.data.db.AlbumEntity(id = "al-keep", name = "Keep"),
        )
        coEvery { metadataDao.getStarredAlbumIds() } returns listOf("al-1", "al-keep")
        coEvery { metadataDao.getStarredArtistIds() } returns emptyList()
        coEvery { metadataDao.getDislikedAlbumIds() } returns emptyList()
        coEvery { metadataDao.getDislikedArtistIds() } returns emptyList()
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)
        vm.loadFavorites()
        advanceUntilIdle()
        assertEquals(2, vm.state.value.starredAlbums.size)

        vm.toggleAlbumLike("al-1") // unlike
        assertTrue(vm.state.value.starredAlbums.none { it.id == "al-1" })
        advanceUntilIdle()

        assertTrue(vm.state.value.likedAlbumIds.contains("al-1"))
        assertTrue(vm.state.value.starredAlbums.any { it.id == "al-1" && it.name == "Album One" })
        assertTrue(vm.state.value.likedAlbumIds.contains("al-keep"))
        assertTrue(vm.state.value.starredAlbums.any { it.id == "al-keep" })
    }

    @Test
    fun `like fail restores cleared dislike id`() = runTest(testDispatcher) {
        val favRepo = mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true)
        coEvery { favRepo.likeAlbum("al-d") } throws RuntimeException("offline")
        coEvery { metadataDao.getStarredAlbums(50, 0) } returns emptyList()
        coEvery { metadataDao.getStarredArtists(50, 0) } returns emptyList()
        coEvery { metadataDao.getStarredAlbumIds() } returns emptyList()
        coEvery { metadataDao.getStarredArtistIds() } returns emptyList()
        coEvery { metadataDao.getDislikedAlbumIds() } returns listOf("al-d")
        coEvery { metadataDao.getDislikedArtistIds() } returns emptyList()
        val radioDao = mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true)
        val vm = favoritesVm(favRepo, radioDao)
        vm.loadFavorites()
        advanceUntilIdle()
        assertTrue(vm.state.value.dislikedAlbumIds.contains("al-d"))

        vm.toggleAlbumLike("al-d") // like clears dislike optimistically
        assertFalse(vm.state.value.dislikedAlbumIds.contains("al-d"))
        advanceUntilIdle()

        assertFalse(vm.state.value.likedAlbumIds.contains("al-d"))
        assertTrue(vm.state.value.dislikedAlbumIds.contains("al-d"))
    }

    // ── Playlist create + Add Songs flow ───────────────────────────────────

    private fun playlistVm(repo: PlaylistRepository = playlistRepo): LibraryViewModel = LibraryViewModel(
        api, trackDao, genreDao, genreMixDao, playlistDao,
        pendingChangeDao, mockk(relaxed = true), repo, mockk(relaxed = true), mockk(relaxed = true),
        downloadManager, storage, playbackManager,
        mockk<OfflineModeManager>(relaxed = true),
        mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(relaxed = true),
        mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(relaxed = true),
        dailyMixRepository = dailyMixRepository,
        userCoverLibrary = mockk(relaxed = true),
        genreCoverRepository = mockk(relaxed = true),
        ioDispatcher = testDispatcher,
    )

    @Test
    fun `createPlaylist exposes createdPlaylist and clearCreatedPlaylist resets it`() = runTest {
        coEvery { playlistRepo.createPlaylist("Road Trip") } returns "new-123"
        viewModel = playlistVm()

        viewModel.createPlaylist("Road Trip")
        advanceUntilIdle()

        assertTrue(viewModel.state.value.playlistCreated)
        assertEquals("new-123", viewModel.state.value.createdPlaylist?.id)
        assertEquals("Road Trip", viewModel.state.value.createdPlaylist?.name)
        // New playlist appears at the top of the local list
        assertEquals("new-123", viewModel.state.value.playlists.firstOrNull()?.id)

        viewModel.clearCreatedPlaylist()
        assertFalse(viewModel.state.value.playlistCreated)
        assertNull(viewModel.state.value.createdPlaylist)
    }

    @Test
    fun `addTracksToNewPlaylist calls repository and reloads playlists`() = runTest {
        coEvery { playlistDao.getAll() } returns listOf(
            PlaylistEntity(id = "new-1", name = "Road Trip", trackCount = 2),
        )
        coEvery { playlistDao.getEntries(any()) } returns emptyList()
        coEvery { playlistRepo.addToPlaylist(any(), any()) } returns 2
        viewModel = playlistVm()

        viewModel.addTracksToNewPlaylist("new-1", listOf("t1", "t2"))
        advanceUntilIdle()

        coVerify { playlistRepo.addToPlaylist("new-1", listOf("t1", "t2")) }
        // Auto-download mirrors PlaylistDetailViewModel when the setting is on
        coVerify {
            downloadManager.requestDownload(
                "t1",
                match { it.contains("id=t1") && !it.contains("maxBitRate") },
                com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.ORIGINAL,
            )
        }
        coVerify {
            downloadManager.requestDownload(
                "t2",
                match { it.contains("id=t2") && !it.contains("maxBitRate") },
                com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.ORIGINAL,
            )
        }
        // Local list refreshed from DB with the new track count
        assertEquals(2, viewModel.state.value.playlists.firstOrNull { it.id == "new-1" }?.trackCount)
    }

    @Test
    fun `addTracksToNewPlaylist keeps success toast when one auto download enqueue fails`() = runTest {
        coEvery { playlistDao.getAll() } returns listOf(
            PlaylistEntity(id = "new-1", name = "Road Trip", trackCount = 2),
        )
        coEvery { playlistDao.getEntries(any()) } returns emptyList()
        coEvery { playlistRepo.addToPlaylist(any(), any()) } returns 2
        coEvery { downloadManager.requestDownload("t1", any(), any()) } throws RuntimeException("io")
        viewModel = playlistVm()

        viewModel.addTracksToNewPlaylist("new-1", listOf("t1", "t2"))
        advanceUntilIdle()

        assertEquals("Added 2 songs", viewModel.playlistToast.value)
        coVerify { downloadManager.requestDownload("t1", any(), any()) }
        coVerify { downloadManager.requestDownload("t2", any(), any()) }
    }

    @Test
    fun `addTracksToNewPlaylist no-ops on blank playlist id or empty tracks`() = runTest {
        viewModel = playlistVm()

        viewModel.addTracksToNewPlaylist("", listOf("t1"))
        viewModel.addTracksToNewPlaylist("new-1", emptyList())
        advanceUntilIdle()

        coVerify(exactly = 0) { playlistRepo.addToPlaylist(any(), any()) }
        coVerify(exactly = 0) { downloadManager.requestDownload(any(), any(), any()) }
    }

    @Test
    fun `addTracksToNewPlaylist skips auto-download when disabled`() = runTest {
        coEvery { playlistDao.getAll() } returns listOf(
            PlaylistEntity(id = "new-1", name = "Road Trip", trackCount = 1),
        )
        coEvery { playlistDao.getEntries(any()) } returns emptyList()
        every { storage.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS) } returns
            "false"
        viewModel = playlistVm()

        viewModel.addTracksToNewPlaylist("new-1", listOf("t1"))
        advanceUntilIdle()

        coVerify { playlistRepo.addToPlaylist("new-1", listOf("t1")) }
        coVerify(exactly = 0) { downloadManager.requestDownload(any(), any(), any()) }
    }

    @Test
    fun `addTracksToNewPlaylist resolves remapped server id via alias`() = runTest {
        // Create flush already ran: temp id gone, alias maps it to server id.
        coEvery { playlistDao.getAll() } returns listOf(
            PlaylistEntity(id = "server-9", name = "Road Trip", trackCount = 0),
        )
        coEvery { playlistDao.getEntries(any()) } returns emptyList()
        coEvery { playlistRepo.resolvePlaylistId("new-123") } returns "server-9"
        every { storage.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS) } returns
            "false"
        viewModel = playlistVm()

        viewModel.addTracksToNewPlaylist("new-123", listOf("t1"))
        advanceUntilIdle()

        // Repo receives the CURRENT (server) id, not the dead temp id
        coVerify { playlistRepo.addToPlaylist("server-9", listOf("t1")) }
        coVerify(exactly = 0) { playlistRepo.addToPlaylist("new-123", any()) }
    }

    @Test
    fun `addTracksToNewPlaylist never name-matches duplicate playlist names`() = runTest {
        coEvery { playlistDao.getAll() } returns listOf(
            PlaylistEntity(id = "other", name = "Road Trip", trackCount = 0),
        )
        coEvery { playlistDao.getEntries(any()) } returns emptyList()
        coEvery { playlistRepo.resolvePlaylistId("new-123") } returns null
        viewModel = playlistVm()

        viewModel.addTracksToNewPlaylist("new-123", listOf("t1"))
        advanceUntilIdle()

        coVerify(exactly = 0) { playlistRepo.addToPlaylist(any(), any()) }
        assertEquals("Could not find playlist", viewModel.playlistToast.value)
    }

    @Test
    fun `removePlaylistLocally clears entries, deletes, and refreshes the list`() = runTest {
        coEvery { playlistDao.getAll() } returns listOf(
            PlaylistEntity(id = "pl-2", name = "Remaining", trackCount = 1),
        )
        coEvery { playlistDao.getEntries(any()) } returns emptyList()
        coEvery { playlistDao.clearEntries(any()) } returns Unit
        coEvery { playlistDao.delete(any()) } returns Unit
        viewModel = playlistVm()
        // Pre-populate the local list with the playlist being removed
        val field = LibraryViewModel::class.java.getDeclaredField("_state")
        field.isAccessible = true
        val stateFlow = field.get(viewModel) as kotlinx.coroutines.flow.MutableStateFlow<LibraryState>
        stateFlow.value = stateFlow.value.copy(
            playlists = listOf(
                PlaylistView(id = "pl-1", name = "Doomed", trackCount = 3),
                PlaylistView(id = "pl-2", name = "Remaining", trackCount = 1),
            ),
        )

        viewModel.removePlaylistLocally("pl-1")
        advanceUntilIdle()

        coVerify { playlistRepo.onPlaylistDeleted("pl-1") }
        coVerify { playlistDao.clearEntries("pl-1") }
        coVerify { playlistDao.delete("pl-1") }
        // list refreshed from DB: pl-1 gone, pl-2 kept
        assertEquals(1, viewModel.state.value.playlists.size)
        assertEquals("pl-2", viewModel.state.value.playlists.first().id)
    }

    @Test
    fun `removePlaylistLocally clears createdPlaylist when deleting the new playlist`() = runTest {
        coEvery { playlistDao.getAll() } returns emptyList()
        coEvery { playlistDao.getEntries(any()) } returns emptyList()
        coEvery { playlistDao.clearEntries(any()) } returns Unit
        coEvery { playlistDao.delete(any()) } returns Unit
        viewModel = playlistVm()
        val field = LibraryViewModel::class.java.getDeclaredField("_state")
        field.isAccessible = true
        val stateFlow = field.get(viewModel) as kotlinx.coroutines.flow.MutableStateFlow<LibraryState>
        stateFlow.value = stateFlow.value.copy(
            playlistCreated = true,
            createdPlaylist = PlaylistView(id = "new-123", name = "Fresh"),
        )

        viewModel.removePlaylistLocally("new-123")
        advanceUntilIdle()

        assertFalse(viewModel.state.value.playlistCreated)
        assertNull(viewModel.state.value.createdPlaylist)
        coVerify { playlistRepo.onPlaylistDeleted("new-123") }
        coVerify { pendingChangeDao.deletePendingForPlaylist("new-123") }
        coVerify { playlistDao.delete("new-123") }
    }

    @Test
    fun `removePlaylistLocally no-ops on blank id`() = runTest {
        viewModel = playlistVm()

        viewModel.removePlaylistLocally("")
        advanceUntilIdle()

        coVerify(exactly = 0) { playlistRepo.onPlaylistDeleted(any()) }
        coVerify(exactly = 0) { playlistDao.clearEntries(any()) }
        coVerify(exactly = 0) { playlistDao.delete(any()) }
    }

    @Test
    fun `picker passthroughs delegate to trackDao`() = runTest {
        val searched = listOf(TrackEntity(id = "t1", title = "Search Hit"))
        val recent = listOf(TrackEntity(id = "t2", title = "Recent"))
        coEvery { trackDao.searchAllTracks("hit") } returns searched
        coEvery { trackDao.getRecentlyPlayed(limit = 50) } returns recent
        viewModel = playlistVm()

        assertEquals(searched, viewModel.searchPickerTracks("hit"))
        assertEquals(recent, viewModel.pickerSuggestions())
        coVerify { trackDao.searchAllTracks("hit") }
        coVerify { trackDao.getRecentlyPlayed(limit = 50) }
    }

    // ── Loading-robustness tests (eternal-spinner regression) ───────────────

    @Test
    fun `loadAlbums clears isLoading when the Room read stalls`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        // Simulate the startup DB write storm: the cached-albums read never returns.
        coEvery { metadataDao.getAllAlbums() } coAnswers {
            delay(100_000)
            emptyList()
        }
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns mapOf(
            "subsonic-response" to mapOf("albumList2" to mapOf("album" to emptyList<Any>())),
        )
        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                metadataDao,
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )

        // init already fired loadAlbums; wait past the 30s Room-read timeout.
        advanceTimeBy(31_000)
        advanceUntilIdle()

        assertFalse("isLoading must clear even when the Room read stalls", viewModel.state.value.isLoading)
    }

    @Test
    fun `loadArtists clears isLoading when the Room read stalls`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getAllArtists() } coAnswers {
            delay(100_000)
            emptyList()
        }
        coEvery { api.getArtists(any()) } returns buildArtistResponse(emptyList())
        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                metadataDao,
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )

        advanceTimeBy(31_000)
        advanceUntilIdle()

        assertFalse("isLoading must clear even when the Room read stalls", viewModel.state.value.isLoading)
    }

    @Test
    fun `hasLoadedOnce flips true after cached albums load`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getAllAlbums() } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity(id = "al-1", name = "Album One"),
        )
        coEvery { api.getAlbumList2("newest", 50, 0, any()) } returns mapOf(
            "subsonic-response" to mapOf("albumList2" to mapOf("album" to emptyList<Any>())),
        )
        viewModel =
            LibraryViewModel(
                api, trackDao, genreDao, genreMixDao, playlistDao,
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                mockk(
                    relaxed = true,
                ),
                metadataDao,
                mockk(
                    relaxed = true,
                ),
                downloadManager, storage, playbackManager,
                mockk<OfflineModeManager>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository>(
                    relaxed = true,
                ),
                mockk<com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao>(
                    relaxed = true,
                ),
                dailyMixRepository = dailyMixRepository,
                userCoverLibrary = mockk(relaxed = true),
                genreCoverRepository = mockk(relaxed = true),
                ioDispatcher = testDispatcher,
            )

        advanceUntilIdle()

        assertTrue("hasLoadedOnce must flip after a cached load", viewModel.state.value.hasLoadedOnce)
    }
}
