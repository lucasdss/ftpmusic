package com.lucasdss.ftpmusic.app.ui.artist

import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.AlbumYearRow
import com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity
import com.lucasdss.ftpmusic.app.data.db.CachedArtistEntity
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.data.sort.ArtistSongsSort
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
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
class ArtistDetailViewModelTest {

    private val api: SubsonicApi = mockk()
    private val storage: SecureStorage = mockk(relaxed = true)
    private val playbackManager: PlaybackManager = mockk(relaxed = true)
    private val metadataDao: CachedMetadataDao = mockk(relaxed = true)
    private val trackDao: TrackDao = mockk(relaxed = true)
    private val offlineModeManager: OfflineModeManager = mockk(relaxed = true)
    private val musicBrainzService: com.lucasdss.ftpmusic.app.data.network.MusicBrainzService = mockk(relaxed = true)
    private val lastFmService: com.lucasdss.ftpmusic.app.data.network.LastFmService = mockk(relaxed = true)
    private val cacheService: com.lucasdss.ftpmusic.app.data.cache.CacheService = mockk(relaxed = true)
    private val downloadManager: com.lucasdss.ftpmusic.app.data.cache.DownloadManager = mockk(relaxed = true)
    private val playlistDao: com.lucasdss.ftpmusic.app.data.db.PlaylistDao = mockk(relaxed = true)
    private val playlistRepo: com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository = mockk(relaxed = true)
    private val favoriteRepository: com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository = mockk(relaxed = true)

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var viewModel: ArtistDetailViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        // Existing pagination tests assert the title A–Z keyset; ADR-0152 makes
        // play count the default, so pin the browse sort here unless a test overrides.
        every { storage.get(SecureStorage.KEY_ARTIST_SONGS_SORT) } returns "track_name_asc"
        every { offlineModeManager.isOffline } returns MutableStateFlow(false)
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getStarredArtistIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedArtistIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = ArtistDetailViewModel(
            api, storage, playbackManager, metadataDao, trackDao, offlineModeManager,
            musicBrainzService, lastFmService, cacheService, downloadManager,
            playlistDao, playlistRepo, favoriteRepository,
            mockk(relaxed = true), // desiredRepository
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun buildArtistResponse(name: String, albums: List<Map<String, Any?>>): Map<String, Any> = mapOf(
        "subsonic-response" to mapOf(
            "artist" to mapOf<String, Any?>(
                "id" to "ar-1",
                "name" to name,
                "album" to albums,
            ),
        ),
    )

    private fun cachedAlbum(id: String, name: String, artist: String?, year: Int? = null, coverArt: String? = null) =
        CachedAlbumEntity(id = id, name = name, artist = artist, year = year, coverArt = coverArt)

    @Test
    fun `loadArtist uses cached albums when available without API call`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns listOf(
            cachedAlbum("al-1", "Debut Album", "Test Artist", 2020, "cov-1"),
            cachedAlbum("al-2", "Second Album", "Test Artist", 2022, "cov-2"),
        )

        viewModel.loadArtist("ar-1")
        val state = viewModel.state.first { !it.isLoading && it.albums.isNotEmpty() }

        assertEquals("Test Artist", state.name)
        assertEquals(2, state.albums.size)
        assertEquals("Debut Album", state.albums[0].name)
        assertEquals(2020, state.albums[0].year)
        assertEquals("cov-1", state.albums[0].coverArt)
        assertNull(state.error)
        // Local-first: API must NOT be called when cache has data
        coVerify(exactly = 0) { api.getArtist(any(), any()) }
    }

    @Test
    fun `loadArtist falls back to API when cache is empty and online`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns null
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()

        val albumMaps = listOf(
            mapOf<String, Any?>(
                "id" to "al-1",
                "name" to "Debut Album",
                "artist" to "Test Artist",
                "year" to 2020,
                "coverArt" to "cov-1",
            ),
            mapOf<String, Any?>(
                "id" to "al-2",
                "name" to "Second Album",
                "artist" to "Test Artist",
                "year" to 2022,
                "coverArt" to "cov-2",
            ),
        )
        coEvery { api.getArtist(id = "ar-1", auth = any()) } returns buildArtistResponse("Test Artist", albumMaps)

        viewModel.loadArtist("ar-1")
        val state = viewModel.state.first { !it.isLoading && it.albums.isNotEmpty() }

