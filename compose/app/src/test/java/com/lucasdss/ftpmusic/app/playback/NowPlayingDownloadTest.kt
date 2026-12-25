package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.cache.CacheService
import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NowPlayingDownloadTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `downloadCurrentTrack enqueues when the track is not pinned`() = runTest {
        val cache = mockk<CacheService>(relaxed = true)
        val downloads = mockk<DownloadManager>(relaxed = true)
        coEvery { downloads.requestDownload(match { it == "t1" }, any(), any()) } returns DownloadManager.RequestResult.QUEUED
        val (viewModel, provider) = viewModel(
            trackDao = trackDao(pinned = false),
            cache = cache,
            downloads = downloads,
        )
        provider.emit(PlaybackState(currentTrackId = "t1", title = "Song"))
        advanceUntilIdle()
        assertFalse(viewModel.state.value.isCurrentTrackDownloaded)

        viewModel.downloadCurrentTrack()
        advanceUntilIdle()

        coVerify { downloads.requestDownload("t1", any(), any()) }
        coVerify(exactly = 0) { downloads.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun `downloadCurrentTrack does nothing when the track is pinned`() = runTest {
        val cache = mockk<CacheService>(relaxed = true)
        val downloads = mockk<DownloadManager>(relaxed = true)
        val (viewModel, provider) = viewModel(
            trackDao = trackDao(pinned = true),
            cache = cache,
            downloads = downloads,
        )
        provider.emit(PlaybackState(currentTrackId = "t1", title = "Song"))
        advanceUntilIdle()
        assertTrue(viewModel.state.value.isCurrentTrackDownloaded)

        viewModel.downloadCurrentTrack()
        advanceUntilIdle()

        coVerify(exactly = 0) { downloads.requestDownload(any(), any(), any()) }
        coVerify(exactly = 0) { downloads.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun `downloadCurrentTrack skips enqueue when promote already has the file`() = runTest {
        val cache = mockk<CacheService>(relaxed = true)
        val downloads = mockk<DownloadManager>(relaxed = true)
        coEvery { downloads.requestDownload(match { it == "t1" }, any(), any()) } returns
            DownloadManager.RequestResult.PROMOTED
        val (viewModel, provider) = viewModel(
            trackDao = trackDao(pinned = false),
            cache = cache,
            downloads = downloads,
        )
        provider.emit(PlaybackState(currentTrackId = "t1", title = "Song"))
        advanceUntilIdle()

        viewModel.downloadCurrentTrack()
        advanceUntilIdle()

        coVerify { downloads.requestDownload("t1", any(), any()) }
        coVerify(exactly = 0) { downloads.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun `downloadTrack still promotes when the file is only cached`() = runTest {
        val cache = mockk<CacheService>(relaxed = true)
        val downloads = mockk<DownloadManager>(relaxed = true)
        coEvery { downloads.requestDownload(match { it == "t1" }, any(), any()) } returns
            DownloadManager.RequestResult.PROMOTED
        val dao = mockk<TrackDao>(relaxed = true)
        every { dao.watchTracksByIds(any()) } returns flowOf(emptyList())
        coEvery { dao.getTracksByIds(any()) } returns listOf(
            TrackEntity(id = "t1", title = "Song", isDownloaded = false, cachedFilePath = "/tmp/t1"),
        )
        val (viewModel, _) = viewModel(trackDao = dao, cache = cache, downloads = downloads)

        viewModel.downloadTrack("t1")
        advanceUntilIdle()

        coVerify { downloads.requestDownload("t1", any(), any()) }
        coVerify(exactly = 0) { downloads.enqueue(any(), any(), any(), any()) }
    }

    private fun trackDao(pinned: Boolean): TrackDao {
        val dao = mockk<TrackDao>(relaxed = true)
        val rows = if (pinned) {
            listOf(TrackEntity(id = "t1", title = "Song", isDownloaded = true))
        } else {
            emptyList()
        }
        every { dao.watchTracksByIds(any()) } returns flowOf(rows)
        return dao
    }

    private fun viewModel(
        trackDao: TrackDao,
        cache: CacheService,
        downloads: DownloadManager,
    ): Pair<PlaybackViewModel, FakePlaybackStateProvider> {
        val provider = FakePlaybackStateProvider()
        val viewModel = PlaybackViewModel(
            provider,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            trackDao,
            mockk(relaxed = true),
            mockk(relaxed = true),
            ioDispatcher = testDispatcher,
            cacheService = cache,
            downloadManager = downloads,
        )
        return viewModel to provider
    }
}
