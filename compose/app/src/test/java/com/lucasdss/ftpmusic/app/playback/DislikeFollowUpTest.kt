package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DislikeFollowUpTest {
    private val storage = mockk<SecureStorage>()
    private val playbackManager = mockk<PlaybackManager>(relaxed = true)
    private val playback = mockk<PlaybackStateProvider>(relaxed = true)
    private val trackDao = mockk<TrackDao>(relaxed = true)
    private val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
    private val bus = mockk<DislikeNoticeBus>(relaxed = true)
    private val state = MutableStateFlow(PlaybackState(currentTrackId = "t1", albumId = "al1", artistId = "ar1"))

    private val followUp = DislikeFollowUp(
        storage,
        playbackManager,
        playback,
        trackDao,
        metadataDao,
        bus,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        every { playback.playbackState } returns state
        coEvery { trackDao.getTrack(any()) } returns null
        every { storage.get(SecureStorage.KEY_DISLIKE_SKIP_CURRENT) } returns null
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `current track dislike skips and announces undo with the cleared star`() = runTest {
        followUp.after(DislikeBan.Track("t1"), clearedStar = true, announce = true)
        verify { playback.skipNext() }
        verify { playbackManager.removeLaterAutoplayMatches(DislikeBan.Track("t1"), null) }
        verify {
            bus.emit(
                DislikeNotice(
                    DislikeNoticeKind.Mixes,
                    DislikeUndo.Track("t1", restoreStar = true),
                ),
            )
        }
    }

    @Test
    fun `setting off does not skip and a different row never skips`() = runTest {
        every { storage.get(SecureStorage.KEY_DISLIKE_SKIP_CURRENT) } returns "false"
        followUp.after(DislikeBan.Track("t1"), clearedStar = false, announce = true)
        verify(exactly = 0) { playback.skipNext() }

        every { storage.get(SecureStorage.KEY_DISLIKE_SKIP_CURRENT) } returns "true"
        followUp.after(DislikeBan.Track("other"), clearedStar = false, announce = false)
        verify(exactly = 0) { playback.skipNext() }
    }

    @Test
    fun `skip off still trims and still offers undo`() = runTest {
        every { storage.get(SecureStorage.KEY_DISLIKE_SKIP_CURRENT) } returns "false"
        followUp.after(DislikeBan.Track("t1"), clearedStar = false, announce = true)
        verify(exactly = 0) { playback.skipNext() }
        verify { playbackManager.removeLaterAutoplayMatches(DislikeBan.Track("t1"), null) }
        verify {
            bus.emit(
                DislikeNotice(DislikeNoticeKind.Mixes, DislikeUndo.Track("t1", restoreStar = false)),
            )
        }
    }

    @Test
    fun `trim failure still emits undo`() = runTest {
        every { playbackManager.removeLaterAutoplayMatches(any(), any()) } throws RuntimeException("trim")
        followUp.after(DislikeBan.Track("t1"), clearedStar = true, announce = true)
        verify(exactly = 0) { playback.skipNext() }
        verify {
            bus.emit(
                DislikeNotice(DislikeNoticeKind.Mixes, DislikeUndo.Track("t1", restoreStar = true)),
            )
        }
    }

    @Test
    fun `session path trims and skips without a snackbar`() = runTest {
        followUp.after(DislikeBan.Album("al1"), clearedStar = false, announce = false)
        verify { playback.skipNext() }
        verify(exactly = 0) { bus.emit(any()) }
    }
}
