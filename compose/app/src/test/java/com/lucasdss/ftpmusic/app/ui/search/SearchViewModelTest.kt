package com.lucasdss.ftpmusic.app.ui.search

import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.GenreDao
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.model.Album
import com.lucasdss.ftpmusic.app.data.model.Artist
import com.lucasdss.ftpmusic.app.data.model.SearchResults
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.repository.SearchRepository
import com.lucasdss.ftpmusic.app.data.search.LocalSearchHit
import com.lucasdss.ftpmusic.app.data.search.LocalSearchRepository
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.NetworkAvailabilityHolder
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
class SearchViewModelTest {

    private val repository: SearchRepository = mockk()
    private val storage: SecureStorage = mockk(relaxed = true)
    private val genreDao: GenreDao = mockk(relaxed = true)
    private val api: SubsonicApi = mockk(relaxed = true)
    private val testDispatcher = StandardTestDispatcher()
    private val offlineFlow = MutableStateFlow(false)
    private val offlineManager: OfflineModeManager = mockk(relaxed = true)
    private lateinit var viewModel: SearchViewModel
    private val desiredRepo: com.lucasdss.ftpmusic.app.data.repository.DesiredRepository = mockk(relaxed = true)

    @Before
    fun setUp() {
        NetworkAvailabilityHolder.resetForTests(true)
        offlineFlow.value = false
        every { offlineManager.isOffline } returns offlineFlow
        every { desiredRepo.observeDesiredIdentityKeys() } returns kotlinx.coroutines.flow.flowOf(emptySet())
        Dispatchers.setMain(testDispatcher)
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true), // playlistDao
                mockk(relaxed = true), // localSearch
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                desiredRepo,
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
    }

    @After
    fun tearDown() {
        NetworkAvailabilityHolder.resetForTests(true)
        Dispatchers.resetMain()
    }

    @Test
    fun `onQueryChanged sets query without clearing prior results`() = runTest(testDispatcher) {
        viewModel.onQueryChanged("te")
        val state = viewModel.state.first { it.query == "te" }
        assertEquals("te", state.query)
        assertTrue(state.isLoading) // ≥2 chars → loading until search
    }

    @Test
    fun `onQueryChanged keeps painted results across keystrokes`() = runTest(testDispatcher) {
        val localSearch = mockk<LocalSearchRepository>(relaxed = true)
        coEvery { localSearch.search(any(), any(), any()) } returns LocalSearchHit(
            artists = emptyList(),
            albums = emptyList(),
            tracks = listOf(
                TrackEntity(id = "t1", title = "Rock Song", artist = "Band"),
            ),
        )
        every { storage.get(any()) } returns null
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                localSearch,
                mockk(relaxed = true),
                mockk(relaxed = true),
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
            SearchResults(artists = emptyList(), albums = emptyList(), tracks = emptyList())
        viewModel.onQueryChanged("ro")
        advanceUntilIdle()
        val afterSearch = viewModel.state.first { it.hasSearched && it.tracks.isNotEmpty() }
        assertEquals(1, afterSearch.tracks.size)

        viewModel.onQueryChanged("roc")
        val midType = viewModel.state.first { it.query == "roc" }
        assertEquals(1, midType.tracks.size)
        assertTrue(midType.isLoading)
        assertTrue(midType.hasSearched)
    }

    @Test
    fun `onQueryChanged empty clears results`() = runTest(testDispatcher) {
        viewModel.onQueryChanged("ab")
        viewModel.onQueryChanged("")
        val state = viewModel.state.first { it.query.isEmpty() }
        assertTrue(state.artists.isEmpty())
        assertFalse(state.hasSearched)
        assertFalse(state.isLoading)
    }

    @Test
    fun `search triggers API call and populates results`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
            SearchResults(
                artists = listOf(Artist("a1", "Rock Band")),
            )

        viewModel.onQueryChanged("rock")
        viewModel.search()
        advanceUntilIdle()

        val after = viewModel.state.first { it.hasSearched }
        assertTrue(after.hasSearched)
        assertEquals(1, after.artists.size)
        assertEquals("Rock Band", after.artists[0].name)
    }

    @Test
    fun `search returns artists albums and tracks`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
            SearchResults(
                artists = listOf(Artist("a1", "Artist X")),
                albums = listOf(Album("al1", "Album X")),
                tracks = listOf(Track("t1", "Track X", duration = 180)),
            )

        viewModel.onQueryChanged("test")
        viewModel.search()
        advanceUntilIdle()

        val state = viewModel.state.first { it.hasSearched }
        assertTrue(state.hasSearched)
        assertFalse(state.isLoading)
        assertEquals(1, state.artists.size)
        assertEquals(1, state.albums.size)
        assertEquals(1, state.tracks.size)
    }

    @Test
    fun `onRecentTap sets query and searches`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
            SearchResults()

        viewModel.onRecentTap("pink floyd")
        advanceUntilIdle()

        val state = viewModel.state.first { it.hasSearched }
        assertEquals("pink floyd", state.query)
        assertTrue(state.hasSearched)
    }

    @Test
    fun `clearRecent removes item from recent searches`() = runTest(testDispatcher) {
        // Simulate two searches to populate recents
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
            SearchResults()
        every { storage.put(any(), any()) } returns true

        // Perform searches to populate recents (explicit commit)
        viewModel.onQueryChanged("rock")
        viewModel.search(commitRecent = true)
        advanceUntilIdle()
        viewModel.onQueryChanged("pop")
        viewModel.search(commitRecent = true)
        advanceUntilIdle()
        viewModel.onQueryChanged("jazz")
        viewModel.search(commitRecent = true)
        advanceUntilIdle()

        val before = viewModel.state.first { it.recentSearches.size == 3 }
        assertEquals(3, before.recentSearches.size)

        viewModel.clearRecent("pop")
        val after = viewModel.state.first { it.recentSearches.size == 2 }
        assertEquals(listOf("jazz", "rock"), after.recentSearches)
    }

    @Test
    fun `saveRecentSearch preserves MutableStateFlow order and caps at MAX_RECENT`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
            SearchResults()

        // Perform 12 committed searches — each saveRecentSearch caps at 10
        every { storage.put(any(), any()) } returns true
        for (i in 1..12) {
            viewModel.onQueryChanged("query$i")
            viewModel.search(commitRecent = true)
            advanceUntilIdle()
        }

        val state = viewModel.state.first { it.hasSearched }
        assertEquals(10, state.recentSearches.size)
        assertEquals("query12", state.recentSearches.first())
    }

    @Test
    fun `duplicate recent search moves to front`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
            SearchResults()
        every { storage.put(any(), any()) } returns true

        // pre-populate with some queries
        viewModel.onQueryChanged("rock")
        viewModel.search(commitRecent = true)
        advanceUntilIdle()
        viewModel.onQueryChanged("pop")
        viewModel.search(commitRecent = true)
        advanceUntilIdle()

        // Search for "rock" again — should move to front, no duplicate
        viewModel.onQueryChanged("rock")
        viewModel.search(commitRecent = true)
        advanceUntilIdle()

        val state = viewModel.state.first { it.hasSearched && it.recentSearches.size == 2 }
        assertEquals("rock", state.recentSearches[0])
        assertEquals("pop", state.recentSearches[1])
    }

    @Test
    fun `typeahead does not write recent history until commit`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
            SearchResults()
        every { storage.put(any(), any()) } returns true

        viewModel.onQueryChanged("ro")
        advanceTimeBy(300)
        advanceUntilIdle()
        viewModel.onQueryChanged("roc")
        advanceTimeBy(300)
        advanceUntilIdle()
        viewModel.onQueryChanged("rock")
        advanceTimeBy(300)
        advanceUntilIdle()

        assertTrue(viewModel.state.value.hasSearched)
        assertTrue(
            "typeahead must not pollute recents",
            viewModel.state.value.recentSearches.isEmpty(),
        )

        viewModel.search(commitRecent = true)
        advanceUntilIdle()

        assertEquals(listOf("rock"), viewModel.state.value.recentSearches)
    }

    @Test
    fun `local-only commit persists recent search`() = runTest(testDispatcher) {
        val offlineFlow = MutableStateFlow(true)
        val offlineManager = mockk<OfflineModeManager>()
        every { offlineManager.isOffline } returns offlineFlow
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.put(any(), any()) } returns true

        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao>(relaxed = true)
        val localSearch = mockk<LocalSearchRepository>()
        coEvery { localSearch.search("rock", any(), playableOnly = true) } returns LocalSearchHit(
            tracks = listOf(
                TrackEntity(
                    id = "t1",
                    title = "Rock Song",
                    artist = "Artist",
                    coverArtUrl = "",
                    durationSeconds = 100,
                    isDownloaded = true,
                ),
            ),
        )

        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                trackDao,
                metadataDao,
                mockk(relaxed = true), // playlistDao
                localSearch,
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        // Force NetworkAvailability so LocalOnlyPolicy treats offline as local-only.
        NetworkAvailabilityHolder.resetForTests(false)
        viewModel.onQueryChanged("rock")
        viewModel.search(commitRecent = true)
        advanceUntilIdle()

        assertEquals(listOf("rock"), viewModel.state.value.recentSearches)
        coVerify(exactly = 0) { repository.search(any(), any(), any(), any()) }
        NetworkAvailabilityHolder.resetForTests(true)
    }

    @Test
    fun `search skips API call when offline and shows playable results only`() = runTest(testDispatcher) {
        val offlineFlow = MutableStateFlow(true)
        val offlineManager = mockk<OfflineModeManager>()
        every { offlineManager.isOffline } returns offlineFlow
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"

        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao>(relaxed = true)
        val localSearch = mockk<LocalSearchRepository>()
        val playable = TrackEntity(
            id = "t1",
            title = "Cached Song",
            artist = "Artist",
            coverArtUrl = "",
            durationSeconds = 100,
            isDownloaded = true,
        )
        coEvery { localSearch.search("test", any(), playableOnly = true) } returns LocalSearchHit(
            tracks = listOf(playable),
        )

        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                trackDao,
                metadataDao,
                mockk(relaxed = true), // playlistDao
                localSearch,
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("test")
        viewModel.search()
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.search(any(), any(), any(), any()) }
        coVerify(exactly = 1) { localSearch.search("test", any(), playableOnly = true) }
        assertFalse(viewModel.state.value.isLoading)
        assertTrue(viewModel.state.value.filterDownloaded)
        assertEquals(1, viewModel.state.value.tracks.size)
        assertEquals("t1", viewModel.state.value.tracks[0].id)
    }

    @Test
    fun `search playable-only when OS network lost without Simulate Offline`() = runTest(testDispatcher) {
        NetworkAvailabilityHolder.resetForTests(false)
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"

        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao>(relaxed = true)
        val localSearch = mockk<LocalSearchRepository>()
        coEvery { localSearch.search("air", any(), playableOnly = true) } returns LocalSearchHit()

        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                trackDao,
                metadataDao,
                mockk(relaxed = true), // playlistDao
                localSearch,
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        assertTrue(viewModel.isLocalOnly())
        viewModel.onQueryChanged("air")
        viewModel.search()
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.search(any(), any(), any(), any()) }
        coVerify(exactly = 1) { localSearch.search("air", any(), playableOnly = true) }
        assertTrue(viewModel.state.value.filterDownloaded)
    }

    @Test
    fun `OS network loss mid-session re-runs active search as playable-only`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
            SearchResults(
                tracks = listOf(Track("online1", "Online", duration = 1)),
            )
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao>(relaxed = true)
        val localSearch = mockk<LocalSearchRepository>()
        coEvery { localSearch.search("mid", any(), playableOnly = false) } returns LocalSearchHit()
        coEvery { localSearch.search("mid", any(), playableOnly = true) } returns LocalSearchHit(
            tracks = listOf(
                TrackEntity(
                    id = "local1",
                    title = "Local",
                    artist = "A",
                    coverArtUrl = "",
                    durationSeconds = 1,
                    isDownloaded = true,
                ),
            ),
        )
        coEvery { trackDao.getTracksByIds(any()) } returns emptyList()

        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                trackDao,
                metadataDao,
                mockk(relaxed = true), // playlistDao
                localSearch,
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("mid")
        viewModel.search()
        advanceUntilIdle()
        assertEquals("online1", viewModel.state.value.tracks.firstOrNull()?.id)

        NetworkAvailabilityHolder.resetForTests(false)
        advanceUntilIdle()

        coVerify(atLeast = 1) { localSearch.search("mid", any(), playableOnly = true) }
        assertEquals("local1", viewModel.state.value.tracks.firstOrNull()?.id)
        assertTrue(viewModel.state.value.filterDownloaded)
    }

    @Test
    fun `observeLocalOnly tolerates missing offline flow`() = runTest(testDispatcher) {
        val broken = mockk<OfflineModeManager>()
        every { broken.isOffline } throws RuntimeException("no flow")
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true), // playlistDao
                mockk(relaxed = true), // localSearch
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                broken,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        advanceUntilIdle()
        assertFalse(viewModel.isLocalOnly())
    }

    @Test
    fun `observeLocalOnly skips re-search when no active query`() = runTest(testDispatcher) {
        val trackDao = mockk<TrackDao>(relaxed = true)
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                trackDao,
                mockk(relaxed = true),
                mockk(relaxed = true), // playlistDao
                mockk(relaxed = true), // localSearch
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        advanceUntilIdle()
        NetworkAvailabilityHolder.resetForTests(false)
        advanceUntilIdle()
        coVerify(exactly = 0) { trackDao.searchPlayableTracks(any()) }
        assertTrue(viewModel.isLocalOnly())
    }

    @Test
    fun `setFilterDownloaded refuse clear while local-only`() = runTest(testDispatcher) {
        val offlineFlow = MutableStateFlow(true)
        val offlineManager = mockk<OfflineModeManager>()
        every { offlineManager.isOffline } returns offlineFlow
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true), // playlistDao
                mockk(relaxed = true), // localSearch
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.setFilterDownloaded(true)
        viewModel.setFilterDownloaded(false)
        assertTrue(viewModel.state.value.filterDownloaded)
    }

    @Test
    fun `catch block reapplies download filter on API failure`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any()) } throws
            RuntimeException("Network error")

        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true), // playlistDao
                mockk(relaxed = true), // localSearch
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("test")
        viewModel.search()
        advanceUntilIdle()

        val state = viewModel.state.first { !it.isLoading }
        assertTrue(state.hasSearched)
        // Should not crash — filterDownloaded remains false by default
        assertEquals(0, state.tracks.size)
    }

    @Test
    fun `catch block filters cached tracks when filterDownloaded is true`() = runTest(testDispatcher) {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao>(relaxed = true)
        val localSearch = mockk<LocalSearchRepository>()
        val t1 = TrackEntity(
            id = "t1",
            title = "Track 1",
            artist = "Artist",
            artistId = "a1",
            albumId = "al1",
            coverArtUrl = "",
            durationSeconds = 200,
            isDownloaded = true,
            cachedFilePath = null,
        )
        val t2 = TrackEntity(
            id = "t2",
            title = "Track 2",
            artist = "Artist",
            artistId = "a1",
            albumId = "al1",
            coverArtUrl = "",
            durationSeconds = 180,
            isDownloaded = false,
            cachedFilePath = null,
        )
        coEvery { localSearch.search("test", any(), playableOnly = false) } returns
            LocalSearchHit(tracks = listOf(t1, t2))
        coEvery { trackDao.getTracksByIds(listOf("t1", "t2")) } returns listOf(t1)
        coEvery { repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any()) } throws
            RuntimeException("Network error")
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"

        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                trackDao,
                metadataDao,
                mockk(relaxed = true), // playlistDao
                localSearch,
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("test")
        viewModel.setFilterDownloaded(true)
        viewModel.search()
        advanceUntilIdle()

        val state = viewModel.state.first { !it.isLoading }
        assertTrue(state.hasSearched)
        assertEquals(2, state.allTracks.size)
        assertEquals(1, state.tracks.size)
        assertEquals("t1", state.tracks[0].id)
    }

    @Test
    fun `loadMoreSearchResults skips when local-only`() = runTest(testDispatcher) {
        NetworkAvailabilityHolder.resetForTests(false)
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true), // playlistDao
                mockk(relaxed = true), // localSearch
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("more")
        viewModel.loadMoreSearchResults()
        advanceUntilIdle()
        coVerify(exactly = 0) { repository.search(any(), any(), any(), any()) }
    }

    @Test
    fun `search short query is no-op`() = runTest(testDispatcher) {
        viewModel.onQueryChanged("a")
        viewModel.search()
        advanceUntilIdle()
        coVerify(exactly = 0) { repository.search(any(), any(), any(), any()) }
        assertFalse(viewModel.state.value.hasSearched)
    }

    @Test
    fun `setFilterType updates state`() = runTest(testDispatcher) {
        viewModel.setFilterType(SearchFilterType.SONGS)
        assertEquals(SearchFilterType.SONGS, viewModel.state.value.filterType)
    }

    @Test
    fun `setFilterDownloaded applies and clears when online`() = runTest(testDispatcher) {
        NetworkAvailabilityHolder.resetForTests(true)
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true), // playlistDao
                mockk(relaxed = true), // localSearch
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                mockk<OfflineModeManager>(relaxed = true),
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        // Seed state via search failure path with empty results
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
            SearchResults(
                tracks = listOf(Track("t1", "A", duration = 1), Track("t2", "B", duration = 1)),
            )
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.searchAllTracks(any()) } returns emptyList()
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(
            TrackEntity(id = "t1", title = "A", artist = "", coverArtUrl = "", isDownloaded = true),
        )
        val metadataDao = mockk<com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao>(relaxed = true)
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                trackDao,
                metadataDao,
                mockk(relaxed = true), // playlistDao
                mockk(relaxed = true), // localSearch
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                mockk(relaxed = true),
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("ab")
        viewModel.search()
        advanceUntilIdle()
        viewModel.setFilterDownloaded(true)
        assertTrue(viewModel.state.value.filterDownloaded)
        assertEquals(1, viewModel.state.value.tracks.size)
        viewModel.setFilterDownloaded(false)
        assertFalse(viewModel.state.value.filterDownloaded)
        assertEquals(2, viewModel.state.value.tracks.size)
    }

    @Test
    fun `search unions local artist when server returns other artists`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao>(relaxed = true)
        val localSearch = mockk<LocalSearchRepository>()
        coEvery { localSearch.search("rare", any(), playableOnly = false) } returns LocalSearchHit(
            artists = listOf(
                com.lucasdss.ftpmusic.app.data.db.CachedArtistEntity(id = "local-x", name = "Rare Artist X"),
            ),
        )
        val serverArtists = (1..20).map { Artist("s$it", "Server Artist $it") }
        coEvery {
            repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns SearchResults(artists = serverArtists)

        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                trackDao,
                metadataDao,
                mockk(relaxed = true), // playlistDao
                localSearch,
                mockk(relaxed = true), // searchIndexRebuilder
                mockk(relaxed = true), // metadataSyncWorker
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("rare")
        viewModel.search()
        advanceUntilIdle()

        val artists = viewModel.state.value.artists
        assertTrue("local artist must survive server page", artists.any { it.id == "local-x" })
        assertTrue(artists.size >= 21)
    }

    @Test
    fun `onDiscoverArtistTap navigates after stub upsert`() = runTest(testDispatcher) {
        val metadataDao = mockk<com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao>(relaxed = true)
        val rebuilder = mockk<com.lucasdss.ftpmusic.app.data.search.SearchIndexRebuilder>(relaxed = true)
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                mockk(relaxed = true),
                metadataDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                rebuilder,
                mockk(relaxed = true),
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        val navigated = mutableListOf<String>()
        val hit = DiscoverArtistHit(
            name = "Ext Artist",
            mbid = "mbid-1",
            inLibrary = false,
            localArtistId = null,
            source = "musicbrainz",
        )
        viewModel.onDiscoverArtistTap(hit) { navigated.add(it) }
        advanceUntilIdle()
        assertEquals(listOf("mb:mbid-1"), navigated)
        coVerify {
            metadataDao.upsertArtistsPreserveEnrich(match { it.single().id == "mb:mbid-1" })
        }
        coVerify { rebuilder.indexArtistStub("mb:mbid-1", "Ext Artist", "mbid-1") }
    }

    @Test
    fun `loadMoreSearchResults preserves BM25 ranks from state`() = runTest(testDispatcher) {
        val localSearch = mockk<LocalSearchRepository>(relaxed = true)
        val metadataDao = mockk<com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        every { storage.get(any()) } returns null
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { localSearch.search(any(), any(), any()) } returns LocalSearchHit(
            tracks = listOf(
                TrackEntity(id = "weak", title = "zzz weak", artist = "A"),
                TrackEntity(id = "strong", title = "strong hit", artist = "A"),
            ),
            ftsRanks = mapOf("strong" to 0.1, "weak" to 5.0),
        )
        coEvery {
            repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns SearchResults()
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                trackDao,
                metadataDao,
                mockk(relaxed = true),
                localSearch,
                mockk(relaxed = true),
                mockk(relaxed = true),
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("strong")
        viewModel.search()
        advanceUntilIdle()
        val afterSearch = viewModel.state.value
        assertEquals(mapOf("strong" to 0.1, "weak" to 5.0), afterSearch.ftsRanks)
        assertEquals("strong", afterSearch.tracks.first().id)

        coEvery {
            repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns SearchResults(
            tracks = listOf(Track("extra", "extra song", "A")),
        )
        viewModel.loadMoreSearchResults()
        advanceUntilIdle()
        assertEquals("strong", viewModel.state.value.tracks.first().id)
        assertEquals(mapOf("strong" to 0.1, "weak" to 5.0), viewModel.state.value.ftsRanks)
    }

    @Test
    fun `onQueryChanged clears ftsRanks immediately`() = runTest(testDispatcher) {
        val localSearch = mockk<LocalSearchRepository>(relaxed = true)
        every { storage.get(any()) } returns null
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { localSearch.search(any(), any(), any()) } returns LocalSearchHit(
            tracks = listOf(TrackEntity(id = "t1", title = "Song")),
            ftsRanks = mapOf("t1" to 0.2),
        )
        coEvery {
            repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns SearchResults()
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                localSearch,
                mockk(relaxed = true),
                mockk(relaxed = true),
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("so")
        viewModel.search()
        advanceUntilIdle()
        assertEquals(mapOf("t1" to 0.2), viewModel.state.value.ftsRanks)
        viewModel.onQueryChanged("son")
        assertTrue(viewModel.state.value.ftsRanks.isEmpty())
        assertNull(viewModel.state.value.searchError)
    }

    @Test
    fun `server search failure sets searchError with library message`() = runTest(testDispatcher) {
        val localSearch = mockk<LocalSearchRepository>(relaxed = true)
        every { storage.get(any()) } returns null
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { localSearch.search(any(), any(), any()) } returns LocalSearchHit(
            tracks = listOf(TrackEntity(id = "t1", title = "Song")),
        )
        coEvery {
            repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any())
        } throws RuntimeException("network")
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                localSearch,
                mockk(relaxed = true),
                mockk(relaxed = true),
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("so")
        viewModel.search()
        advanceUntilIdle()
        assertEquals("Server unavailable — showing library", viewModel.state.value.searchError)
        assertEquals(1, viewModel.state.value.tracks.size)
    }

    @Test
    fun `loadMore failure sets searchError and does not clear results`() = runTest(testDispatcher) {
        val localSearch = mockk<LocalSearchRepository>(relaxed = true)
        every { storage.get(any()) } returns null
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { localSearch.search(any(), any(), any()) } returns LocalSearchHit(
            tracks = listOf(TrackEntity(id = "t1", title = "Song")),
        )
        coEvery {
            repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns SearchResults(tracks = listOf(Track("t1", "Song"))) andThenThrows RuntimeException("boom")
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                localSearch,
                mockk(relaxed = true),
                mockk(relaxed = true),
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("so")
        viewModel.search()
        advanceUntilIdle()
        assertNull(viewModel.state.value.searchError)
        viewModel.loadMoreSearchResults()
        advanceUntilIdle()
        assertEquals("Server unavailable — showing library", viewModel.state.value.searchError)
        assertTrue(viewModel.state.value.tracks.isNotEmpty())
    }

    @Test
    fun `cancelled server search does not set searchError`() = runTest(testDispatcher) {
        val localSearch = mockk<LocalSearchRepository>(relaxed = true)
        every { storage.get(any()) } returns null
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { localSearch.search(any(), any(), any()) } returns LocalSearchHit(
            tracks = listOf(TrackEntity(id = "t1", title = "Song")),
        )
        coEvery {
            repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            kotlinx.coroutines.delay(10_000)
            SearchResults()
        }
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                localSearch,
                mockk(relaxed = true),
                mockk(relaxed = true),
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("so")
        viewModel.search()
        testDispatcher.scheduler.advanceTimeBy(50)
        viewModel.onQueryChanged("song")
        advanceUntilIdle()
        assertNull(viewModel.state.value.searchError)
    }

    @Test
    fun `cacheServerResults uses preserve-enrich album and artist upserts`() = runTest(testDispatcher) {
        val localSearch = mockk<LocalSearchRepository>(relaxed = true)
        val metadataDao = mockk<com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        every { storage.get(any()) } returns null
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { localSearch.search(any(), any(), any()) } returns LocalSearchHit()
        coEvery {
            repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns SearchResults(
            artists = listOf(Artist(id = "ar1", name = "Artist")),
            albums = listOf(Album(id = "al1", name = "Album", artist = "Artist")),
            tracks = listOf(
                Track(
                    id = "t1",
                    title = "Song",
                    artist = "Artist",
                    albumId = "al1",
                    rgTrackGain = -6.5f,
                    rgAlbumGain = -4f,
                    rgTrackPeak = 0.9f,
                    rgAlbumPeak = 0.95f,
                ),
            ),
        )
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                trackDao,
                metadataDao,
                mockk(relaxed = true),
                localSearch,
                mockk(relaxed = true),
                mockk(relaxed = true),
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("so")
        viewModel.search()
        advanceUntilIdle()
        coVerify { metadataDao.upsertAlbumsPreserveEnrich(match { it.any { a -> a.id == "al1" } }) }
        coVerify { metadataDao.upsertArtistsPreserveEnrich(match { it.any { a -> a.id == "ar1" } }) }
        coVerify(exactly = 0) { metadataDao.upsertAlbums(any()) }
        coVerify(exactly = 0) { metadataDao.upsertArtists(any()) }
        coVerify {
            trackDao.upsertTracksPreserveCache(
                match {
                    it.any { e ->
                        e.id == "t1" &&
                            e.rgTrackGain == -6.5f &&
                            e.rgAlbumGain == -4f &&
                            e.rgTrackPeak == 0.9f &&
                            e.rgAlbumPeak == 0.95f
                    }
                },
            )
        }
    }

    @Test
    fun `server search enrich overlays Room loudness onto thin server tracks`() = runTest(testDispatcher) {
        val localSearch = mockk<LocalSearchRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        every { storage.get(any()) } returns null
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { localSearch.search(any(), any(), any()) } returns LocalSearchHit(
            tracks = listOf(
                TrackEntity(
                    id = "t1",
                    title = "Song",
                    rgTrackGain = -6f,
                    rgLocalGain = -3f,
                    isDownloaded = true,
                ),
            ),
        )
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(
            TrackEntity(
                id = "t1",
                title = "Song",
                rgTrackGain = -6f,
                rgLocalGain = -3f,
                isDownloaded = true,
            ),
        )
        // Thin server hit wins unionById — must enrich Room rg_* / hasLocalAudio back.
        coEvery {
            repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns SearchResults(tracks = listOf(Track(id = "t1", title = "Song")))
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                trackDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                localSearch,
                mockk(relaxed = true),
                mockk(relaxed = true),
                api,
                offlineManager,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
            )
        viewModel.onQueryChanged("so")
        viewModel.search()
        advanceUntilIdle()
        val played = viewModel.state.value.allTracks.single { it.id == "t1" }
        assertEquals(-6f, played.rgTrackGain)
        assertEquals(-3f, played.rgLocalGain)
        assertTrue(played.hasLocalAudio)
    }

    @Test
    fun `loadMore after query change does not merge into new query`() = runTest(testDispatcher) {
        val localSearch = mockk<LocalSearchRepository>(relaxed = true)
        every { storage.get(any()) } returns null
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { localSearch.search(match { it.startsWith("aa") }, any(), any()) } returns LocalSearchHit(
            tracks = listOf(TrackEntity(id = "a1", title = "Alpha")),
        )
        coEvery { localSearch.search(match { it.startsWith("bb") }, any(), any()) } returns LocalSearchHit(
            tracks = listOf(TrackEntity(id = "b1", title = "Beta")),
        )
        coEvery {
            repository.search(
                match { it == "aa" },
                any(),
                any(),
                any(),
                any(),
                any(),
                artistOffset = 0,
                albumOffset = 0,
                songOffset = 0,
            )
        } returns SearchResults(tracks = listOf(Track("a1", "Alpha")))
        coEvery {
            repository.search(
                match { it == "aa" },
                any(),
                any(),
                any(),
                any(),
                any(),
                artistOffset = 50,
                albumOffset = 50,
                songOffset = 50,
            )
        } coAnswers {
            kotlinx.coroutines.delay(5_000)
            SearchResults(tracks = listOf(Track("a2", "Alpha Two")))
        }
        coEvery {
            repository.search(
                match { it == "bb" },
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } returns SearchResults(tracks = listOf(Track("b1", "Beta")))
        viewModel =
            SearchViewModel(
                repository,
                storage,
                genreDao,
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                localSearch,
                mockk(relaxed = true),
                mockk(relaxed = true),
                api,
                offlineManager,
                mockk(relaxed = true), // musicBrainz
                mockk(relaxed = true), // lastFm
                mockk(relaxed = true), // deezer
                mockk(relaxed = true), // listenBrainz
                mockk(relaxed = true), // desiredRepository
                mockk(relaxed = true), // lyricsCache
                mockk(relaxed = true), // favoriteRepository,
                mockk(relaxed = true), // discoverLibraryResolver
                mockk(relaxed = true), // discoverArtistBioEnricher
            )
        viewModel.onQueryChanged("aa")
        viewModel.search()
        advanceUntilIdle()
        assertEquals(listOf("a1"), viewModel.state.value.tracks.map { it.id })
        viewModel.loadMoreSearchResults()
        testDispatcher.scheduler.advanceTimeBy(50)
        viewModel.onQueryChanged("bb")
        viewModel.search()
        advanceUntilIdle()
        assertEquals(listOf("b1"), viewModel.state.value.tracks.map { it.id })
        assertFalse(viewModel.state.value.tracks.any { it.id == "a2" })
    }

    @Test
    fun `local-only search clears discoverAlbums`() = runTest(testDispatcher) {
        val offlineFlow = MutableStateFlow(true)
        val offlineManager = mockk<OfflineModeManager>()
        every { offlineManager.isOffline } returns offlineFlow
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        val localSearch = mockk<LocalSearchRepository>()
        coEvery { localSearch.search(any(), any(), playableOnly = true) } returns LocalSearchHit(
            tracks = listOf(TrackEntity(id = "t1", title = "Song", artist = "A")),
        )
        viewModel = SearchViewModel(
            repository, storage, genreDao,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            localSearch, mockk(relaxed = true), mockk(relaxed = true), api, offlineManager,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), desiredRepo, mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), // discoverLibraryResolver
            mockk(relaxed = true), // discoverArtistBioEnricher
        )
        NetworkAvailabilityHolder.resetForTests(false)
        viewModel.onQueryChanged("so")
        viewModel.search(commitRecent = false)
        advanceUntilIdle()
        assertTrue(viewModel.state.value.discoverAlbums.isEmpty())
        assertTrue(viewModel.state.value.discoverArtists.isEmpty())
        assertFalse(viewModel.state.value.isDiscoverLoading)
        NetworkAvailabilityHolder.resetForTests(true)
    }

    @Test
    fun `empty query clears discoverAlbums`() = runTest(testDispatcher) {
        viewModel.onQueryChanged("")
        assertTrue(viewModel.state.value.discoverAlbums.isEmpty())
        assertTrue(viewModel.state.value.discoverArtists.isEmpty())
        assertFalse(viewModel.state.value.isDiscoverLoading)
    }

    @Test
    fun `addDiscoverArtistDesired delegates identity to repository`() = runTest(testDispatcher) {
        viewModel.addDiscoverArtistDesired(
            DiscoverArtistHit(name = "Daft Punk", deezerId = "27", source = "deezer"),
        )
        advanceUntilIdle()
        coVerify {
            desiredRepo.addDesired(
                entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ARTIST,
                title = "Daft Punk",
                artistName = null,
                albumName = null,
                musicbrainzId = null,
                deezerId = "27",
                source = "deezer",
                note = null,
                imageUrl = null,
                description = null,
                extraJson = null,
                matchedLocalId = null,
            )
        }
    }

    @Test
    fun `addDiscoverArtistDesired skips when in library`() = runTest(testDispatcher) {
        viewModel.addDiscoverArtistDesired(
            DiscoverArtistHit(
                name = "Guns N' Roses",
                source = "deezer",
                inLibrary = true,
                localArtistId = "ar-1",
            ),
        )
        advanceUntilIdle()
        coVerify(exactly = 0) {
            desiredRepo.addDesired(
                entityType = any(),
                title = any(),
                artistName = any(),
                albumName = any(),
                musicbrainzId = any(),
                deezerId = any(),
                source = any(),
                note = any(),
                imageUrl = any(),
                description = any(),
                extraJson = any(),
                matchedLocalId = any(),
            )
        }
    }

    @Test
    fun `addDiscoverArtistDesired prefers biography over disambiguation`() = runTest(testDispatcher) {
        viewModel.addDiscoverArtistDesired(
            DiscoverArtistHit(
                name = "Band",
                source = "musicbrainz",
                biography = "Full bio",
                disambiguation = "short",
            ),
        )
        advanceUntilIdle()
        coVerify {
            desiredRepo.addDesired(
                entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ARTIST,
                title = "Band",
                artistName = null,
                albumName = null,
                musicbrainzId = null,
                deezerId = null,
                source = "musicbrainz",
                note = null,
                imageUrl = null,
                description = "Full bio",
                extraJson = null,
                matchedLocalId = null,
            )
        }
    }

    @Test
    fun `removeDiscoverArtistDesired uses removeMatching facets`() = runTest(testDispatcher) {
        viewModel.removeDiscoverArtistDesired(
            DiscoverArtistHit(
                name = "Ext Artist",
                mbid = null,
                deezerId = "99",
                source = "deezer",
            ),
        )
        advanceUntilIdle()
        coVerify {
            desiredRepo.removeMatching(
                entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ARTIST,
                title = "Ext Artist",
                musicbrainzId = null,
                deezerId = "99",
            )
        }
    }

    @Test
    fun `removeDiscoverAlbumDesired uses removeMatching facets`() = runTest(testDispatcher) {
        viewModel.removeDiscoverAlbumDesired(
            DiscoverAlbumHit(
                title = "Discovery",
                artistName = "Daft Punk",
                deezerId = "5",
                source = "deezer",
            ),
        )
        advanceUntilIdle()
        coVerify {
            desiredRepo.removeMatching(
                entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ALBUM,
                title = "Discovery",
                artistName = "Daft Punk",
                musicbrainzId = null,
                deezerId = "5",
            )
        }
    }

    @Test
    fun `removeDiscoverTrackDesired uses removeMatching facets`() = runTest(testDispatcher) {
        viewModel.removeDiscoverTrackDesired(
            DiscoverTrackHit(
                title = "One More Time",
                artistName = "Daft Punk",
                deezerId = "3135556",
            ),
        )
        advanceUntilIdle()
        coVerify {
            desiredRepo.removeMatching(
                entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_TRACK,
                title = "One More Time",
                artistName = "Daft Punk",
                musicbrainzId = null,
                deezerId = "3135556",
            )
        }
    }

    @Test
    fun `desiredIdentityKeyForArtist deezer key present in alias set after mb upgrade`() {
        val hit = DiscoverArtistHit(name = "Ext Artist", deezerId = "99", source = "deezer")
        val hitKey = viewModel.desiredIdentityKeyForArtist(hit)
        val upgraded = com.lucasdss.ftpmusic.app.data.db.DesiredItemEntity(
            id = "1",
            identityKey = "mb:ARTIST:mbid-1",
            entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ARTIST,
            title = "Ext Artist",
            musicbrainzId = "mbid-1",
            deezerId = "99",
            source = "musicbrainz",
        )
        val aliases = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.aliasKeys(upgraded)
        assertTrue(hitKey in aliases)
    }

    @Test
    fun `isDiscoverArtistDesired true for mb hit when stored row is deezer-only`() {
        val hit = DiscoverArtistHit(
            name = "Ext Artist",
            mbid = "mbid-1",
            deezerId = "99",
            source = "musicbrainz",
        )
        val dzOnly = com.lucasdss.ftpmusic.app.data.db.DesiredItemEntity(
            id = "1",
            identityKey = "dz:ARTIST:99",
            entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ARTIST,
            title = "Ext Artist",
            deezerId = "99",
            source = "deezer",
        )
        val keys = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.aliasKeys(dzOnly)
        assertTrue(viewModel.isDiscoverArtistDesired(hit, keys))
    }
}
