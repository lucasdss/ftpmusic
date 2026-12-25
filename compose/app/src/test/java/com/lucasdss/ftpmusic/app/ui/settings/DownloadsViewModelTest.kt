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
import org.junit.Assert.assertNull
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
        every { cacheQueueDao.watchByTrackIds(any()) } returns kotlinx.coroutines.flow.flowOf(emptyList())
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
        val rows = listOf(
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 1, trackId = "d1", remoteUrl = "http://s/rest/stream?id=d1",
                status = "pending", requestedQuality = "original",
            ),
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 2, trackId = "d2", remoteUrl = "http://s/rest/stream?id=d2",
                status = "processing", requestedQuality = "saver",
            ),
        )
        coEvery { cacheQueueDao.getByTrackIds(listOf("d1", "d2")) } returns rows
        every { cacheQueueDao.watchByTrackIds(any()) } returns kotlinx.coroutines.flow.flowOf(rows)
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
        val rows = listOf(
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 1, trackId = "d1", remoteUrl = "u", status = "completed", requestedQuality = "high",
            ),
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 2, trackId = "d2", remoteUrl = "u", status = "failed", isDownload = true,
                requestedQuality = "high",
            ),
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 3, trackId = "d3", remoteUrl = "u", status = "pending", requestedQuality = null,
            ),
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 4, trackId = "d4", remoteUrl = "u", status = "pending", requestedQuality = "standard",
            ),
        )
        coEvery { cacheQueueDao.getByTrackIds(any()) } returns rows
        every { cacheQueueDao.watchByTrackIds(any()) } returns kotlinx.coroutines.flow.flowOf(rows)
        val viewModel = vm()
        assertEquals(mapOf("d4" to "standard"), viewModel.state.value.queuedLevels)
        assertEquals(mapOf("d2" to "high"), viewModel.state.value.failedLevels)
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
        val queueFlow = kotlinx.coroutines.flow.MutableStateFlow(
            listOf(
                com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                    id = 1, trackId = "d1", remoteUrl = "u", status = "pending", requestedQuality = "high",
                ),
            ),
        )
        every { cacheQueueDao.watchByTrackIds(any()) } returns queueFlow
        val viewModel = vm()
        assertEquals(mapOf("d1" to "high"), viewModel.state.value.queuedLevels)
        queueFlow.value = emptyList()
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.state.value.queuedLevels.isEmpty())
    }

    @Test
    fun `queue and track watchers update downloading failed and completed metadata live`() = runTest {
        val original = TrackEntity(id = "d1", title = "A", isDownloaded = true)
        coEvery { trackDao.getDownloadedPaged(50, 0) } returns listOf(original)
        val queueFlow = kotlinx.coroutines.flow.MutableStateFlow<List<com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity>>(
            emptyList(),
        )
        val trackFlow = kotlinx.coroutines.flow.MutableStateFlow(listOf(original))
        every { cacheQueueDao.watchByTrackIds(any()) } returns queueFlow
        every { trackDao.watchTracksByIds(any()) } returns trackFlow
        val viewModel = vm()

        queueFlow.value = listOf(
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 1, trackId = "d1", remoteUrl = "u", status = "pending", requestedQuality = "saver",
            ),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(mapOf("d1" to "saver"), viewModel.state.value.queuedLevels)

        queueFlow.value = listOf(
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 1, trackId = "d1", remoteUrl = "u", status = "completed", requestedQuality = "saver",
            ),
        )
        trackFlow.value = listOf(
            original.copy(
                cachedFormat = "FLAC",
                cacheSizeBytes = 4096,
                cachedFilePath = "/c/d1",
                downloadQuality = "saver",
            ),
        )
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.state.value.queuedLevels.isEmpty())
        assertTrue(viewModel.state.value.failedLevels.isEmpty())
        assertEquals("FLAC", viewModel.state.value.tracks[0].cachedFormat)
        assertEquals(4096, viewModel.state.value.tracks[0].cacheSizeBytes)

        queueFlow.value = listOf(
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 1, trackId = "d1", remoteUrl = "u", status = "failed", isDownload = true,
                requestedQuality = "saver",
            ),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(mapOf("d1" to "saver"), viewModel.state.value.failedLevels)
    }

    @Test
    fun `failed non-download prefetch row does not show download failure`() = runTest {
        coEvery { trackDao.getDownloadedPaged(50, 0) } returns listOf(
            TrackEntity(id = "d1", title = "A", isDownloaded = true),
        )
        val rows = listOf(
            com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity(
                id = 1, trackId = "d1", remoteUrl = "u", status = "failed", isDownload = false,
                requestedQuality = "high",
            ),
        )
        coEvery { cacheQueueDao.getByTrackIds(any()) } returns rows
        every { cacheQueueDao.watchByTrackIds(any()) } returns kotlinx.coroutines.flow.flowOf(rows)

        val viewModel = vm()

        assertTrue(viewModel.state.value.failedLevels.isEmpty())
    }

    @Test
    fun `healed stale row clears cached format and size in ui state`() = runTest {
        coEvery { trackDao.getDownloadedPaged(50, 0) } returns listOf(
            TrackEntity(
                id = "d1",
                title = "Gone",
                isDownloaded = true,
                cachedFilePath = "/missing",
                cachedFormat = "FLAC",
                cacheSizeBytes = 4096,
            ),
        )
        coEvery { cacheService.healStaleCachePath("d1") } returns true
        val viewModel = vm()
        assertNull(viewModel.state.value.tracks[0].cachedFormat)
        assertNull(viewModel.state.value.tracks[0].cacheSizeBytes)
    }

    @Test
    fun `downloadsRowStatus hides glyph when stale`() {
        assertEquals("downloaded", downloadsRowStatus(stale = false))
        assertEquals("none", downloadsRowStatus(stale = true))
    }
}
