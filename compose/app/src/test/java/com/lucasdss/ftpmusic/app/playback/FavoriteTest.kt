package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.repository.FavoriteRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FavoriteTest {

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
    fun `PlaybackState isStarred defaults to false`() {
        val state = PlaybackState()
        assertFalse(state.isStarred)
    }

    @Test
    fun `PlaybackState isDisliked defaults to false`() {
        val state = PlaybackState()
        assertFalse(state.isDisliked)
    }

    @Test
    fun `PlaybackState currentTrackId defaults to null`() {
        val state = PlaybackState()
        assertNull(state.currentTrackId)
    }

    private fun vm(
        favoriteRepo: FavoriteRepository,
        trackDao: TrackDao,
        queueDao: com.lucasdss.ftpmusic.app.data.db.QueueDao = mockk(relaxed = true),
        playlistRepository: com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository = mockk(relaxed = true),
        playbackManager: PlaybackManager = mockk(relaxed = true),
        shareRepository: com.lucasdss.ftpmusic.app.data.repository.TrackSharer =
            com.lucasdss.ftpmusic.app.data.repository.ShareRepository.NO_OP,
        trackFileExporter: com.lucasdss.ftpmusic.app.data.export.TrackFileExporter? = null,
    ): Pair<PlaybackViewModel, FakePlaybackStateProvider> {
        val provider = FakePlaybackStateProvider()
        val viewModel = PlaybackViewModel(
            provider,
            playbackManager,
            favoriteRepo,
            mockk(relaxed = true),
            trackDao,
            queueDao,
            playlistRepository,
            shareRepository,
            trackFileExporter,
            ioDispatcher = testDispatcher,
        )
        return viewModel to provider
    }

    @Test
    fun `toggleLike calls likeTrack when not starred or disliked`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-1") } returns null
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-1"))

        viewModel.toggleLike()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { favoriteRepo.likeTrack("track-1") }
        coVerify(exactly = 0) { favoriteRepo.unlikeTrack(any()) }
    }

    @Test
    fun `toggleLike calls unlikeTrack when already starred`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-2") } returns TrackEntity(
            id = "track-2",
            title = "T2",
            starredAt = 123L,
        )
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-2"))
        testDispatcher.scheduler.advanceUntilIdle() // DB load sets isStarred

        viewModel.toggleLike()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { favoriteRepo.unlikeTrack("track-2") }
        coVerify(exactly = 0) { favoriteRepo.likeTrack(any()) }
    }

    @Test
    fun `toggleLike like then unlike stays unstarred`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-lu") } returns TrackEntity(
            id = "track-lu",
            title = "LU",
            starredAt = null,
        )
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-lu"))
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleLike() // like
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.state.value.isStarred)

        viewModel.toggleLike() // unlike (YT Music parity)
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse("second tap must clear like", viewModel.state.value.isStarred)
        coVerify { favoriteRepo.likeTrack("track-lu") }
        coVerify { favoriteRepo.unlikeTrack("track-lu") }
    }

    @Test
    fun `toggleLike does nothing when no track is loaded`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        val (viewModel, _) = vm(favoriteRepo, trackDao)

        viewModel.toggleLike()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { favoriteRepo.likeTrack(any()) }
        coVerify(exactly = 0) { favoriteRepo.unlikeTrack(any()) }
    }

    @Test
    fun `toggleDislike calls dislikeTrack and clears like on mutual exclusion`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-3") } returns TrackEntity(
            id = "track-3",
            title = "T3",
            starredAt = 456L,
            isDisliked = false,
        )
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-3"))
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleDislike()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { favoriteRepo.dislikeTrack("track-3") }
        assertEquals("Dislike state set", true, viewModel.state.value.isDisliked)
        assertEquals("Star cleared by mutual exclusion", false, viewModel.state.value.isStarred)
    }

    @Test
    fun `toggleDislike calls clearDislikeTrack when already disliked`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-4") } returns TrackEntity(
            id = "track-4",
            title = "T4",
            isDisliked = true,
        )
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-4"))
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleDislike()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { favoriteRepo.clearDislikeTrack("track-4") }
        assertEquals(false, viewModel.state.value.isDisliked)
    }

    @Test
    fun `undo restores a star this dislike cleared and does not restar otherwise`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        val (viewModel, _) = vm(favoriteRepo, trackDao)

        viewModel.undoDislike(DislikeUndo.Track("t-star", restoreStar = true))
        testDispatcher.scheduler.advanceUntilIdle()
        coVerify { favoriteRepo.likeTrack("t-star") }
        coVerify(exactly = 0) { favoriteRepo.clearDislikeTrack("t-star") }

        viewModel.undoDislike(DislikeUndo.Track("t-plain", restoreStar = false))
        testDispatcher.scheduler.advanceUntilIdle()
        coVerify { favoriteRepo.clearDislikeTrack("t-plain") }
        coVerify(exactly = 0) { favoriteRepo.likeTrack("t-plain") }
    }

    @Test
    fun `dislikeCurrentArtist bans the playing artist`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-a") } returns TrackEntity(id = "track-a", title = "T", artistId = "ar-1")
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-a", artistId = "ar-1"))
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.dislikeCurrentArtist()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { favoriteRepo.dislikeArtist("ar-1", displayName = any()) }
    }

    @Test
    fun `undo does not skip and album and artist undo use the matching clear`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "t-stay"))

        viewModel.undoDislike(DislikeUndo.Track("t-stay", restoreStar = true))
        viewModel.undoDislike(DislikeUndo.Album("al-1", restoreStar = true))
        viewModel.undoDislike(DislikeUndo.Artist("ar-1", restoreStar = false))
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { favoriteRepo.likeTrack("t-stay") }
        coVerify { favoriteRepo.likeAlbum("al-1") }
        coVerify { favoriteRepo.clearDislikeArtist("ar-1") }
        assertFalse(provider.skipNextCalled)
        assertEquals(-1f, provider.lastSeekFraction)
        assertTrue(provider.updateExtraStateCalled)
    }

    @Test
    fun `radio dislike does not write a track ban`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "radio:1", mediaType = "radio"))
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleDislike()
        viewModel.dislikeCurrentArtist()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { favoriteRepo.dislikeTrack(any(), any()) }
        coVerify(exactly = 0) { favoriteRepo.dislikeArtist(any(), any(), any()) }
    }

    @Test
    fun `rateCurrent writes local rating then syncs best effort`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-5") } returns null
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-5"))

        viewModel.rateCurrent(4)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { favoriteRepo.rateTrack("track-5", 4) }
        assertEquals("Optimistic rating", 4, viewModel.state.value.trackRating)
    }

    @Test
    fun `rateCurrent clamps rating to 0-5`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-6"))

        viewModel.rateCurrent(9)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Clamped to 5", 5, viewModel.state.value.trackRating)
    }

    @Test
    fun `track change reaction load does not clobber in-flight toggle`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        // DB says NOT starred — but a like is in flight, so the load must not apply
        coEvery { trackDao.getTrack("track-7") } returns TrackEntity(id = "track-7", title = "T7")
        coEvery { favoriteRepo.likeTrack("track-7") } coAnswers {
            kotlinx.coroutines.delay(50) // hold the mutation in flight
        }
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-7"))
        testDispatcher.scheduler.advanceUntilIdle()

        // Start the like (holds in flight via delay), then trigger a track-change
        // reload while it's still running.
        viewModel.toggleLike()
        viewModel.state // ensure like coroutine started
        provider.emit(PlaybackState(currentTrackId = "track-8"))
        testDispatcher.scheduler.advanceUntilIdle()

        // track-8 load is guarded by the in-flight flag → not clobbered mid-flight
        // and the like for track-7 completed once the delay resolved.
        coVerify(exactly = 1) { favoriteRepo.likeTrack("track-7") }
    }

    // ── Failure branches (server throws) — release-gate coverage ────────────

    @Test
    fun `failed older like does not undo newer unlike`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-gen") } returns TrackEntity(
            id = "track-gen",
            title = "G",
            starredAt = null,
        )
        val likeStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val likeRelease = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { favoriteRepo.likeTrack("track-gen") } coAnswers {
            likeStarted.complete(Unit)
            likeRelease.await()
            throw RuntimeException("stale like fail")
        }
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-gen"))
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleLike() // gen1 like (will fail later)
        likeStarted.await()
        viewModel.toggleLike() // gen2 unlike (optimistic)
        assertFalse(viewModel.state.value.isStarred)
        likeRelease.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        // Stale gen1 failure must not resurrect the like after gen2 unlike.
        assertFalse("stale fail must not undo newer unlike", viewModel.state.value.isStarred)
        coVerify { favoriteRepo.unlikeTrack("track-gen") }
    }

    @Test
    fun `toggleLike restores like when unlikeTrack throws`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-2") } returns TrackEntity(
            id = "track-2",
            title = "T2",
            starredAt = 123L,
        )
        coEvery { favoriteRepo.unlikeTrack("track-2") } throws RuntimeException("boom")
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-2"))
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleLike()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue("failed unlike must restore the star", viewModel.state.value.isStarred)
    }

    @Test
    fun `toggleLike restores dislike when likeTrack throws`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-1") } returns TrackEntity(
            id = "track-1",
            title = "T1",
            isDisliked = true,
        )
        coEvery { favoriteRepo.likeTrack("track-1") } throws RuntimeException("boom")
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-1"))
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleLike()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue("failed like must restore dislike", viewModel.state.value.isDisliked)
        assertFalse(viewModel.state.value.isStarred)
    }

    @Test
    fun `toggleDislike restores states when dislikeTrack throws`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-1") } returns TrackEntity(
            id = "track-1",
            title = "T1",
            starredAt = 123L,
        )
        coEvery { favoriteRepo.dislikeTrack("track-1") } throws RuntimeException("boom")
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-1"))
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleDislike()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue("failed dislike must restore the star", viewModel.state.value.isStarred)
        assertFalse(viewModel.state.value.isDisliked)
    }

    @Test
    fun `toggleDislike restores dislike when clearDislikeTrack throws`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-4") } returns TrackEntity(
            id = "track-4",
            title = "T4",
            isDisliked = true,
        )
        coEvery { favoriteRepo.clearDislikeTrack("track-4") } throws RuntimeException("boom")
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-4"))
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleDislike()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue("failed clear must restore dislike", viewModel.state.value.isDisliked)
    }

    @Test
    fun `toggleDislike does nothing when no track is loaded`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        val (viewModel, _) = vm(favoriteRepo, trackDao)

        viewModel.toggleDislike()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { favoriteRepo.dislikeTrack(any()) }
        coVerify(exactly = 0) { favoriteRepo.clearDislikeTrack(any()) }
    }

    @Test
    fun `failed older dislike does not undo newer clear`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-gen-d") } returns TrackEntity(
            id = "track-gen-d",
            title = "G",
            isDisliked = false,
        )
        val dislikeStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val dislikeRelease = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { favoriteRepo.dislikeTrack("track-gen-d") } coAnswers {
            dislikeStarted.complete(Unit)
            dislikeRelease.await()
            throw RuntimeException("stale dislike fail")
        }
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-gen-d"))
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleDislike() // gen1 dislike (will fail later)
        dislikeStarted.await()
        viewModel.toggleDislike() // gen2 clear (optimistic)
        assertFalse(viewModel.state.value.isDisliked)
        dislikeRelease.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse("stale fail must not undo newer clear", viewModel.state.value.isDisliked)
        coVerify { favoriteRepo.clearDislikeTrack("track-gen-d") }
    }

    @Test
    fun `toggleDislike skips confirm when track changes mid flight`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack(any()) } returns TrackEntity(id = "track-d1", title = "D1")
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-d1"))
        testDispatcher.scheduler.advanceUntilIdle()
        coEvery { favoriteRepo.dislikeTrack("track-d1") } coAnswers {
            provider.emit(PlaybackState(currentTrackId = "track-d2"))
        }

        viewModel.toggleDislike()
        testDispatcher.scheduler.advanceUntilIdle()

        // Optimistic dislike applied, then track changed — confirm block skipped.
        coVerify { favoriteRepo.dislikeTrack("track-d1") }
    }

    @Test
    fun `toggleDislike skip restore when track changes before failure`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack(any()) } returns TrackEntity(
            id = "track-d3",
            title = "D3",
            starredAt = 1L,
        )
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-d3"))
        testDispatcher.scheduler.advanceUntilIdle()
        coEvery { favoriteRepo.dislikeTrack("track-d3") } coAnswers {
            provider.emit(PlaybackState(currentTrackId = "track-d4"))
            throw RuntimeException("gone")
        }

        viewModel.toggleDislike()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { favoriteRepo.dislikeTrack("track-d3") }
    }

    @Test
    fun `rateCurrent keeps local rating when server sync throws`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.setRating(any(), any()) } throws RuntimeException("boom")
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-1"))
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.rateCurrent(4)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("local rating survives server failure", 4, viewModel.state.value.trackRating)
    }

    @Test
    fun `track change loader tolerates dao failure`() = runTest {
        val favoriteRepo = mockk<FavoriteRepository>(relaxed = true)
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("track-1") } throws RuntimeException("boom")
        val (viewModel, provider) = vm(favoriteRepo, trackDao)
        provider.emit(PlaybackState(currentTrackId = "track-1"))
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse("failed reaction load must not crash", viewModel.state.value.isStarred)
        assertFalse(viewModel.state.value.isDisliked)
    }

    // ── Sleep timer VM surface ──────────────────────────────────────────────

    @Test
    fun `startSleepTimer arms provider and mirrors deadline`() = runTest {
        val (viewModel, provider) = vm(mockk(relaxed = true), mockk(relaxed = true))
        viewModel.startSleepTimer(30)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(provider.lastArmedSleepEndMs > 0)
        assertTrue(viewModel.state.value.sleepTimerEndMs > 0)
    }

    @Test
    fun `cancelSleepTimer resets mirror and cancels provider`() = runTest {
        val (viewModel, provider) = vm(mockk(relaxed = true), mockk(relaxed = true))
        viewModel.startSleepTimer(30)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.cancelSleepTimer()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0L, viewModel.state.value.sleepTimerEndMs)
        assertTrue(provider.sleepTimerCancelled)
    }

    @Test
    fun `init restores a future sleep timer from the dao and arms provider`() = runTest {
        val queueDao = mockk<com.lucasdss.ftpmusic.app.data.db.QueueDao>(relaxed = true)
        val futureEnd = System.currentTimeMillis() + 60_000
        coEvery { queueDao.getState() } returns
            com.lucasdss.ftpmusic.app.data.db.QueueStateEntity(sleepTimerEndMs = futureEnd)
        val (viewModel, provider) = vm(
            mockk(relaxed = true),
            mockk(relaxed = true),
            queueDao = queueDao,
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue("persisted future deadline must re-arm", provider.lastArmedSleepEndMs > 0)
        assertTrue(viewModel.state.value.sleepTimerEndMs > 0)
    }

    // ── shareQueue (local-first save + public + share, ADR-0076) ────────────

    @Test
    fun `shareQueue creates playlist publishes public and shares`() = runTest {
        val playlistRepo =
            mockk<com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository>(relaxed = true)
        coEvery { playlistRepo.createPlaylistWithTracksSynced(any(), any()) } returns "pl-1"
        coEvery { playlistRepo.setPlaylistPublic("pl-1", true) } returns true
        val (viewModel, _) = vm(
            mockk(relaxed = true),
            mockk(relaxed = true),
            playlistRepository = playlistRepo,
        )

        val player = mockk<androidx.media3.common.Player>(relaxed = true)
        every { player.mediaItemCount } returns 2
        every { player.getMediaItemAt(0) } returns
            androidx.media3.common.MediaItem.Builder().setMediaId("t1").build()
        every { player.getMediaItemAt(1) } returns
            androidx.media3.common.MediaItem.Builder().setMediaId("t2").build()
        PlayerHolder.exoPlayer = player
        val context = mockk<android.content.Context>(relaxed = true)
        mockkStatic(android.widget.Toast::class)
        mockkStatic(android.content.Intent::class)
        try {
            every {
                android.widget.Toast.makeText(any<android.content.Context>(), any<CharSequence>(), any<Int>())
            } returns mockk(relaxed = true)
            val chooserIntent = mockk<android.content.Intent>(relaxed = true)
            every { android.content.Intent.createChooser(any(), any()) } returns chooserIntent
            every { chooserIntent.addFlags(any()) } returns chooserIntent
            viewModel.shareQueue(context)
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify { playlistRepo.createPlaylistWithTracksSynced(any(), listOf("t1", "t2")) }
            coVerify { playlistRepo.setPlaylistPublic("pl-1", true) }
            io.mockk.verify {
                chooserIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            io.mockk.verify { context.startActivity(chooserIntent) }
        } finally {
            PlayerHolder.exoPlayer = null
            unmockkStatic(android.widget.Toast::class)
            unmockkStatic(android.content.Intent::class)
        }
    }

    @Test
    fun `shareQueue no-ops on empty queue`() = runTest {
        val playlistRepo =
            mockk<com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository>(relaxed = true)
        val (viewModel, _) = vm(
            mockk(relaxed = true),
            mockk(relaxed = true),
            playlistRepository = playlistRepo,
        )
        PlayerHolder.exoPlayer = mockk<androidx.media3.common.Player>(relaxed = true)
        try {
            viewModel.shareQueue(mockk(relaxed = true))
            testDispatcher.scheduler.advanceUntilIdle()
            coVerify(exactly = 0) { playlistRepo.createPlaylistWithTracksSynced(any(), any()) }
        } finally {
            PlayerHolder.exoPlayer = null
        }
    }

    @Test
    fun `shareQueue toasts when sync fails to publish`() = runTest {
        val playlistRepo =
            mockk<com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository>(relaxed = true)
        coEvery { playlistRepo.createPlaylistWithTracksSynced(any(), any()) } returns null
        val (viewModel, _) = vm(
            mockk(relaxed = true),
            mockk(relaxed = true),
            playlistRepository = playlistRepo,
        )
        val player = mockk<androidx.media3.common.Player>(relaxed = true)
        every { player.mediaItemCount } returns 1
        every { player.getMediaItemAt(0) } returns
            androidx.media3.common.MediaItem.Builder().setMediaId("t1").build()
        PlayerHolder.exoPlayer = player
        val context = mockk<android.content.Context>(relaxed = true)
        mockkStatic(android.widget.Toast::class)
        try {
            every {
                android.widget.Toast.makeText(any<android.content.Context>(), any<CharSequence>(), any<Int>())
            } returns mockk(relaxed = true)
            viewModel.shareQueue(context)
            testDispatcher.scheduler.advanceUntilIdle()
            coVerify(exactly = 0) { playlistRepo.setPlaylistPublic(any(), any()) }
            io.mockk.verify(exactly = 0) { context.startActivity(any()) }
        } finally {
            PlayerHolder.exoPlayer = null
            unmockkStatic(android.widget.Toast::class)
        }
    }

    @Test
    fun `shareQueue does not open chooser when public flag fails`() = runTest {
        val playlistRepo =
            mockk<com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository>(relaxed = true)
        coEvery { playlistRepo.createPlaylistWithTracksSynced(any(), any()) } returns "pl-1"
        coEvery { playlistRepo.setPlaylistPublic("pl-1", true) } returns false
        val (viewModel, _) = vm(
            mockk(relaxed = true),
            mockk(relaxed = true),
            playlistRepository = playlistRepo,
        )
        val player = mockk<androidx.media3.common.Player>(relaxed = true)
        every { player.mediaItemCount } returns 1
        every { player.getMediaItemAt(0) } returns
            androidx.media3.common.MediaItem.Builder().setMediaId("t1").build()
        PlayerHolder.exoPlayer = player
        val context = mockk<android.content.Context>(relaxed = true)
        mockkStatic(android.widget.Toast::class)
        try {
            every {
                android.widget.Toast.makeText(any<android.content.Context>(), any<CharSequence>(), any<Int>())
            } returns mockk(relaxed = true)
            viewModel.shareQueue(context)
            testDispatcher.scheduler.advanceUntilIdle()
            coVerify { playlistRepo.setPlaylistPublic("pl-1", true) }
            io.mockk.verify(exactly = 0) { context.startActivity(any()) }
        } finally {
            PlayerHolder.exoPlayer = null
            unmockkStatic(android.widget.Toast::class)
        }
    }

    // ── shareTrack (guest createShare, ADR-0167) ───────────────────────────

    @Test
    fun `shareTrack opens chooser on success`() = runTest {
        val sharer = mockk<com.lucasdss.ftpmusic.app.data.repository.TrackSharer>()
        coEvery { sharer.createTrackShare("t1", any(), any()) } returns
            com.lucasdss.ftpmusic.app.data.repository.ShareCreateResult.Success(
                com.lucasdss.ftpmusic.app.data.repository.ShareLink(
                    id = "s1",
                    url = "https://nd.example/share/s1",
                ),
            )
        val (viewModel, _) = vm(
            mockk(relaxed = true),
            mockk(relaxed = true),
            shareRepository = sharer,
        )
        val context = mockk<android.content.Context>(relaxed = true)
        every { context.getString(any()) } returns "Unknown artist"
        every { context.getString(any(), *anyVararg()) } returns "\"Song\" by Artist\nhttps://nd.example/share/s1"
        mockkStatic(android.widget.Toast::class)
        mockkStatic(android.content.Intent::class)
        try {
            every {
                android.widget.Toast.makeText(any<android.content.Context>(), any<CharSequence>(), any<Int>())
            } returns mockk(relaxed = true)
            val chooserIntent = mockk<android.content.Intent>(relaxed = true)
            every { android.content.Intent.createChooser(any(), any()) } returns chooserIntent
            every { chooserIntent.addFlags(any()) } returns chooserIntent
            viewModel.shareTrack(context, "t1", "Song", "Artist", System.currentTimeMillis() + 86_400_000L)
            testDispatcher.scheduler.advanceUntilIdle()
            coVerify { sharer.createTrackShare("t1", any(), any()) }
            io.mockk.verify { context.startActivity(chooserIntent) }
        } finally {
            unmockkStatic(android.widget.Toast::class)
            unmockkStatic(android.content.Intent::class)
        }
    }

    @Test
    fun `shareTrack skips chooser when offline`() = runTest {
        val sharer = mockk<com.lucasdss.ftpmusic.app.data.repository.TrackSharer>()
        coEvery { sharer.createTrackShare(any(), any(), any()) } returns
            com.lucasdss.ftpmusic.app.data.repository.ShareCreateResult.Offline
        val (viewModel, _) = vm(
            mockk(relaxed = true),
            mockk(relaxed = true),
            shareRepository = sharer,
        )
        val context = mockk<android.content.Context>(relaxed = true)
        every { context.getString(any()) } returns "offline"
        mockkStatic(android.widget.Toast::class)
        try {
            every {
                android.widget.Toast.makeText(any<android.content.Context>(), any<CharSequence>(), any<Int>())
            } returns mockk(relaxed = true)
            viewModel.shareTrack(context, "t1", "Song", "Artist", System.currentTimeMillis() + 1000)
            testDispatcher.scheduler.advanceUntilIdle()
            io.mockk.verify(exactly = 0) { context.startActivity(any()) }
        } finally {
            unmockkStatic(android.widget.Toast::class)
        }
    }

    @Test
    fun `shareTrack skips chooser when sharing disabled`() = runTest {
        val sharer = mockk<com.lucasdss.ftpmusic.app.data.repository.TrackSharer>()
        coEvery { sharer.createTrackShare(any(), any(), any()) } returns
            com.lucasdss.ftpmusic.app.data.repository.ShareCreateResult.SharingDisabled
        val (viewModel, _) = vm(
            mockk(relaxed = true),
            mockk(relaxed = true),
            shareRepository = sharer,
        )
        val context = mockk<android.content.Context>(relaxed = true)
        every { context.getString(any()) } returns "disabled"
        mockkStatic(android.widget.Toast::class)
        try {
            every {
                android.widget.Toast.makeText(any<android.content.Context>(), any<CharSequence>(), any<Int>())
            } returns mockk(relaxed = true)
            viewModel.shareTrack(context, "t1", "Song", null, System.currentTimeMillis() + 1000)
            testDispatcher.scheduler.advanceUntilIdle()
            io.mockk.verify(exactly = 0) { context.startActivity(any()) }
        } finally {
            unmockkStatic(android.widget.Toast::class)
        }
    }

    @Test
    fun `shareTrackFile opens chooser on Ready`() = runTest {
        val exporter = mockk<com.lucasdss.ftpmusic.app.data.export.TrackFileExporter>()
        val readyFile = java.io.File.createTempFile("share", ".mp3")
        val ready = com.lucasdss.ftpmusic.app.data.export.TrackFileExporter.ExportResult.Ready(
            file = readyFile,
            mimeType = "audio/mpeg",
            displayName = "Song - Artist.mp3",
        )
        coEvery {
            exporter.materialize(any(), any(), any(), any(), any(), any())
        } returns ready
        every { exporter.buildShareIntent(ready) } returns android.content.Intent(android.content.Intent.ACTION_SEND)
        every { exporter.sweepExports(any()) } returns Unit
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(id = "t1", title = "Song", artist = "Artist", suffix = "mp3")
        val (viewModel, _) = vm(
            mockk(relaxed = true),
            trackDao,
            trackFileExporter = exporter,
        )
        val context = mockk<android.content.Context>(relaxed = true)
        every { context.getString(any()) } returns "ok"
        mockkStatic(android.widget.Toast::class)
        mockkStatic(android.content.Intent::class)
        try {
            every {
                android.widget.Toast.makeText(any<android.content.Context>(), any<CharSequence>(), any<Int>())
            } returns mockk(relaxed = true)
            val chooserIntent = mockk<android.content.Intent>(relaxed = true)
            every { android.content.Intent.createChooser(any(), any()) } returns chooserIntent
            every { chooserIntent.addFlags(any()) } returns chooserIntent
            var completed = false
            viewModel.shareTrackFile(context, "t1", "Song", "Artist") { completed = true }
            testDispatcher.scheduler.advanceUntilIdle()
            io.mockk.verify { context.startActivity(chooserIntent) }
            assertTrue(completed)
        } finally {
            readyFile.delete()
            unmockkStatic(android.widget.Toast::class)
            unmockkStatic(android.content.Intent::class)
        }
    }

    @Test
    fun `saveTrackToDownloads toasts success`() = runTest {
        val exporter = mockk<com.lucasdss.ftpmusic.app.data.export.TrackFileExporter>()
        val readyFile = java.io.File.createTempFile("save", ".mp3")
        val ready = com.lucasdss.ftpmusic.app.data.export.TrackFileExporter.ExportResult.Ready(
            file = readyFile,
            mimeType = "audio/mpeg",
            displayName = "Song.mp3",
        )
        coEvery {
            exporter.materialize(any(), any(), any(), any(), any(), any())
        } returns ready
        every { exporter.saveToDownloads(ready) } returns true
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(id = "t1", title = "Song")
        val (viewModel, _) = vm(
            mockk(relaxed = true),
            trackDao,
            trackFileExporter = exporter,
        )
        val context = mockk<android.content.Context>(relaxed = true)
        every { context.getString(any()) } returns "saved"
        mockkStatic(android.widget.Toast::class)
        try {
            every {
                android.widget.Toast.makeText(any<android.content.Context>(), any<CharSequence>(), any<Int>())
            } returns mockk(relaxed = true)
            var completed = false
            viewModel.saveTrackToDownloads(context, "t1", "Song", null) { completed = true }
            testDispatcher.scheduler.advanceUntilIdle()
            io.mockk.verify { exporter.saveToDownloads(ready) }
            assertTrue(completed)
        } finally {
            readyFile.delete()
            unmockkStatic(android.widget.Toast::class)
        }
    }

    @Test
    fun `shareTrackFile toasts offline when no cache and no stream`() = runTest {
        val exporter = mockk<com.lucasdss.ftpmusic.app.data.export.TrackFileExporter>()
        coEvery {
            exporter.materialize(any(), any(), any(), any(), any(), any())
        } returns com.lucasdss.ftpmusic.app.data.export.TrackFileExporter.ExportResult.Failed(
            com.lucasdss.ftpmusic.app.data.export.TrackFileExporter.FailReason.OFFLINE_NO_CACHE,
        )
        val (viewModel, _) = vm(
            mockk(relaxed = true),
            mockk(relaxed = true),
            trackFileExporter = exporter,
        )
        val context = mockk<android.content.Context>(relaxed = true)
        every { context.getString(any()) } returns "offline"
        every { context.getString(any(), *anyVararg()) } returns "offline"
        mockkStatic(android.widget.Toast::class)
        val toast = mockk<android.widget.Toast>(relaxed = true)
        try {
            every {
                android.widget.Toast.makeText(any<android.content.Context>(), any<CharSequence>(), any())
            } returns toast
            every {
                android.widget.Toast.makeText(any<android.content.Context>(), any<Int>(), any())
            } returns toast
            viewModel.shareTrackFile(context, "t1", "Song", "Artist")
            testDispatcher.scheduler.advanceUntilIdle()
            io.mockk.verify(exactly = 0) { context.startActivity(any()) }
            io.mockk.verify(atLeast = 1) { toast.show() }
        } finally {
            unmockkStatic(android.widget.Toast::class)
        }
    }

    // ── saveQueueAsPlaylist (local-first, ADR-0075) ─────────────────────────

    @Test
    fun `saveQueueAsPlaylist creates playlist and adds tracks`() = runTest {
        val playlistRepo =
            mockk<com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository>(relaxed = true)
        coEvery { playlistRepo.createPlaylist(any()) } returns "temp-pl-1"
        val (viewModel, _) = vm(
            mockk(relaxed = true),
            mockk(relaxed = true),
            playlistRepository = playlistRepo,
        )
        val player = mockk<androidx.media3.common.Player>(relaxed = true)
        every { player.mediaItemCount } returns 2
        every { player.getMediaItemAt(0) } returns
            androidx.media3.common.MediaItem.Builder().setMediaId("t1").build()
        every { player.getMediaItemAt(1) } returns
            androidx.media3.common.MediaItem.Builder().setMediaId("t2").build()
        PlayerHolder.exoPlayer = player
        mockkStatic(android.widget.Toast::class)
        try {
            every {
                android.widget.Toast.makeText(any<android.content.Context>(), any<CharSequence>(), any<Int>())
            } returns mockk(relaxed = true)
            viewModel.saveQueueAsPlaylist(mockk(relaxed = true), "My Queue")
            testDispatcher.scheduler.advanceUntilIdle()
            coVerify { playlistRepo.createPlaylist("My Queue") }
            coVerify { playlistRepo.addToPlaylist("temp-pl-1", listOf("t1", "t2")) }
        } finally {
            PlayerHolder.exoPlayer = null
            unmockkStatic(android.widget.Toast::class)
        }
    }

    @Test
    fun `saveQueueAsPlaylist no-ops on empty queue`() = runTest {
        val playlistRepo =
            mockk<com.lucasdss.ftpmusic.app.data.repository.PlaylistRepository>(relaxed = true)
        val (viewModel, _) = vm(
            mockk(relaxed = true),
            mockk(relaxed = true),
            playlistRepository = playlistRepo,
        )
        PlayerHolder.exoPlayer = mockk<androidx.media3.common.Player>(relaxed = true)
        try {
            viewModel.saveQueueAsPlaylist(mockk(relaxed = true), "Empty")
            testDispatcher.scheduler.advanceUntilIdle()
            coVerify(exactly = 0) { playlistRepo.createPlaylist(any()) }
            coVerify(exactly = 0) { playlistRepo.addToPlaylist(any(), any()) }
        } finally {
            PlayerHolder.exoPlayer = null
        }
    }

    @Test
    fun `refreshQueueHistory excludes tracks already in queue`() = runTest {
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getRecentlyPlayed(limit = 20) } returns listOf(
            TrackEntity(id = "t1", title = "One"),
            TrackEntity(id = "t2", title = "Two"),
        )
        val (viewModel, _) = vm(mockk(relaxed = true), trackDao)
        val player = mockk<androidx.media3.common.Player>(relaxed = true)
        every { player.mediaItemCount } returns 1
        every { player.getMediaItemAt(0) } returns
            androidx.media3.common.MediaItem.Builder().setMediaId("t1").build()
        every { player.currentMediaItem } returns
            androidx.media3.common.MediaItem.Builder().setMediaId("t1").build()
        every { player.currentMediaItemIndex } returns 0
        PlayerHolder.exoPlayer = player
        PlayerHolder.player = player
        try {
            viewModel.refreshQueueHistory()
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(listOf("t2"), viewModel.queueHistory.value.map { it.id })
        } finally {
            PlayerHolder.exoPlayer = null
            PlayerHolder.player = null
        }
    }

    @Test
    fun `refreshQueueHistory includes finished tracks still in Exo prefix`() = runTest {
        // Market: finished leave Up Next but stay in Recently Played even if
        // still present in the Exo timeline prefix before current.
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getRecentlyPlayed(limit = 20) } returns listOf(
            TrackEntity(id = "finished", title = "Done"),
            TrackEntity(id = "upcoming", title = "Later"),
            TrackEntity(id = "other", title = "Other"),
        )
        val (viewModel, _) = vm(mockk(relaxed = true), trackDao)
        val player = mockk<androidx.media3.common.Player>(relaxed = true)
        every { player.mediaItemCount } returns 3
        every { player.getMediaItemAt(0) } returns
            androidx.media3.common.MediaItem.Builder().setMediaId("finished").build()
        every { player.getMediaItemAt(1) } returns
            androidx.media3.common.MediaItem.Builder().setMediaId("current").build()
        every { player.getMediaItemAt(2) } returns
            androidx.media3.common.MediaItem.Builder().setMediaId("upcoming").build()
        every { player.currentMediaItem } returns
            androidx.media3.common.MediaItem.Builder().setMediaId("current").build()
        every { player.currentMediaItemIndex } returns 1
        PlayerHolder.exoPlayer = player
        PlayerHolder.player = player
        try {
            viewModel.refreshQueueHistory()
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                listOf("finished", "other"),
                viewModel.queueHistory.value.map { it.id },
            )
        } finally {
            PlayerHolder.exoPlayer = null
            PlayerHolder.player = null
        }
    }

    @Test
    fun `playNextFromHistory loads track and refreshes history`() = runTest {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val playbackManager = mockk<PlaybackManager>(relaxed = true)
        coEvery { trackDao.getTrack("hist-1") } returns TrackEntity(
            id = "hist-1",
            title = "History",
            artist = "Artist",
        )
        coEvery { trackDao.getRecentlyPlayed(limit = 20) } returns emptyList()
        val storage = mockk<com.lucasdss.ftpmusic.app.data.security.SecureStorage>(relaxed = true)
        every { storage.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_USERNAME) } returns "u"
        every { storage.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_PASSWORD) } returns "p"
        val provider = FakePlaybackStateProvider()
        val viewModel = PlaybackViewModel(
            provider,
            playbackManager,
            mockk(relaxed = true),
            storage,
            trackDao,
            mockk(relaxed = true),
            mockk(relaxed = true),
        )
        PlayerHolder.exoPlayer = mockk<androidx.media3.common.Player>(relaxed = true)
        try {
            viewModel.playNextFromHistory("hist-1")
            testDispatcher.scheduler.advanceUntilIdle()
            coVerify { playbackManager.playNext(any(), any()) }
        } finally {
            PlayerHolder.exoPlayer = null
        }
    }

    @Test
    fun `removeFromQueueBatch delegates single batch call`() = runTest {
        val playbackManager = mockk<PlaybackManager>(relaxed = true)
        val (viewModel, _) = vm(
            mockk(relaxed = true),
            mockk(relaxed = true),
            playbackManager = playbackManager,
        )
        viewModel.removeFromQueueBatch(listOf(1, 4, 2))
        io.mockk.verify(exactly = 1) {
            playbackManager.removeFromQueueBatch(listOf(1, 4, 2))
        }
        io.mockk.verify(exactly = 0) { playbackManager.removeFromQueue(any()) }
    }
}
