package com.lucasdss.ftpmusic.app.ui.library

import com.lucasdss.ftpmusic.app.data.cache.CellularMediaPolicy
import com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.CachedArtistEntity
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.GenreDao
import com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.model.SearchResults
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.repository.SearchRepository
import com.lucasdss.ftpmusic.app.data.search.LocalSearchHit
import com.lucasdss.ftpmusic.app.data.search.LocalSearchRepository
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.NetworkAvailabilityHolder
import com.lucasdss.ftpmusic.app.ui.search.SearchViewModel
import androidx.lifecycle.ViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Wi-Fi → cellular LOCAL_ONLY, and a policy change while already on cellular,
 * must reload playable Room browse/search and must not call the API again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CellularHardLocalDoesNotReloadBrowseTest {

    private val testDispatcher = StandardTestDispatcher()
    private val createdViewModels = mutableListOf<ViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        NetworkAvailabilityHolder.resetForTests(true)
        NetworkPolicyState.resetForTests(
            policy = CellularMediaPolicy.AUTO_CACHE,
            wifiOrEthernet = true,
        )
    }

    @After
    fun tearDown() {
        // Cancel observeLocalOnly collectors before resetMain — otherwise a later
        // NetworkPolicyState write (e.g. CastButtonStateTest) resumes onto a missing Main.
        createdViewModels.forEach { clearViewModel(it) }
        createdViewModels.clear()
        NetworkPolicyState.resetForTests()
        NetworkAvailabilityHolder.resetForTests(true)
        Dispatchers.resetMain()
    }

    private fun clearViewModel(viewModel: ViewModel) {
        // lifecycle-viewmodel 2.10+ renamed clear$lifecycle_viewmodel_release → clear$lifecycle_viewmodel
        val clear = listOf(
            "clear\$lifecycle_viewmodel",
            "clear\$lifecycle_viewmodel_release",
        ).firstNotNullOf { name ->
            runCatching { ViewModel::class.java.getDeclaredMethod(name) }.getOrNull()
        }
        clear.isAccessible = true
        clear.invoke(viewModel)
    }

    @Test
    fun `search wifi to cell LOCAL_ONLY reloads playable room with zero api`() = runTest(testDispatcher) {
        val harness = searchHarness()
        harness.search("cell")
        advanceUntilIdle()
        assertFalse(harness.viewModel.isLocalOnly())
        assertEquals("online1", harness.viewModel.state.value.tracks.first().id)
        assertEquals(0, harness.playableSearches())
        val apiBefore = harness.apiSearches()

        NetworkPolicyState.cellularMediaPolicy = CellularMediaPolicy.LOCAL_ONLY
        advanceUntilIdle()
        assertFalse(harness.viewModel.isLocalOnly())
        assertEquals(0, harness.playableSearches())
        assertEquals(apiBefore, harness.apiSearches())

        NetworkPolicyState.wifiOrEthernet = false
        advanceUntilIdle()

        assertTrue(harness.viewModel.isLocalOnly())
        assertTrue(harness.playableSearches() >= 1)
        assertEquals(apiBefore, harness.apiSearches())
        assertEquals("local1", harness.viewModel.state.value.tracks.first().id)
        assertTrue(harness.viewModel.state.value.filterDownloaded)
        settleOnline()
    }

    @Test
    fun `search policy to LOCAL_ONLY while cellular reloads playable room with zero api`() =
        runTest(testDispatcher) {
            val harness = searchHarness()
            harness.search("cell")
            advanceUntilIdle()
            val apiBefore = harness.apiSearches()
            assertTrue(apiBefore > 0)

            NetworkPolicyState.wifiOrEthernet = false
            advanceUntilIdle()
            assertFalse(harness.viewModel.isLocalOnly())
            assertEquals(0, harness.playableSearches())
            assertEquals(apiBefore, harness.apiSearches())

            NetworkPolicyState.cellularMediaPolicy = CellularMediaPolicy.MINIMAL
            advanceUntilIdle()
            assertFalse(harness.viewModel.isLocalOnly())
            assertEquals(0, harness.playableSearches())
            assertEquals(apiBefore, harness.apiSearches())

            NetworkPolicyState.cellularMediaPolicy = CellularMediaPolicy.LOCAL_ONLY
            advanceUntilIdle()
            assertTrue(harness.viewModel.isLocalOnly())
            assertTrue(harness.playableSearches() >= 1)
            assertEquals(apiBefore, harness.apiSearches())
            assertEquals("local1", harness.viewModel.state.value.tracks.first().id)
            settleOnline()
        }

    @Test
    fun `library wifi to cell LOCAL_ONLY reloads offline artists with zero api`() = runTest(testDispatcher) {
        val harness = libraryHarness()
        advanceUntilIdle()
        assertFalse(harness.viewModel.isLocalOnly())
        assertEquals("api-1", harness.viewModel.state.value.artists.first().id)
        assertEquals(0, harness.offlineArtistLoads())
        val artistsBefore = harness.artistApiCalls()
        val albumsBefore = harness.albumApiCalls()
        assertTrue(artistsBefore > 0)

        NetworkPolicyState.cellularMediaPolicy = CellularMediaPolicy.LOCAL_ONLY
        advanceUntilIdle()
        assertFalse(harness.viewModel.isLocalOnly())
        assertEquals(0, harness.offlineArtistLoads())
        assertEquals(artistsBefore, harness.artistApiCalls())
        assertEquals(albumsBefore, harness.albumApiCalls())

        NetworkPolicyState.wifiOrEthernet = false
        advanceUntilIdle()

        assertTrue(harness.viewModel.isLocalOnly())
        assertTrue(harness.offlineArtistLoads() >= 1)
        assertEquals(artistsBefore, harness.artistApiCalls())
        assertEquals(albumsBefore, harness.albumApiCalls())
        assertEquals("room-1", harness.viewModel.state.value.artists.first().id)
        settleOnline()
    }

    @Test
    fun `library policy to LOCAL_ONLY while cellular reloads offline artists with zero api`() =
        runTest(testDispatcher) {
            val harness = libraryHarness()
            advanceUntilIdle()
            val artistsBefore = harness.artistApiCalls()
            val albumsBefore = harness.albumApiCalls()
            assertTrue(artistsBefore > 0)

            NetworkPolicyState.wifiOrEthernet = false
            advanceUntilIdle()
            assertFalse(harness.viewModel.isLocalOnly())
            assertEquals(0, harness.offlineArtistLoads())
            assertEquals(artistsBefore, harness.artistApiCalls())

            NetworkPolicyState.cellularMediaPolicy = CellularMediaPolicy.MINIMAL
            advanceUntilIdle()
            assertFalse(harness.viewModel.isLocalOnly())
            assertEquals(0, harness.offlineArtistLoads())
            assertEquals(artistsBefore, harness.artistApiCalls())
            assertEquals(albumsBefore, harness.albumApiCalls())

            NetworkPolicyState.cellularMediaPolicy = CellularMediaPolicy.LOCAL_ONLY
            advanceUntilIdle()
            assertTrue(harness.viewModel.isLocalOnly())
            assertTrue(harness.offlineArtistLoads() >= 1)
            assertEquals(artistsBefore, harness.artistApiCalls())
            assertEquals(albumsBefore, harness.albumApiCalls())
            assertEquals("room-1", harness.viewModel.state.value.artists.first().id)
            settleOnline()
        }

    private fun TestScope.settleOnline() {
        NetworkPolicyState.resetForTests()
        NetworkAvailabilityHolder.resetForTests(true)
        advanceUntilIdle()
    }

    private fun searchHarness(): SearchHarness {
        var apiSearches = 0
        var playableSearches = 0
        val repository = mockk<SearchRepository>()
        val localSearch = mockk<LocalSearchRepository>()
        val storage = mockk<SecureStorage>(relaxed = true)
        val offlineFlow = MutableStateFlow(false)
        val offline = mockk<OfflineModeManager>(relaxed = true)
        every { offline.isOffline } returns offlineFlow
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery {
            repository.search(any(), any(), any(), any(), any(), any(), any(), any(), any())
        } answers {
            apiSearches++
            SearchResults(tracks = listOf(Track("online1", "Online", duration = 1)))
        }
        coEvery { localSearch.search(any(), any(), playableOnly = false) } returns LocalSearchHit()
        coEvery { localSearch.search(any(), any(), playableOnly = true) } answers {
            playableSearches++
            LocalSearchHit(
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
        }
        val desired = mockk<com.lucasdss.ftpmusic.app.data.repository.DesiredRepository>(relaxed = true)
        every { desired.observeDesiredIdentityKeys() } returns flowOf(emptySet())
        val viewModel = SearchViewModel(
            repository,
            storage,
            mockk<com.lucasdss.ftpmusic.app.data.db.GenreDao>(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            localSearch,
            mockk(relaxed = true), // searchIndexRebuilder
            mockk(relaxed = true), // metadataSyncWorker
            mockk(relaxed = true), // api
            offline,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            desired,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
        )
        createdViewModels += viewModel
        return SearchHarness(
            viewModel = viewModel,
            apiSearches = { apiSearches },
            playableSearches = { playableSearches },
        )
    }

    private fun libraryHarness(): LibraryHarness {
        var artistApiCalls = 0
        var albumApiCalls = 0
        var offlineArtistLoads = 0
        val api = mockk<SubsonicApi>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        val storage = mockk<SecureStorage>(relaxed = true)
        val offlineFlow = MutableStateFlow(false)
        val offline = mockk<OfflineModeManager>(relaxed = true)
        every { offline.isOffline } returns offlineFlow
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { api.getArtists(any()) } answers {
            artistApiCalls++
            mapOf(
                "subsonic-response" to mapOf(
                    "artists" to mapOf(
                        "index" to listOf(
                            mapOf("artist" to listOf(mapOf("id" to "api-1", "name" to "Api"))),
                        ),
                    ),
                ),
            )
        }
        coEvery { api.getAlbumList2(any(), any(), any(), any()) } answers {
            albumApiCalls++
            mapOf("subsonic-response" to mapOf("albumList2" to mapOf("album" to emptyList<Any>())))
        }
        coEvery { metadataDao.getAllArtists() } returns emptyList()
        coEvery { metadataDao.getOfflineArtists() } answers {
            offlineArtistLoads++
            listOf(CachedArtistEntity(id = "room-1", name = "Room"))
        }
        coEvery { metadataDao.getAllAlbums() } returns emptyList()
        coEvery { metadataDao.getOfflineAlbums() } returns emptyList()
        val sync = mockk<MetadataSyncWorker>(relaxed = true)
        every { sync.homeRecentRevision } returns MutableStateFlow(0L)
        every { sync.homeRecentIds() } returns emptyList()
        val viewModel = LibraryViewModel(
            api,
            mockk<TrackDao>(relaxed = true),
            mockk<GenreDao>(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            metadataDao,
            sync,
            mockk(relaxed = true),
            storage,
            mockk(relaxed = true),
            offline,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            ioDispatcher = testDispatcher,
        )
        createdViewModels += viewModel
        return LibraryHarness(
            viewModel = viewModel,
            artistApiCalls = { artistApiCalls },
            albumApiCalls = { albumApiCalls },
            offlineArtistLoads = { offlineArtistLoads },
        )
    }

    private class SearchHarness(
        val viewModel: SearchViewModel,
        val apiSearches: () -> Int,
        val playableSearches: () -> Int,
    ) {
        fun search(query: String) {
            viewModel.onQueryChanged(query)
            viewModel.search()
        }
    }

    private class LibraryHarness(
        val viewModel: LibraryViewModel,
        val artistApiCalls: () -> Int,
        val albumApiCalls: () -> Int,
        val offlineArtistLoads: () -> Int,
    )
}
