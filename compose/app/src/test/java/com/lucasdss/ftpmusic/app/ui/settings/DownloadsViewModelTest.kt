package com.lucasdss.ftpmusic.app.ui.settings

import com.lucasdss.ftpmusic.app.data.cache.CacheService
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadsViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var trackDao: TrackDao
    private lateinit var cacheService: CacheService
    private lateinit var playbackManager: PlaybackManager
    private lateinit var cacheQueueDao: com.lucasdss.ftpmusic.app.data.db.CacheQueueDao

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        trackDao = mockk(relaxed = true)
        cacheService = mockk(relaxed = true)
        playbackManager = mockk(relaxed = true)
        cacheQueueDao = mockk(relaxed = true)
        coEvery { cacheQueueDao.getByTrackIds(any()) } returns emptyList()
        coEvery { trackDao.getDownloadedPaged(any(), any()) } returns emptyList()
        every { trackDao.watchTracksByIds(any()) } returns kotlinx.coroutines.flow.flowOf(emptyList())
        every { cacheService.isStoredInCache(any()) } returns true
        coEvery { cacheService.healStaleCachePath(any()) } returns false
    }

    @After
    fun teardown() {
        Dispatchers.resetMain()
    }

    private fun vm() = DownloadsViewModel(
        trackDao = trackDao,
        cacheService = cacheService,
        playbackManager = playbackManager,
        authHelper = SubsonicAuthHelper(),
        storage = mockk(relaxed = true),
        favoriteRepository = mockk(relaxed = true),
        cacheQueueDao = cacheQueueDao,
    )

    @Test
    fun `refresh loads downloaded page`() = runTest {
        coEvery { trackDao.getDownloadedPaged(50, 0) } returns listOf(
            TrackEntity(id = "d1", title = "Offline", isDownloaded = true, cachedFilePath = "/x"),
        )
        val viewModel = vm()
        assertEquals(1, viewModel.state.value.tracks.size)
        assertEquals("d1", viewModel.state.value.tracks[0].id)
    }

    @Test
    fun `heal marks stale ids`() = runTest {
        coEvery { trackDao.getDownloadedPaged(50, 0) } returns listOf(
            TrackEntity(id = "d1", title = "Gone", isDownloaded = true, cachedFilePath = "/missing"),
        )
        coEvery { cacheService.healStaleCachePath("d1") } returns true
        val viewModel = vm()
        assertTrue(viewModel.state.value.staleIds.contains("d1"))
        assertEquals(null, viewModel.state.value.tracks[0].cachedFilePath)
    }

    @Test
    fun `remove delegates to cacheService`() = runTest {
        coEvery { trackDao.getDownloadedPaged(50, 0) } returns listOf(
            TrackEntity(id = "d1", title = "Offline", isDownloaded = true),
        )
        val viewModel = vm()
        viewModel.remove("d1")
        coVerify { cacheService.removeDownload("d1") }
        assertTrue(viewModel.state.value.tracks.none { it.id == "d1" })
    }

    @Test
    fun `playAt starts album context`() = runTest {
        coEvery { trackDao.getDownloadedPaged(50, 0) } returns listOf(
            TrackEntity(id = "d1", title = "A", isDownloaded = true),
            TrackEntity(id = "d2", title = "B", isDownloaded = true),
        )
        val viewModel = vm()
        viewModel.playAt(1)
        verify {
            playbackManager.playAlbum(
                match { it.size == 2 && it[1].id == "d2" },
                any(),
                startIndex = 1,
                journalSource = match { it?.type == "downloads" && it.id == "downloads" },
            )
        }
    }

    @Test
    fun `clearAll empties state`() = runTest {
        coEvery { trackDao.getDownloadedPaged(50, 0) } returns listOf(
            TrackEntity(id = "d1", title = "A", isDownloaded = true),
        )
        val viewModel = vm()
        viewModel.clearAll()
        coVerify { cacheService.clearDownloads() }
        assertTrue(viewModel.state.value.tracks.isEmpty())
    }

    @Test
    fun `fetch throw clears loading`() = runTest {
        coEvery { trackDao.getDownloadedPaged(any(), any()) } throws RuntimeException("db down")
        val viewModel = vm()
        assertFalse(viewModel.state.value.loading)
    }

    @Test
    fun `clearAll discards late page`() = runTest {
        val latch = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { trackDao.getDownloadedPaged(50, 0) } coAnswers {
            latch.await()
            listOf(TrackEntity(id = "late", title = "Late", isDownloaded = true))
        }
        // Init refresh will hang on latch — start VM then clearAll first
        val viewModel = DownloadsViewModel(
            trackDao = trackDao,
            cacheService = cacheService,
            playbackManager = playbackManager,
            authHelper = SubsonicAuthHelper(),
            storage = mockk(relaxed = true),
            favoriteRepository = mockk(relaxed = true),
            cacheQueueDao = mockk(relaxed = true),
        )
        viewModel.clearAll()
        latch.complete(Unit)
        // Allow hung refresh to finish
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.state.value.tracks.isEmpty())
    }

    @Test
    fun `queuedLevels maps pending and processing rows with a requested quality`() = runTest {
        coEvery { trackDao.getDownloadedPaged(50, 0) } returns listOf(
            TrackEntity(id = "d1", title = "A", isDownloaded = true, cachedFormat = "FLAC", cacheSizeBytes = 1024),
            TrackEntity(id = "d2", title = "B", isDownloaded = true, cachedFormat = "MP3"),
        )
        coEvery { cacheQueueDao.getByTrackIds(listOf("d1", "d2")) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 1, trackId = "d1", remoteUrl = "http://s/rest/stream?id=d1",
                status = "pending", requestedQuality = "original",
            ),
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 2, trackId = "d2", remoteUrl = "http://s/rest/stream?id=d2",
                status = "processing", requestedQuality = "saver",
            ),
        )
        val viewModel = vm()
        assertEquals(mapOf("d1" to "original", "d2" to "saver"), viewModel.state.value.queuedLevels)
    }

    @Test
    fun `queuedLevels ignores completed failed and legacy null-quality rows`() = runTest {
        coEvery { trackDao.getDownloadedPaged(50, 0) } returns listOf(
            TrackEntity(id = "d1", title = "A", isDownloaded = true),
            TrackEntity(id = "d2", title = "B", isDownloaded = true),
            TrackEntity(id = "d3", title = "C", isDownloaded = true),
            TrackEntity(id = "d4", title = "D", isDownloaded = true),
        )
        coEvery { cacheQueueDao.getByTrackIds(any()) } returns listOf(
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 1, trackId = "d1", remoteUrl = "u", status = "completed", requestedQuality = "high",
            ),
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 2, trackId = "d2", remoteUrl = "u", status = "failed", requestedQuality = "high",
            ),
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 3, trackId = "d3", remoteUrl = "u", status = "pending", requestedQuality = null,
            ),
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 4, trackId = "d4", remoteUrl = "u", status = "pending", requestedQuality = "standard",
            ),
        )
        val viewModel = vm()
        assertEquals(mapOf("d4" to "standard"), viewModel.state.value.queuedLevels)
    }

    @Test
    fun `queuedLevels falls back to empty map when queue query throws`() = runTest {
        coEvery { trackDao.getDownloadedPaged(50, 0) } returns listOf(
            TrackEntity(id = "d1", title = "A", isDownloaded = true),
        )
        coEvery { cacheQueueDao.getByTrackIds(any()) } throws RuntimeException("db locked")
        val viewModel = vm()
        assertTrue(viewModel.state.value.queuedLevels.isEmpty())
        assertEquals(1, viewModel.state.value.tracks.size)
    }

    @Test
    fun `queuedLevels are dropped when the track leaves the queue on reload`() = runTest {
        coEvery { trackDao.getDownloadedPaged(any(), any()) } returns listOf(
            TrackEntity(id = "d1", title = "A", isDownloaded = true),
        )
        coEvery { cacheQueueDao.getByTrackIds(any()) } returnsMany listOf(
            listOf(
                com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                    id = 1, trackId = "d1", remoteUrl = "u", status = "pending", requestedQuality = "high",
                ),
            ),
            emptyList(),
        )
        val viewModel = vm()
        assertEquals(mapOf("d1" to "high"), viewModel.state.value.queuedLevels)
        viewModel.refresh()
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.state.value.queuedLevels.isEmpty())
    }

    @Test
    fun `downloadsRowStatus hides glyph when stale`() {
        assertEquals("downloaded", downloadsRowStatus(stale = false))
        assertEquals("none", downloadsRowStatus(stale = true))
    }
}