        assertEquals("Test Artist", state.name)
        assertEquals(2, state.albums.size)
        coVerify(exactly = 1) { api.getArtist(id = "ar-1", auth = any()) }
    }

    @Test
    fun `loadArtist does not call API when offline and cache empty`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { offlineModeManager.isOffline } returns MutableStateFlow(true)
        // Artist NOT cached at all
        coEvery { metadataDao.getArtistById("ar-1") } returns null
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()

        viewModel.loadArtist("ar-1")
        val state = viewModel.state.first { it.error != null }

        assertTrue(state.albums.isEmpty())
        assertNotNull(state.error)
        coVerify(exactly = 0) { api.getArtist(any(), any()) }
    }

    @Test
    fun `loadArtist finds albums by artist name when id match is empty`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        // Artist cached, but albums have NULL artist_id (compilation case like 2Cellos)
        coEvery { metadataDao.getArtistById("ar-2c") } returns CachedArtistEntity(id = "ar-2c", name = "2Cellos")
        coEvery { metadataDao.getAlbumsByArtistId("ar-2c") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName("2Cellos") } returns listOf(
            cachedAlbum("al-1", "Celloverse", "2Cellos", 2015, "cov-1"),
        )

        viewModel.loadArtist("ar-2c")
        val state = viewModel.state.first { !it.isLoading && it.albums.isNotEmpty() }

        assertEquals("2Cellos", state.name)
        assertEquals(1, state.albums.size)
        assertEquals("Celloverse", state.albums[0].name)
        coVerify(exactly = 0) { api.getArtist(any(), any()) }
    }

    @Test
    fun `loadArtist merges id and name matched albums with dedup`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-mix") } returns CachedArtistEntity(id = "ar-mix", name = "Mix Artist")
        // ID match returns 2 albums (one also matches by name — will dedup)
        coEvery { metadataDao.getAlbumsByArtistId("ar-mix") } returns listOf(
            cachedAlbum("al-1", "Album A", "Mix Artist", 2020),
            cachedAlbum("al-2", "Album B", "Mix Artist", 2021),
        )
        // Name match returns the SAME al-2 plus a new al-3 (different artist_id but same name)
        coEvery { metadataDao.getAlbumsByArtistName("Mix Artist") } returns listOf(
            cachedAlbum("al-2", "Album B", "Mix Artist", 2021),
            cachedAlbum("al-3", "Album C", "Mix Artist", 2022),
        )

        viewModel.loadArtist("ar-mix")
        val state = viewModel.state.first { !it.isLoading && it.albums.isNotEmpty() }

        // al-1 (id only), al-2 (both — deduped), al-3 (name only) = 3 distinct
        assertEquals(3, state.albums.size)
        val ids = state.albums.map { it.id }.toSet()
        assertEquals(setOf("al-1", "al-2", "al-3"), ids)
    }

    @Test
    fun `loadArtist sets error on API failure when no cache`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("bad-id") } returns null
        coEvery { metadataDao.getAlbumsByArtistId("bad-id") } returns emptyList()
        coEvery { api.getArtist(id = "bad-id", auth = any()) } throws RuntimeException("Network error")

        viewModel.loadArtist("bad-id")
        val state = viewModel.state.first { it.error != null }

        assertNotNull(state.error)
        assertEquals("Network error", state.error)
        assertTrue(state.albums.isEmpty())
    }

    @Test
    fun `loadArtist preserves coverArt and year from cache`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Artist X")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns listOf(
            cachedAlbum("al-1", "Album A", "Artist X", 2021, "cov-abc"),
            cachedAlbum("al-2", "Album B", "Artist X", null, null),
        )

        viewModel.loadArtist("ar-1")
        val state = viewModel.state.first { !it.isLoading && it.albums.size == 2 }

        assertEquals(2, state.albums.size)
        assertEquals("Album A", state.albums[0].name)
        assertEquals(2021, state.albums[0].year)
        assertEquals("cov-abc", state.albums[0].coverArt)
        assertEquals("Album B", state.albums[1].name)
        assertNull(state.albums[1].year)
        assertNull(state.albums[1].coverArt)
    }

    @Test
    fun `cached album count matches detail page album list`() = runTest(testDispatcher) {
        // Simulates the consistency guarantee: the artist list count (from
        // cached_artists.album_count updated by updateArtistAlbumCounts) matches
        // the number of albums returned by getAlbumsByArtistId.
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"

        // 9 cached albums for AC/DC (not the 11 the getArtists API reported)
        val acdcAlbums = (1..9).map { i -> cachedAlbum("al-$i", "Album $i", "AC/DC") }
        coEvery { metadataDao.getArtistById("ar-acdc") } returns CachedArtistEntity(
            id = "ar-acdc",
            name = "AC/DC",
            albumCount = 9,
        )
        coEvery { metadataDao.getAlbumsByArtistId("ar-acdc") } returns acdcAlbums

        viewModel.loadArtist("ar-acdc")
        val state = viewModel.state.first { !it.isLoading && it.albums.isNotEmpty() }

        assertEquals(
            "Detail page album count must match cached artist count",
            9,
            state.albums.size,
        )
    }

    // ── Cursor-based track pagination ────────────────────────────────────

    private fun trackEntity(id: String, title: String, artistId: String = "ar-1") =
        TrackEntity(id = id, title = title, artist = "Artist", artistId = artistId)

    @Test
    fun `loadArtist loads first page of tracks`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        // First page: 2 tracks (less than page size → hasMore=false)
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns listOf(
            trackEntity("t1", "Alpha"),
            trackEntity("t2", "Beta"),
        )

        viewModel.loadArtist("ar-1")
        val state = viewModel.state.first { !it.isLoading && it.tracks.isNotEmpty() }

        assertEquals(2, state.tracks.size)
        assertEquals("Alpha", state.tracks[0].title)
        assertEquals("Beta", state.tracks[1].title)
        assertFalse("hasMoreTracks must be false when page is not full", state.hasMoreTracks)
    }

    @Test
    fun `loadMoreTracks appends next page using cursor`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        // First page is FULL (50 tracks) → hasMore=true
        val firstPage = (1..50).map { i -> trackEntity("t$i", "Track ${i.toString().padStart(3, '0')}") }
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns firstPage
        // Second page via composite cursor (title, id) after last of page 1
        val secondPage = (51..60).map { i -> trackEntity("t$i", "Track ${i.toString().padStart(3, '0')}") }
        coEvery {
            trackDao.getTracksForArtistViewAfter("ar-1", "Test Artist", "Track 050", "t50", 50)
        } returns secondPage

        viewModel.loadArtist("ar-1")
        val loaded = viewModel.state.first { !it.isLoading && it.tracks.size == 50 }
        assertTrue("hasMoreTracks must be true when page is full", loaded.hasMoreTracks)

        viewModel.loadMoreTracks()
        val more = viewModel.state.first { !it.isLoadingMoreTracks && it.tracks.size == 60 }
        advanceUntilIdle()

        assertEquals(60, more.tracks.size)
        assertEquals("Track 051", more.tracks[50].title)
        assertEquals("Track 060", more.tracks[59].title)
        assertFalse("hasMoreTracks must be false after short page", more.hasMoreTracks)
        coVerify {
            trackDao.getTracksForArtistViewAfter("ar-1", "Test Artist", "Track 050", "t50", 50)
        }
        // Reactions loaded for the new page (merge-always path)
        coVerify { trackDao.getTracksByIds(match { it.contains("t51") }) }
    }

    @Test
    fun `slow page1 reactions do not wipe page2 liked ids`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        val firstPage = (1..50).map { i -> trackEntity("t$i", "Track ${i.toString().padStart(3, '0')}") }
        val secondPage = (51..60).map { i -> trackEntity("t$i", "Track ${i.toString().padStart(3, '0')}") }
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns firstPage
        coEvery {
            trackDao.getTracksForArtistViewAfter("ar-1", "Test Artist", "Track 050", "t50", 50)
        } returns secondPage
        // Page1 reactions hang; page2 returns liked t51 quickly.
        coEvery { trackDao.getTracksByIds(match { ids -> ids.contains("t1") && ids.size == 50 }) } coAnswers {
            kotlinx.coroutines.delay(5_000)
            firstPage
        }
        coEvery { trackDao.getTracksByIds(match { ids -> ids.contains("t51") }) } coAnswers {
            secondPage.map { t ->
                if (t.id == "t51") t.copy(starredAt = 1L) else t
            }
        }

        viewModel.loadArtist("ar-1")
        viewModel.state.first { !it.isLoading && it.tracks.size == 50 }
        viewModel.loadMoreTracks()
        viewModel.state.first { !it.isLoadingMoreTracks && it.tracks.size == 60 }
        // Complete only ready work (page2 reactions); do not drain the 5s page1 delay.
        testDispatcher.scheduler.runCurrent()
        assertTrue("page2 liked id must survive before slow page1 finishes", viewModel.isTrackLiked("t51"))

        testDispatcher.scheduler.advanceTimeBy(5_000)
        testDispatcher.scheduler.runCurrent()
        assertTrue("slow page1 must not wipe page2 likes", viewModel.isTrackLiked("t51"))
    }

    @Test
    fun `loadMoreTracks passes title and id when duplicate titles span pages`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        // Full page ends mid duplicate-title group (same title, ascending ids).
        val firstPage = (1..50).map { i ->
            trackEntity("intro-${i.toString().padStart(3, '0')}", "Intro")
        }
        val secondPage = listOf(
            trackEntity("intro-051", "Intro"),
            trackEntity("zebra-001", "Zebra"),
        )
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns firstPage
        coEvery {
            trackDao.getTracksForArtistViewAfter("ar-1", "Test Artist", "Intro", "intro-050", 50)
        } returns secondPage

        viewModel.loadArtist("ar-1")
        viewModel.state.first { !it.isLoading && it.tracks.size == 50 }
        viewModel.loadMoreTracks()
        val more = viewModel.state.first { !it.isLoadingMoreTracks && it.tracks.size == 52 }
        advanceUntilIdle()

        assertEquals("intro-051", more.tracks[50].id)
        assertEquals("Zebra", more.tracks[51].title)
        coVerify {
            trackDao.getTracksForArtistViewAfter("ar-1", "Test Artist", "Intro", "intro-050", 50)
        }
    }

    @Test
    fun `loadMoreTracks is a no-op when no more tracks`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns
            listOf(trackEntity("t1", "Only One"))

        viewModel.loadArtist("ar-1")
        val loaded = viewModel.state.first { !it.isLoading && it.tracks.size == 1 }
        assertFalse(loaded.hasMoreTracks)

        viewModel.loadMoreTracks()
        advanceUntilIdle()

        // No extra fetch — hasMoreTracks is false
        coVerify(exactly = 1) { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) }
        coVerify(exactly = 0) {
            trackDao.getTracksForArtistViewAfter(any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `default songs sort is most played first via play-count keyset`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_ARTIST_SONGS_SORT) } returns null
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery {
            trackDao.getTracksForArtistViewByPlayCountDesc("ar-1", "Test Artist", 50)
        } returns listOf(
            TrackEntity(id = "hit", title = "Hit", artistId = "ar-1", playCount = 12),
            TrackEntity(id = "deep", title = "Deep Cut", artistId = "ar-1", playCount = 1),
        )

        viewModel.loadArtist("ar-1")
        advanceUntilIdle()
        val state = viewModel.state.value

        assertEquals(ArtistSongsSort.PLAY_COUNT_DESC, state.songsSort)
        assertEquals(listOf("hit", "deep"), state.tracks.map { it.id })
        assertEquals(12, state.tracks[0].playCount)
        assertFalse(state.hasMoreTracks)
    }

    @Test
    fun `saved play-count ascending sort uses ascending keyset`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_ARTIST_SONGS_SORT) } returns "play_count_asc"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery {
            trackDao.getTracksForArtistViewByPlayCountAsc("ar-1", "Test Artist", 50)
        } returns listOf(TrackEntity(id = "deep", title = "Deep Cut", artistId = "ar-1", playCount = 1))

        viewModel.loadArtist("ar-1")
        advanceUntilIdle()
        val state = viewModel.state.value

        assertEquals(ArtistSongsSort.PLAY_COUNT_ASC, state.songsSort)
        coVerify(exactly = 1) { trackDao.getTracksForArtistViewByPlayCountAsc("ar-1", "Test Artist", 50) }
        coVerify(exactly = 0) {
            trackDao.getTracksForArtistViewByPlayCountDesc(any(), any(), any())
        }
    }

    @Test
    fun `random sort loads full catalog once and pages in place`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_ARTIST_SONGS_SORT) } returns "random"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        val catalog = (1..60).map { i -> trackEntity("t$i", "Track ${i.toString().padStart(3, '0')}") }
        coEvery { trackDao.getAllTracksForArtistView("ar-1", "Test Artist") } returns catalog

        viewModel.loadArtist("ar-1")
        // Full-catalog modes sort on Dispatchers.Default; await the committed list.
        val first = viewModel.state.first { !it.isLoadingSongs && it.tracks.isNotEmpty() }
        assertEquals(ArtistSongsSort.RANDOM, first.songsSort)
        assertEquals(50, first.tracks.size)
        assertTrue(first.hasMoreTracks)
        val firstIds = first.tracks.map { it.id }

        viewModel.loadMoreTracks()
        val more = viewModel.state.first { !it.isLoadingMoreTracks && it.tracks.size == 60 }

        // Stable across load-more: same shuffled source, appended slice.
        assertEquals(firstIds, more.tracks.take(50).map { it.id })
        assertEquals(catalog.map { it.id }.toSet(), more.tracks.map { it.id }.toSet())
        assertFalse(more.hasMoreTracks)
        coVerify(exactly = 1) { trackDao.getAllTracksForArtistView("ar-1", "Test Artist") }
    }

    @Test
    fun `album name sort orders album blocks and uses album years only for year mode`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_ARTIST_SONGS_SORT) } returns "album_name_asc"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getAllTracksForArtistView("ar-1", "Test Artist") } returns listOf(
            trackEntity("z1", "Zed").copy(album = "Zebra", albumId = "z", discNumber = 1, trackNumber = 1),
            trackEntity("a2", "Second").copy(album = "Alpha", albumId = "a", discNumber = 1, trackNumber = 2),
            trackEntity("a1", "First").copy(album = "Alpha", albumId = "a", discNumber = 1, trackNumber = 1),
        )

        viewModel.loadArtist("ar-1")
        val state = viewModel.state.first { !it.isLoadingSongs && it.tracks.isNotEmpty() }

        assertEquals(listOf("a1", "a2", "z1"), state.tracks.map { it.id })
        coVerify(exactly = 0) { metadataDao.getAlbumYearRows(any()) }
    }

    @Test
    fun `album year sort puts unknown years last in both directions`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_ARTIST_SONGS_SORT) } returns "album_year_desc"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getAllTracksForArtistView("ar-1", "Test Artist") } returns listOf(
            trackEntity("old", "Old").copy(album = "Old", albumId = "old"),
            trackEntity("new", "New").copy(album = "New", albumId = "new"),
            trackEntity("unknown", "Unknown").copy(album = "Unknown", albumId = "unknown"),
        )
        coEvery { metadataDao.getAlbumYearRows(any()) } returns listOf(
            AlbumYearRow("old", 1990),
            AlbumYearRow("new", 2020),
            AlbumYearRow("unknown", null),
        )

        viewModel.loadArtist("ar-1")
        val state = viewModel.state.first { !it.isLoadingSongs && it.tracks.isNotEmpty() }

        assertEquals(listOf("new", "old", "unknown"), state.tracks.map { it.id })
    }

    @Test
    fun `changing songs sort resets the list and reloads page one`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns
            listOf(trackEntity("a1", "Alpha"))
        coEvery {
            trackDao.getTracksForArtistViewByPlayCountDesc("ar-1", "Test Artist", 50)
        } returns listOf(
            TrackEntity(id = "hit", title = "Hit", artistId = "ar-1", playCount = 9),
        )

        viewModel.loadArtist("ar-1")
        advanceUntilIdle()
        assertEquals(listOf("a1"), viewModel.state.value.tracks.map { it.id })

        viewModel.setSongsSort(ArtistSongsSort.PLAY_COUNT_DESC)
        advanceUntilIdle()
        val state = viewModel.state.value

        assertEquals(1, state.tracks.size)
        verify { storage.put(SecureStorage.KEY_ARTIST_SONGS_SORT, "play_count_desc") }
        coVerify(exactly = 1) {
            trackDao.getTracksForArtistViewByPlayCountDesc("ar-1", "Test Artist", 50)
        }
    }

    @Test
    fun `reselecting random reloads and reshuffles`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_ARTIST_SONGS_SORT) } returns "random"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        val catalog = (1..10).map { i -> trackEntity("t$i", "Track $i") }
        coEvery { trackDao.getAllTracksForArtistView("ar-1", "Test Artist") } returns catalog

        viewModel.loadArtist("ar-1")
        viewModel.state.first { !it.isLoadingSongs && it.tracks.isNotEmpty() }
        assertEquals(ArtistSongsSort.RANDOM, viewModel.state.value.songsSort)

        viewModel.setSongsSort(ArtistSongsSort.RANDOM)
        viewModel.state.first { !it.isLoadingSongs && it.tracks.isNotEmpty() }
        coVerify(exactly = 2) { trackDao.getAllTracksForArtistView("ar-1", "Test Artist") }

        viewModel.setSongsSort(ArtistSongsSort.RANDOM)
        viewModel.state.first { !it.isLoadingSongs && it.tracks.isNotEmpty() }
        coVerify(exactly = 3) { trackDao.getAllTracksForArtistView("ar-1", "Test Artist") }
    }

    @Test
    fun `switching artists mid-load never commits the previous artist tracks`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Artist A")
        coEvery { metadataDao.getArtistById("ar-2") } returns CachedArtistEntity(id = "ar-2", name = "Artist B")
        coEvery { metadataDao.getAlbumsByArtistId(any()) } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Artist A", 50) } returns listOf(
            TrackEntity(id = "a1", title = "A Song", artistId = "ar-1"),
        )
        coEvery { trackDao.getTracksForArtistView("ar-2", "Artist B", 50) } returns listOf(
            TrackEntity(id = "b1", title = "B Song", artistId = "ar-2"),
        )
        // Artist A parks on a slow count after its page was already fetched, so its
        // commit is exactly the one a generation guard must block (N3).
        coEvery { trackDao.countTracksForArtistView("ar-1", "Artist A") } coAnswers {
            delay(1_000)
            1
        }
        coEvery { trackDao.countTracksForArtistView("ar-2", "Artist B") } returns 1

        viewModel.loadArtist("ar-1")
        advanceTimeBy(50)
        viewModel.loadArtist("ar-2")
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals("ar-2", state.artistId)
        assertEquals(listOf("b1"), state.tracks.map { it.id })
        assertFalse("A's commit must not leave the screen loading", state.isLoadingSongs)
    }

    @Test
    fun `loadMoreTracks stops at the chase cap when pages only duplicate`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_ARTIST_SONGS_SORT) } returns "play_count_desc"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        val firstPage = (1..50).map { i ->
            TrackEntity(id = "t$i", title = "Track $i", artistId = "ar-1", playCount = 100 - i)
        }
        coEvery {
            trackDao.getTracksForArtistViewByPlayCountDesc("ar-1", "Test Artist", 50)
        } returns firstPage
        // Every cursor page returns the 50 rows already on screen: the cursor
        // never advances, so the loop must terminate at its cap instead of spinning.
        coEvery {
            trackDao.getTracksForArtistViewAfterByPlayCountDesc(
                "ar-1",
                "Test Artist",
                50,
                "Track 50",
                "t50",
                50,
            )
        } returns firstPage

        viewModel.loadArtist("ar-1")
        val loaded = viewModel.state.first { !it.isLoadingSongs && it.tracks.size == 50 }
        assertTrue(loaded.hasMoreTracks)

        viewModel.loadMoreTracks()
        // Terminal signal is hasMoreTracks = false (set when the chase cap is hit).
        val after = viewModel.state.first { !it.hasMoreTracks }

        assertEquals(50, after.tracks.size)
        assertFalse(after.isLoadingMoreTracks)
        coVerify(exactly = 20) {
            trackDao.getTracksForArtistViewAfterByPlayCountDesc(any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `playAll default shuffle albums uses full catalog via tryStartContext`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_ARTIST_PLAY_ORDER) } returns null
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns listOf(
            trackEntity("t1", "Alpha"),
        )
        coEvery { trackDao.getAllTracksForArtistView("ar-1", "Test Artist") } returns listOf(
            trackEntity("t1", "Alpha"),
            trackEntity("t2", "Beta"),
            trackEntity("t3", "Gamma"),
        )
        coEvery { trackDao.countTracksForArtistView("ar-1", "Test Artist") } returns 3
        coEvery { metadataDao.getAlbumYearRows(any()) } returns emptyList()
        every {
            playbackManager.tryStartContext(any(), any(), sourceType = "artist", sourceId = any(), sourceName = any())
        } returns true

        viewModel.loadArtist("ar-1")
        viewModel.state.first { !it.isLoading && it.tracks.isNotEmpty() }

        viewModel.playAll()
        advanceUntilIdle()

        verify {
            playbackManager.tryStartContext(
                match { it.size == 3 },
                match { it.size == 3 },
                sourceType = "artist",
                sourceId = "ar-1",
                sourceName = "Test Artist",
            )
        }
        verify(exactly = 0) {
            playbackManager.tryShuffleContext(any(), any(), any(), any(), any())
        }
        coVerify { trackDao.getAllTracksForArtistView("ar-1", "Test Artist") }
    }

    @Test
    fun `playAll album year order uses tryStartContext with sorted catalog`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_ARTIST_PLAY_ORDER) } returns "album_year_asc"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns listOf(
            trackEntity("t2", "Beta").copy(albumId = "new", album = "New", trackNumber = 1),
        )
        coEvery { trackDao.getAllTracksForArtistView("ar-1", "Test Artist") } returns listOf(
            trackEntity("t2", "Beta").copy(albumId = "new", album = "New", trackNumber = 1),
            trackEntity("t1", "Alpha").copy(albumId = "old", album = "Old", trackNumber = 1),
        )
        coEvery { trackDao.countTracksForArtistView("ar-1", "Test Artist") } returns 2
        coEvery { metadataDao.getAlbumYearRows(any()) } returns listOf(
            AlbumYearRow(id = "old", year = 1990),
            AlbumYearRow(id = "new", year = 2020),
        )
        every {
            playbackManager.tryStartContext(any(), any(), sourceType = "artist", sourceId = any(), sourceName = any())
        } returns true

        viewModel.loadArtist("ar-1")
        viewModel.state.first { !it.isLoading }

        viewModel.playAll()
        advanceUntilIdle()

        verify {
            playbackManager.tryStartContext(
                match { it.map { t -> t.id } == listOf("t1", "t2") },
                any(),
                sourceType = "artist",
                sourceId = "ar-1",
                sourceName = "Test Artist",
            )
        }
    }

    // ── MusicBrainz public rating ────────────────────────────────────────

    @Test
    fun `loadArtist uses cached public rating when present`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(
            id = "ar-1",
            name = "Test Artist",
            publicRating = 4.5,
            publicRatingVotes = 80,
        )
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns emptyList()

        viewModel.loadArtist("ar-1")
        val state = viewModel.state.first { !it.isLoading && it.artistId == "ar-1" }

        assertEquals("Cached public rating must load into state", 4.5, state.publicRating!!, 0.001)
        assertEquals(80, state.publicRatingVotes)
        // Cached → no MusicBrainz fetch
        coVerify(exactly = 0) { musicBrainzService.fetchArtistRating(any()) }
    }

    @Test
    fun `loadArtist fetches public rating when not cached`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(
            id = "ar-1",
            name = "Test Artist",
            publicRating = null,
        )
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns emptyList()
        coEvery { musicBrainzService.fetchArtistRating("Test Artist") } returns
            Pair(com.lucasdss.ftpmusic.app.data.network.MusicBrainzService.MusicBrainzRating(4.2, 45), "mbid-1")
        coEvery { metadataDao.setArtistPublicRating(any(), any(), any(), any()) } returns Unit

        viewModel.loadArtist("ar-1")
        advanceUntilIdle()

        coVerify { musicBrainzService.fetchArtistRating("Test Artist") }
        coVerify { metadataDao.setArtistPublicRating("ar-1", 4.2, 45, "mbid-1") }
        val state = viewModel.state.value
        assertEquals("Fetched public rating must update state", 4.2, state.publicRating!!, 0.001)
    }

    @Test
    fun `loadArtist skips MusicBrainz fetch when offline`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { offlineModeManager.isOffline } returns MutableStateFlow(true)
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(
            id = "ar-1",
            name = "Test Artist",
            publicRating = null,
        )
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns emptyList()

        viewModel.loadArtist("ar-1")
        advanceUntilIdle()

        coVerify(exactly = 0) { musicBrainzService.fetchArtistRating(any()) }
    }

    // ── Similar artists (last.fm) ───────────────────────────────────────

    @Test
    fun `loadArtist loads cached similar artists`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        val similarJson =
            """[{"name":"Similar A","mbid":"mb-a","match":0.9},{"name":"Similar B","mbid":null,"match":0.7}]"""
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(
            id = "ar-1",
            name = "Test Artist",
            publicRating = 4.5,
            similarArtistsJson = similarJson,
        )
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns emptyList()
        // Simulate the real parser (org.json is stubbed in non-Robolectric tests)
        every { lastFmService.parseStoredJson(any()) } returns listOf(
            com.lucasdss.ftpmusic.app.data.network.LastFmService.SimilarArtist("Similar A", "mb-a", 0.9),
            com.lucasdss.ftpmusic.app.data.network.LastFmService.SimilarArtist("Similar B", null, 0.7),
        )

        viewModel.loadArtist("ar-1")
        val state = viewModel.state.first { !it.isLoading && it.artistId == "ar-1" }

        assertEquals(2, state.similarArtists.size)
        assertEquals("Similar A", state.similarArtists[0].name)
        assertEquals("mb-a", state.similarArtists[0].mbid)
        assertEquals(0.9, state.similarArtists[0].match!!, 0.001)
        assertNull(state.similarArtists[1].mbid)
        // Cached → no last.fm fetch
        coVerify(exactly = 0) { lastFmService.fetchSimilarArtists(any()) }
    }

    @Test
    fun `loadArtist fetches and persists similar artists when not cached`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(
            id = "ar-1",
            name = "Test Artist",
            publicRating = 4.5,
            similarArtistsJson = null,
        )
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns emptyList()
        coEvery { lastFmService.fetchSimilarArtists("Test Artist") } returns listOf(
            com.lucasdss.ftpmusic.app.data.network.LastFmService.SimilarArtist("Similar A", "mb-a", 0.9),
        )
        coEvery { metadataDao.setArtistSimilarArtists(any(), any()) } returns Unit

        viewModel.loadArtist("ar-1")
        advanceUntilIdle()

        coVerify { lastFmService.fetchSimilarArtists("Test Artist") }
        coVerify { metadataDao.setArtistSimilarArtists("ar-1", any()) }
        assertEquals(1, viewModel.state.value.similarArtists.size)
        assertEquals("Similar A", viewModel.state.value.similarArtists[0].name)
    }

    @Test
    fun `resolveSimilarArtist returns exact local match id`() = runTest(testDispatcher) {
        coEvery { metadataDao.searchArtists("Similar A") } returns listOf(
            CachedArtistEntity(id = "ar-sim", name = "Similar A"),
            CachedArtistEntity(id = "ar-other", name = "Similar AB"),
        )
        var resolved: String? = "sentinel"
        viewModel.resolveSimilarArtist("Similar A") { resolved = it }
        advanceUntilIdle()
        assertEquals("ar-sim", resolved)
    }

    @Test
    fun `resolveSimilarArtist returns null when not in library`() = runTest(testDispatcher) {
        coEvery { metadataDao.searchArtists("Missing") } returns emptyList()
        var resolved: String? = "sentinel"
        viewModel.resolveSimilarArtist("Missing") { resolved = it }
        advanceUntilIdle()
        assertNull(resolved)
    }

    @Test
    fun `loadArtist skips lastfm fetch when offline`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { offlineModeManager.isOffline } returns MutableStateFlow(true)
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(
            id = "ar-1",
            name = "Test Artist",
            publicRating = 4.5,
            similarArtistsJson = null,
        )
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns emptyList()

        viewModel.loadArtist("ar-1")
        advanceUntilIdle()

        coVerify(exactly = 0) { lastFmService.fetchSimilarArtists(any()) }
    }

    @Test
    fun `loadArtist finds albums via track artist attribution`() = runTest(testDispatcher) {
        // Simulates Navidrome: album artist is "Original Soundtrack" but tracks
        // are by the actual artist (e.g., Aerosmith). The album appears via the
        // track-level artist_id fallback query.
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-aero") } returns CachedArtistEntity(id = "ar-aero", name = "Aerosmith")
        coEvery { metadataDao.getAlbumsByArtistId("ar-aero") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName("Aerosmith") } returns emptyList()
        // Track-artist fallback finds the albums
        coEvery { metadataDao.getAlbumsByTrackArtistId("ar-aero") } returns listOf(
            cachedAlbum("al-1", "Draw the Line", "Original Soundtrack", 1977),
            cachedAlbum("al-2", "Permanent Vacation", "Original Soundtrack", 1987),
        )
        coEvery { trackDao.getTracksForArtistView("ar-aero", any(), 50) } returns emptyList()

        viewModel.loadArtist("ar-aero")
        val state = viewModel.state.first { !it.isLoading && it.albums.isNotEmpty() }

        assertEquals("Aerosmith", state.name)
        assertEquals(2, state.albums.size)
        assertEquals("Draw the Line", state.albums[0].name)
        assertEquals("Original Soundtrack", state.albums[0].artist)
        coVerify { metadataDao.getAlbumsByTrackArtistId("ar-aero") }
    }

    // ── Queue action parity (Play Next / Add to Queue) ─────────────────

    private suspend fun seedTracksForQueue() {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        // Stable order for Play Next / Add to Queue assertions (ADR-0141).
        every { storage.get(SecureStorage.KEY_ARTIST_PLAY_ORDER) } returns "title_asc"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Test Artist")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName("Test Artist") } returns emptyList()
        coEvery { metadataDao.getAlbumsByTrackArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumYearRows(any()) } returns emptyList()
        val seeded = listOf(te("t1", "One"), te("t2", "Two"))
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns seeded
        coEvery { trackDao.getAllTracksForArtistView("ar-1", "Test Artist") } returns seeded
        coEvery { trackDao.countTracksForArtistView("ar-1", "Test Artist") } returns seeded.size
        viewModel.loadArtist("ar-1")
        viewModel.state.first { it.tracks.size == 2 }
    }

    private fun te(id: String, title: String) =
        com.lucasdss.ftpmusic.app.data.db.TrackEntity(id = id, title = title, artist = "Artist", coverArtUrl = "ca-$id")

    @Test
    fun `playNextAll inserts tracks reversed so first plays next`() = runTest(testDispatcher) {
        seedTracksForQueue()
        viewModel.playNextAll()
        advanceUntilIdle()
        // Reverse order: t2 first (playNext inserts at priority front), then t1.
        coVerify(exactly = 1) { playbackManager.playNext(match { it.id == "t2" }, any()) }
        coVerify(exactly = 1) { playbackManager.playNext(match { it.id == "t1" }, any()) }
    }

    @Test
    fun `addAllToQueue appends tracks in order`() = runTest(testDispatcher) {
        seedTracksForQueue()
        viewModel.addAllToQueue()
        advanceUntilIdle()
        coVerify(exactly = 1) { playbackManager.addToQueue(match { it.id == "t1" }, any()) }
        coVerify(exactly = 1) { playbackManager.addToQueue(match { it.id == "t2" }, any()) }
    }

    @Test
    fun `playNextAll and addAllToQueue are no-ops on empty track list`() = runTest(testDispatcher) {
        viewModel.playNextAll()
        viewModel.addAllToQueue()
        advanceUntilIdle()
        coVerify(exactly = 0) { playbackManager.playNext(any(), any()) }
        coVerify(exactly = 0) { playbackManager.addToQueue(any(), any()) }
    }

    @Test
    fun `rateTrack writes local rating first then syncs best effort`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"

        viewModel.rateTrack("t-rate", 4)
        advanceUntilIdle()

        coVerify { favoriteRepository.rateTrack("t-rate", 4) }
        assertEquals("Optimistic rating", 4, viewModel.getTrackRating("t-rate"))
    }

    @Test
    fun `rateTrack clamps rating to 0-5`() = runTest(testDispatcher) {
        viewModel.rateTrack("t-clamp", 9)
        advanceUntilIdle()

        coVerify { favoriteRepository.rateTrack("t-clamp", 5) }
        assertEquals(5, viewModel.getTrackRating("t-clamp"))
    }

    // ── Album favorites (thumbs) ───────────────────────────────────────────
    // NOTE: the VM's init collector captures the reaction flows at construction,
    // so these tests build a fresh VM AFTER stubbing the flows.

    private fun freshViewModel(
        desiredRepository: com.lucasdss.ftpmusic.app.data.repository.DesiredRepository = mockk(relaxed = true),
    ): ArtistDetailViewModel = ArtistDetailViewModel(
        api, storage, playbackManager, metadataDao, trackDao, offlineModeManager,
        musicBrainzService, lastFmService, cacheService, downloadManager,
        playlistDao, playlistRepo, favoriteRepository,
        desiredRepository,
    )

    @Test
    fun `toggleDesired removes deezer-keyed row via removeMatching`() = runTest(testDispatcher) {
        val desired = mockk<com.lucasdss.ftpmusic.app.data.repository.DesiredRepository>(relaxed = true)
        val dzRow = com.lucasdss.ftpmusic.app.data.db.DesiredItemEntity(
            id = "dz-1",
            identityKey = "dz:ARTIST:27",
            entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ARTIST,
            title = "Daft Punk",
            deezerId = "27",
            source = "deezer",
        )
        coEvery {
            desired.findMatchingDesired(
                entityType = any(),
                title = any(),
                artistName = any(),
                musicbrainzId = any(),
                deezerId = any(),
            )
        } returns dzRow
        viewModel = freshViewModel(desired)
        coEvery { metadataDao.getArtistById("ar-1") } returns
            CachedArtistEntity(id = "ar-1", name = "Daft Punk")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", any(), any()) } returns emptyList()

        viewModel.loadArtist("ar-1")
        advanceUntilIdle()
        assertTrue(viewModel.state.value.showAddDesired)
        assertTrue(viewModel.state.value.isDesired)

        viewModel.toggleDesired()
        advanceUntilIdle()

        coVerify {
            desired.removeMatching(
                entityType = com.lucasdss.ftpmusic.app.data.repository.DesiredRepository.TYPE_ARTIST,
                title = "Daft Punk",
                musicbrainzId = null,
            )
        }
        assertFalse(viewModel.state.value.isDesired)
    }

    @Test
    fun `album reactions populate from room flows`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(listOf("al-1"))
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(listOf("al-2"))
        every { metadataDao.getStarredArtistIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedArtistIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()

        advanceUntilIdle()

        assertEquals(setOf("al-1"), viewModel.state.value.likedAlbumIds)
        assertEquals(setOf("al-2"), viewModel.state.value.dislikedAlbumIds)
    }

    @Test
    fun `toggleAlbumLike adds to liked and calls likeAlbum`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()
        advanceUntilIdle()

        viewModel.toggleAlbumLike("al-1")
        advanceUntilIdle()

        assertTrue("al-1" in viewModel.state.value.likedAlbumIds)
        coVerify(exactly = 1) { favoriteRepository.likeAlbum("al-1") }
    }

    @Test
    fun `toggleAlbumLike removes when already liked`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(listOf("al-1"))
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()
        advanceUntilIdle()

        viewModel.toggleAlbumLike("al-1")
        advanceUntilIdle()

        assertTrue("al-1" !in viewModel.state.value.likedAlbumIds)
        coVerify(exactly = 1) { favoriteRepository.unlikeAlbum("al-1") }
    }

    @Test
    fun `toggleAlbumLike clears dislike (mutual exclusion)`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(listOf("al-1"))
        viewModel = freshViewModel()
        advanceUntilIdle()

        viewModel.toggleAlbumLike("al-1")
        advanceUntilIdle()

        assertTrue("al-1" in viewModel.state.value.likedAlbumIds)
        assertTrue("al-1" !in viewModel.state.value.dislikedAlbumIds)
    }

    @Test
    fun `toggleAlbumDislike adds and clears like (mutual exclusion)`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(listOf("al-1"))
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()
        advanceUntilIdle()

        viewModel.toggleAlbumDislike("al-1")
        advanceUntilIdle()

        assertTrue("al-1" in viewModel.state.value.dislikedAlbumIds)
        assertTrue("al-1" !in viewModel.state.value.likedAlbumIds)
        coVerify(exactly = 1) { favoriteRepository.dislikeAlbum("al-1") }
    }

    @Test
    fun `toggleAlbumDislike removes when already disliked`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(listOf("al-1"))
        viewModel = freshViewModel()
        advanceUntilIdle()

        viewModel.toggleAlbumDislike("al-1")
        advanceUntilIdle()

        assertTrue("al-1" !in viewModel.state.value.dislikedAlbumIds)
        coVerify(exactly = 1) { favoriteRepository.clearDislikeAlbum("al-1") }
    }

    @Test
    fun `toggleAlbumLike rolls back on repository failure`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()
        advanceUntilIdle()
        coEvery { favoriteRepository.likeAlbum(any()) } throws RuntimeException("db down")

        viewModel.toggleAlbumLike("al-1")
        advanceUntilIdle()

        assertTrue("al-1" !in viewModel.state.value.likedAlbumIds)
    }

    @Test
    fun `toggleArtistLike adds and second tap unlikes`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getStarredArtistIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedArtistIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()
        advanceUntilIdle()

        viewModel.toggleArtistLike("ar-1")
        advanceUntilIdle()
        assertTrue("ar-1" in viewModel.state.value.likedArtistIds)
        coVerify(exactly = 1) { favoriteRepository.likeArtist("ar-1") }

        viewModel.toggleArtistLike("ar-1")
        advanceUntilIdle()
        assertTrue("ar-1" !in viewModel.state.value.likedArtistIds)
        coVerify(exactly = 1) { favoriteRepository.unlikeArtist("ar-1") }
    }

    @Test
    fun `toggleArtistDislike adds clears like then second tap clears dislike`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getStarredArtistIdsFlow() } returns MutableStateFlow(listOf("ar-1"))
        every { metadataDao.getDislikedArtistIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()
        advanceUntilIdle()
        assertTrue("ar-1" in viewModel.state.value.likedArtistIds)

        viewModel.toggleArtistDislike("ar-1")
        advanceUntilIdle()
        assertTrue("ar-1" in viewModel.state.value.dislikedArtistIds)
        assertTrue("ar-1" !in viewModel.state.value.likedArtistIds)
        coVerify(exactly = 1) { favoriteRepository.dislikeArtist("ar-1") }

        viewModel.toggleArtistDislike("ar-1")
        advanceUntilIdle()
        assertTrue("ar-1" !in viewModel.state.value.dislikedArtistIds)
        coVerify(exactly = 1) { favoriteRepository.clearDislikeArtist("ar-1") }
    }

    @Test
    fun `toggleArtistLike rolls back on repository failure`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getStarredArtistIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedArtistIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()
        advanceUntilIdle()
        coEvery { favoriteRepository.likeArtist(any()) } throws RuntimeException("db down")

        viewModel.toggleArtistLike("ar-1")
        advanceUntilIdle()

        assertTrue("ar-1" !in viewModel.state.value.likedArtistIds)
    }

    @Test
    fun `toggleArtistLike cancellation is not rolled back as failure`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getStarredArtistIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedArtistIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()
        advanceUntilIdle()
        coEvery { favoriteRepository.likeArtist(any()) } throws kotlinx.coroutines.CancellationException()

        viewModel.toggleArtistLike("ar-1")
        advanceUntilIdle()

        // Optimistic like stays — CancellationException must not clear pending.
        assertTrue("ar-1" in viewModel.state.value.likedArtistIds)
    }

    @Test
    fun `toggleArtistDislike cancellation is not rolled back as failure`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getStarredArtistIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedArtistIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()
        advanceUntilIdle()
        coEvery { favoriteRepository.dislikeArtist(any()) } throws kotlinx.coroutines.CancellationException()

        viewModel.toggleArtistDislike("ar-1")
        advanceUntilIdle()

        assertTrue("ar-1" in viewModel.state.value.dislikedArtistIds)
    }

    @Test
    fun `toggleArtistLike unlike rolls back on repository failure`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getStarredArtistIdsFlow() } returns MutableStateFlow(listOf("ar-1"))
        every { metadataDao.getDislikedArtistIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()
        advanceUntilIdle()
        assertTrue("ar-1" in viewModel.state.value.likedArtistIds)
        coEvery { favoriteRepository.unlikeArtist(any()) } throws RuntimeException("db down")

        viewModel.toggleArtistLike("ar-1")
        advanceUntilIdle()

        assertTrue("ar-1" in viewModel.state.value.likedArtistIds)
    }

    @Test
    fun `toggleArtistDislike rolls back on repository failure`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getStarredArtistIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedArtistIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()
        advanceUntilIdle()
        coEvery { favoriteRepository.dislikeArtist(any()) } throws RuntimeException("db down")

        viewModel.toggleArtistDislike("ar-1")
        advanceUntilIdle()

        assertTrue("ar-1" !in viewModel.state.value.dislikedArtistIds)
    }

    @Test
    fun `toggleAlbumDislike rolls back on repository failure`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getStarredArtistIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedArtistIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()
        advanceUntilIdle()
        coEvery { favoriteRepository.dislikeAlbum(any()) } throws RuntimeException("db down")

        viewModel.toggleAlbumDislike("al-1")
        advanceUntilIdle()

        assertTrue("al-1" !in viewModel.state.value.dislikedAlbumIds)
    }

    @Test
    fun `toggleTrackDislike second tap clears dislike`() = runTest(testDispatcher) {
        viewModel.toggleTrackDislike("t1")
        advanceUntilIdle()
        assertTrue(viewModel.isTrackDisliked("t1"))
        coVerify { favoriteRepository.dislikeTrack("t1") }

        viewModel.toggleTrackDislike("t1")
        advanceUntilIdle()
        assertFalse(viewModel.isTrackDisliked("t1"))
        coVerify { favoriteRepository.clearDislikeTrack("t1") }
    }

    @Test
    fun `toggleTrackDislike rolls back on repository failure`() = runTest(testDispatcher) {
        coEvery { favoriteRepository.dislikeTrack(any()) } throws RuntimeException("db down")
        viewModel.toggleTrackDislike("t1")
        advanceUntilIdle()
        assertFalse(viewModel.isTrackDisliked("t1"))
    }

    // ── Play / overwrite modal ─────────────────────────────────────────────

    @Test
    fun `playAll opens overwrite modal when queue blocks context start`() = runTest(testDispatcher) {
        seedTracksForQueue()
        every {
            playbackManager.tryStartContext(any(), any(), sourceType = "artist", sourceId = any(), sourceName = any())
        } returns false

        viewModel.playAll()
        advanceUntilIdle()

        assertTrue(viewModel.showOverwriteModal.value)
    }

    @Test
    fun `playAll shuffle mode opens overwrite modal when queue blocks`() = runTest(testDispatcher) {
        seedTracksForQueue()
        every { storage.get(SecureStorage.KEY_ARTIST_PLAY_ORDER) } returns "shuffle"
        every {
            playbackManager.tryShuffleContext(any(), any(), sourceType = "artist", sourceId = any(), sourceName = any())
        } returns false

        viewModel.playAll()
        advanceUntilIdle()

        assertTrue(viewModel.showOverwriteModal.value)
    }

    @Test
    fun `resolveOverwrite forwards decision and closes modal`() = runTest(testDispatcher) {
        seedTracksForQueue()
        coEvery {
            playbackManager.tryStartContext(any(), any(), sourceType = "artist", sourceId = any(), sourceName = any())
        } returns false
        viewModel.playAll()
        advanceUntilIdle()
        assertTrue(viewModel.showOverwriteModal.value)

        viewModel.resolveOverwrite(true)
        advanceUntilIdle()

        assertFalse(viewModel.showOverwriteModal.value)
        coVerify { playbackManager.resolveOverwrite(true) }
    }

    // ── Track toggles ──────────────────────────────────────────────────────

    @Test
    fun `toggleTrackLike adds to liked set and calls likeTrack`() = runTest(testDispatcher) {
        viewModel.toggleTrackLike("t1")
        advanceUntilIdle()

        assertTrue(viewModel.isTrackLiked("t1"))
        assertTrue("t1" in viewModel.state.value.likedTrackIds)
        coVerify { favoriteRepository.likeTrack("t1") }
    }

    @Test
    fun `toggleTrackLike removes when already liked and updates collected state`() = runTest(testDispatcher) {
        viewModel.toggleTrackLike("t1")
        advanceUntilIdle()
        assertTrue("t1" in viewModel.state.value.likedTrackIds)

        viewModel.toggleTrackLike("t1")
        // Optimistic: collected state updates before repo await
        assertTrue("t1" !in viewModel.state.value.likedTrackIds)
        advanceUntilIdle()

        assertFalse(viewModel.isTrackLiked("t1"))
        coVerify { favoriteRepository.unlikeTrack("t1") }
    }

    @Test
    fun `toggleTrackDislike adds to disliked and clears like`() = runTest(testDispatcher) {
        viewModel.toggleTrackLike("t1")
        advanceUntilIdle()
        viewModel.toggleTrackDislike("t1")
        advanceUntilIdle()

        assertTrue(viewModel.isTrackDisliked("t1"))
        assertFalse(viewModel.isTrackLiked("t1"))
        coVerify { favoriteRepository.dislikeTrack("t1") }
    }

    // ── Download ───────────────────────────────────────────────────────────

    @Test
    fun `downloadTrack marks downloaded when promoted`() = runTest(testDispatcher) {
        seedTracksForQueue()
        coEvery { downloadManager.requestDownload(eq("t1"), any(), any()) } returns
            DownloadManager.RequestResult.PROMOTED
        assertFalse(viewModel.isDownloaded("t1"))

        viewModel.downloadTrack(Track(id = "t1", title = "T1"))
        advanceUntilIdle()

        assertTrue(viewModel.isDownloaded("t1"))
        coVerify(exactly = 0) { downloadManager.enqueue(any(), any(), priority = any()) }
    }

    @Test
    fun `downloadTrack enqueues when not promoted`() = runTest(testDispatcher) {
        seedTracksForQueue()
        coEvery { downloadManager.requestDownload(eq("t1"), any(), any()) } returns
            DownloadManager.RequestResult.QUEUED
        // Poll sees nothing yet so queued stays true for this assertion window.
        coEvery { trackDao.getTracksByIds(match { it == listOf("t1") }) } returns emptyList()

        viewModel.downloadTrack(Track(id = "t1", title = "T1"))
        // Only run the enqueue job — do not drain the 60s poll loop.
        testDispatcher.scheduler.advanceTimeBy(1)
        testDispatcher.scheduler.runCurrent()

        coVerify { downloadManager.requestDownload("t1", any(), any()) }
        coVerify(exactly = 0) { downloadManager.enqueue(any(), any(), priority = any()) }
        assertTrue(viewModel.isQueued("t1"))
    }

    @Test
    fun `downloadTrack queued clears once Room shows downloaded`() = runTest(testDispatcher) {
        // B2: sticky queued badge must clear when cache/download lands.
        seedTracksForQueue()
        coEvery { downloadManager.requestDownload(eq("t1"), any(), any()) } returns
            DownloadManager.RequestResult.QUEUED
        coEvery { trackDao.getTracksByIds(match { it == listOf("t1") }) } returns listOf(
            TrackEntity(
                id = "t1",
                title = "T1",
                isDownloaded = true,
                cachedFilePath = "/cache/t1",
            ),
        )

        viewModel.downloadTrack(Track(id = "t1", title = "T1"))
        advanceUntilIdle()

        assertTrue(viewModel.isDownloaded("t1"))
        assertFalse(viewModel.isQueued("t1"))
    }

    @Test
    fun `downloadAll is no-op with no tracks`() = runTest(testDispatcher) {
        viewModel.downloadAll()
        advanceUntilIdle()

        coVerify(exactly = 0) { downloadManager.enqueue(any(), any(), priority = any()) }
        coVerify(exactly = 0) { downloadManager.requestDownload(any(), any(), any()) }
    }

    // ── Queue single-track helpers ─────────────────────────────────────────

    @Test
    fun `playNextTrack and addToQueueTrack delegate to playback manager`() = runTest(testDispatcher) {
        val track = Track(id = "t1", title = "T1")

        viewModel.playNextTrack(track, "http://url")
        viewModel.addToQueueTrack(track, "http://url")

        coVerify { playbackManager.playNext(track, "http://url") }
        coVerify { playbackManager.addToQueue(track, "http://url") }
    }

    // ── Playlist picker ────────────────────────────────────────────────────

    @Test
    fun `loadPlaylists loads local playlists`() = runTest(testDispatcher) {
        val pl = mockk<com.lucasdss.ftpmusic.app.data.db.PlaylistEntity>(relaxed = true)
        every { pl.id } returns "pl-1"
        every { pl.name } returns "Roadtrip"
        every { pl.trackCount } returns 7
        coEvery { playlistDao.getAll() } returns listOf(pl)

        viewModel.loadPlaylists()
        advanceUntilIdle()

        assertEquals(1, viewModel.playlists.value.size)
        assertEquals("Roadtrip", viewModel.playlists.value[0].name)
    }

    @Test
    fun `addToPlaylist delegates to repository`() = runTest(testDispatcher) {
        coEvery { playlistRepo.addToPlaylist("pl-1", listOf("t1")) } returns 1

        viewModel.addToPlaylist("pl-1", listOf("t1"))
        advanceUntilIdle()

        coVerify { playlistRepo.addToPlaylist("pl-1", listOf("t1")) }
        assertEquals("Added to playlist", viewModel.toast.value)
    }

    // ── Remaining branch coverage ──────────────────────────────────────────

    @Test
    fun `playTrack passes full loaded list and startIndex`() = runTest(testDispatcher) {
        seedTracksForQueue()
        viewModel.playTrack(1)
        coVerify {
            playbackManager.playAlbum(
                match { it.size == 2 && it[0].id == "t1" && it[1].id == "t2" },
                match { it.size == 2 },
                eq(1),
                eq(false),
                journalSource = match {
                    it?.type == "artist" && it.id == "ar-1" && it.name == "Test Artist"
                },
            )
        }
        coVerify(exactly = 0) { playbackManager.playSingleTrack(any(), any()) }
    }

    @Test
    fun `playTrack no-op on out-of-range index`() = runTest(testDispatcher) {
        seedTracksForQueue()
        viewModel.playTrack(5)
        coVerify(exactly = 0) { playbackManager.playAlbum(any(), any(), startIndex = any()) }
    }

    @Test
    fun `playTrack no-op on negative index`() = runTest(testDispatcher) {
        seedTracksForQueue()
        viewModel.playTrack(-1)
        coVerify(exactly = 0) { playbackManager.playAlbum(any(), any(), startIndex = any()) }
    }

    @Test
    fun `getTrackRating returns zero when unset`() = runTest(testDispatcher) {
        assertEquals(0, viewModel.getTrackRating("missing-id"))
    }

    @Test
    fun `playAll no-op when artist id blank or catalog empty`() = runTest(testDispatcher) {
        viewModel.playAll()
        advanceUntilIdle()
        assertFalse(viewModel.showOverwriteModal.value)
        coVerify(exactly = 0) { playbackManager.tryStartContext(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { playbackManager.tryShuffleContext(any(), any(), any(), any(), any()) }

        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        every { storage.get(SecureStorage.KEY_ARTIST_PLAY_ORDER) } returns "shuffle"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(id = "ar-1", name = "Empty")
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns emptyList()
        coEvery { trackDao.getAllTracksForArtistView("ar-1", "Test Artist") } returns emptyList()
        viewModel.loadArtist("ar-1")
        viewModel.state.first { !it.isLoading && it.artistId == "ar-1" }

        viewModel.playAll()
        advanceUntilIdle()
        coVerify(exactly = 0) { playbackManager.tryShuffleContext(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `downloadAll enqueues each track when promoted`() = runTest(testDispatcher) {
        seedTracksForQueue()
        coEvery { downloadManager.requestDownload(any(), any(), any()) } returns
            DownloadManager.RequestResult.QUEUED

        viewModel.downloadAll()
        advanceUntilIdle()

        coVerify { downloadManager.requestDownload("t1", any(), any()) }
        coVerify { downloadManager.requestDownload("t2", any(), any()) }
        coVerify(exactly = 0) { downloadManager.enqueue(any(), any(), priority = any()) }
    }

    @Test
    fun `downloadTrack tolerates cache service failure`() = runTest(testDispatcher) {
        seedTracksForQueue()
        coEvery { downloadManager.requestDownload(eq("t1"), any(), any()) } throws RuntimeException("broken")

        viewModel.downloadTrack(Track(id = "t1", title = "T1"))
        advanceUntilIdle()

        assertFalse(viewModel.isDownloaded("t1"))
    }

    @Test
    fun `toggleTrackLike rolls back on repository failure`() = runTest(testDispatcher) {
        coEvery { favoriteRepository.likeTrack(any()) } throws RuntimeException("db down")

        viewModel.toggleTrackLike("t1")
        advanceUntilIdle()

        assertFalse(viewModel.isTrackLiked("t1"))
    }

    @Test
    fun `rateTrack tolerates dao failure`() = runTest(testDispatcher) {
        coEvery { trackDao.setRating(any(), any()) } throws RuntimeException("db down")

        viewModel.rateTrack("t-rate", 4)
        advanceUntilIdle()

        assertEquals(4, viewModel.getTrackRating("t-rate")) // optimistic value retained
    }

    @Test
    fun `loadPlaylists tolerates dao failure`() = runTest(testDispatcher) {
        coEvery { playlistDao.getAll() } throws RuntimeException("db down")

        viewModel.loadPlaylists()
        advanceUntilIdle()

        assertEquals(0, viewModel.playlists.value.size)
    }

    @Test
    fun `addToPlaylist tolerates repository failure`() = runTest(testDispatcher) {
        coEvery { playlistRepo.addToPlaylist(any(), any()) } throws RuntimeException("db down")

        viewModel.addToPlaylist("pl-1", listOf("t1"))
        advanceUntilIdle()
        // no crash; nothing to assert beyond completion
    }

    @Test
    fun `loadArtist keeps public rating null when fetch returns no value`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(
            id = "ar-1",
            name = "Test Artist",
            publicRating = null,
        )
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns emptyList()
        coEvery { musicBrainzService.fetchArtistRating("Test Artist") } returns
            Pair(com.lucasdss.ftpmusic.app.data.network.MusicBrainzService.MusicBrainzRating(null, null), null)

        viewModel.loadArtist("ar-1")
        advanceUntilIdle()

        coVerify(exactly = 0) { metadataDao.setArtistPublicRating(any(), any(), any(), any()) }
        assertNull(viewModel.state.value.publicRating)
    }

    @Test
    fun `loadArtist keeps similar artists empty when lastfm returns none`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { metadataDao.getArtistById("ar-1") } returns CachedArtistEntity(
            id = "ar-1",
            name = "Test Artist",
            similarArtistsJson = null,
        )
        coEvery { metadataDao.getAlbumsByArtistId("ar-1") } returns emptyList()
        coEvery { metadataDao.getAlbumsByArtistName(any()) } returns emptyList()
        coEvery { trackDao.getTracksForArtistView("ar-1", "Test Artist", 50) } returns emptyList()
        coEvery { lastFmService.fetchSimilarArtists("Test Artist") } returns emptyList()

        viewModel.loadArtist("ar-1")
        advanceUntilIdle()

        assertTrue(viewModel.state.value.similarArtists.isEmpty())
    }

    @Test
    fun `album reactions tolerate flow failure`() = runTest(testDispatcher) {
        every { metadataDao.getStarredAlbumIdsFlow() } returns kotlinx.coroutines.flow.flow {
            throw RuntimeException("flow broken")
        }
        every { metadataDao.getDislikedAlbumIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getStarredArtistIdsFlow() } returns MutableStateFlow(emptyList())
        every { metadataDao.getDislikedArtistIdsFlow() } returns MutableStateFlow(emptyList())
        viewModel = freshViewModel()

        advanceUntilIdle()

        assertTrue(viewModel.state.value.likedAlbumIds.isEmpty())
        assertTrue(viewModel.state.value.dislikedAlbumIds.isEmpty())
    }
}
