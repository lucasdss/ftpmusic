package com.lucasdss.ftpmusic.app.party

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.QueueJournalDao
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.playback.CastPreferences
import com.lucasdss.ftpmusic.app.playback.CastQueueAction
import com.lucasdss.ftpmusic.app.playback.DualQueueManager
import com.lucasdss.ftpmusic.app.playback.MediaServiceStartRequest
import com.lucasdss.ftpmusic.app.playback.OptimisticQueueDelegate
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import com.lucasdss.ftpmusic.app.playback.QueueManager
import com.lucasdss.ftpmusic.app.playback.QueuePersistenceManager
import com.lucasdss.ftpmusic.app.playback.LoudnessMode
import com.lucasdss.ftpmusic.app.playback.queueEntryId
import com.lucasdss.ftpmusic.app.playback.withQueueEntryId
import io.mockk.clearMocks
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Web Jam apply-path contracts: empty clear wipes Dual, seek-to-0 applies,
 * pause+index does not force play, Cast ClearAndPlay seats position.
 */
class PartyPlaybackApplyTest {

    private val mockAppContext: android.app.Application = mockk(relaxed = true)
    private val mockPlayer: Player = mockk(relaxed = true)
    private val queueManager = QueueManager(mockk())
    private val mockPersistenceManager: QueuePersistenceManager = mockk(relaxed = true)
    private val mockOfflineModeManager: OfflineModeManager = mockk(relaxed = true)
    private val mockDownloadManager: DownloadManager = mockk(relaxed = true)
    private val castPreferences: CastPreferences = mockk(relaxed = true)
    private val mockQueueJournalDao: QueueJournalDao = mockk(relaxed = true)

    private fun mgr(fence: PartyActiveFence = PartyActiveFence()): PlaybackManager {
        val dual = DualQueueManager()
        return PlaybackManager(
            queueManager,
            mockPersistenceManager,
            mockOfflineModeManager,
            mockDownloadManager,
            castPreferences,
            mockAppContext,
            mockQueueJournalDao,
            dual,
            OptimisticQueueDelegate(dual),
            storage = null,
            partyFence = fence,
        )
    }

    private fun track(id: String) = Track(id, "Title $id", artist = "A", album = "Al", duration = 100)
    private fun url(id: String) = "http://server/rest/stream?id=$id"

    @Before
    fun setup() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns Uri.EMPTY
        PlayerHolder.player = mockPlayer
        PlayerHolder.exoPlayer = null
        PlayerHolder.isCasting = false
        PlayerHolder.loudnessAlbumContext = false
        every { mockPlayer.mediaItemCount } returns 0
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.currentPosition } returns 0L
        every { mockPlayer.isPlaying } returns false
        every { mockPlayer.currentMediaItem } returns null
        every { mockPlayer.getMediaItemAt(any()) } answers {
            MediaItem.Builder().setMediaId("stub").setUri(url("stub")).build()
        }
    }

    @After
    fun teardown() {
        unmockkStatic(Uri::class)
        PlayerHolder.player = null
        PlayerHolder.exoPlayer = null
        PlayerHolder.isCasting = false
        PlayerHolder.loudnessAlbumContext = false
        PlayerHolder.loudnessMode = LoudnessMode.OFF
        PlayerHolder.userVolume = 1f
        PlayerHolder.rgMultiplier = 1f
        MediaServiceStartRequest.clearForegroundLive()
        MediaServiceStartRequest.foregroundRequested = false
        MediaServiceStartRequest.lastForegroundAssertAtMs = 0L
    }

    @Test
    fun clearPartyPlayback_emptiesDual() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        assertTrue(m.dualQueueSize > 0)
        m.clearPartyPlayback()
        assertEquals(0, m.dualQueueSize)
        assertTrue(m.currentQueueMediaIdList().isEmpty())
    }

    @Test
    fun clearPartyPlayback_doesNotClearPersistence() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        m.clearPartyPlayback()
        // C1: party end must not wipe Room pre-party seed.
        coVerify(exactly = 0) { mockPersistenceManager.clear() }
    }

    @Test
    fun applyPartyQueue_empty_clearsDualNotTrim() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b")),
                listOf(url("a"), url("b")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = true,
            )
        }
        assertEquals(2, m.dualQueueSize)
        fence.runAsNode {
            m.applyPartyQueue(
                emptyList(),
                emptyList(),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = false,
            )
        }
        assertEquals(0, m.dualQueueSize)
    }

    @Test
    fun applyPartyQueue_clearsLoudnessAlbumContextSticky() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        PlayerHolder.loudnessAlbumContext = true
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a")),
                listOf(url("a")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = true,
            )
        }
        assertFalse(PlayerHolder.loudnessAlbumContext)
    }

    @Test
    fun dualTrackIdsMustMatchSessionAfterApplyPartyQueue() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        val sessionIds = listOf("a", "b", "c")
        fence.runAsNode {
            m.applyPartyQueue(
                sessionIds.map { track(it) },
                sessionIds.map { url(it) },
                startIndex = 1,
                positionMs = 0L,
                playWhenReady = true,
            )
        }
        assertTrue(
            PartyApplyPolicy.dualMatchesSessionTrackIds(
                dualTrackIds = m.currentQueueMediaIdList(),
                sessionTrackIds = sessionIds,
            ),
        )
    }

    @Test
    fun partyBlocksNative_playNext_doesNotMutateDualDirectly() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b")),
                listOf(url("a"), url("b")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = true,
            )
        }
        assertEquals(listOf("a", "b"), m.currentQueueMediaIdList())
        // Outside runAsNode, native Dual mutations are blocked — CAS-only path.
        m.playNext(track("c"), url("c"))
        assertEquals(listOf("a", "b"), m.currentQueueMediaIdList())
    }

    @Test
    fun applyPartyTransport_seekToZero_fromMidTrack() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns true
        every { mockPlayer.mediaItemCount } returns 2
        // Host CAS scrub / guest command: pureSeek + allowCommandSeek.
        m.applyPartyTransport(
            index = 0,
            playing = true,
            positionMs = 0L,
            pureSeek = true,
            allowCommandSeek = true,
        )
        verify { mockPlayer.seekTo(0L) }
    }

    @Test
    fun applyPartyTransport_welcomeSync_staleZero_doesNotSeek() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns true
        every { mockPlayer.mediaItemCount } returns 2
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns true
        // SSE welcome / snapshot: never sync-seek even with multi-minute gap.
        assertFalse(
            m.applyPartyTransport(
                index = 0,
                playing = true,
                positionMs = 0L,
                pureSeek = true,
                allowCommandSeek = false,
            ),
        )
        verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
    }

    @Test
    fun applyPartyTransport_compactDeltaCommand_pureSeek_seeks() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns true
        every { mockPlayer.mediaItemCount } returns 2
        assertTrue(
            m.applyPartyTransport(
                index = 0,
                playing = true,
                positionMs = 12_000L,
                pureSeek = true,
                allowCommandSeek = true,
            ),
        )
        verify { mockPlayer.seekTo(12_000L) }
    }

    @Test
    fun applyPartyTransport_pauseWithStalePosition_commandFalse_doesNotSeek() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns true
        every { mockPlayer.mediaItemCount } returns 2
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns true
        m.applyPartyTransport(
            index = 0,
            playing = false,
            positionMs = 0L,
            pureSeek = false,
            allowCommandSeek = false,
        )
        verify { mockPlayer.pause() }
        verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
    }

    @Test
    fun applyPartyTransport_hostCasScrub_pureSeek_seeks() {
        // Production host CAS: allowCommandSeek = isPurePositionSeek = true.
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns true
        every { mockPlayer.mediaItemCount } returns 2
        assertTrue(
            m.applyPartyTransport(
                index = 0,
                playing = true,
                positionMs = 8_000L,
                pureSeek = true,
                allowCommandSeek = true,
            ),
        )
        verify { mockPlayer.seekTo(8_000L) }
    }

    @Test
    fun applyPartyTransport_indexJump_stillSeatsWhenSyncSeekForbidden() {
        // Welcome/snapshot may change entry; JumpTo must still seat even though
        // same-entry sync seek is forbidden. playQueueItem only seekTo when
        // startPositionMs > 0.
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns true
        assertTrue(
            m.applyPartyTransport(
                index = 1,
                playing = true,
                positionMs = 5_000L,
                pureSeek = false,
                allowCommandSeek = false,
            ),
        )
        // JumpTo path seats the new index; not blocked by allowCommandSeek=false.
        verify { mockPlayer.seekTo(5_000L) }
    }

    @Test
    fun applyPartyTransport_playResume_largeGap_commandFalse_doesNotSeek() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns false
        every { mockPlayer.mediaItemCount } returns 2
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns false
        assertFalse(
            m.applyPartyTransport(
                index = 0,
                playing = true,
                positionMs = 0L,
                pureSeek = false,
                allowCommandSeek = false,
            ),
        )
        verify { mockPlayer.play() }
        verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
    }

    @Test
    fun applyPartyTransport_negativePosition_doesNotSeek() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.currentPosition } returns 10_000L
        every { mockPlayer.isPlaying } returns true
        every { mockPlayer.mediaItemCount } returns 2
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        every { mockPlayer.currentPosition } returns 10_000L
        every { mockPlayer.isPlaying } returns true
        assertFalse(
            m.applyPartyTransport(
                index = 0,
                playing = true,
                positionMs = -1L,
                pureSeek = true,
                allowCommandSeek = true,
            ),
        )
        verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
    }

    @Test
    fun applyPartyTransport_indexJump_positionZero_seeksDefaultIndex() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns true
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns true
        assertTrue(
            m.applyPartyTransport(
                index = 1,
                playing = true,
                positionMs = 0L,
                pureSeek = false,
                allowCommandSeek = false,
            ),
        )
        verify { mockPlayer.seekToDefaultPosition(1) }
        verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
    }

    @Test
    fun applyPartyTransport_sameIndexEntryChange_commandFalse_doesNotSeek() {
        // Same-index playEntry/previous hole: not pureSeek, JumpTo does not run,
        // restart-from-0 is lost. Pin accepted behavior until production changes.
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns false
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2
        every { mockPlayer.currentPosition } returns 45_000L
        every { mockPlayer.isPlaying } returns false
        assertFalse(
            m.applyPartyTransport(
                index = 0,
                playing = true,
                positionMs = 0L,
                pureSeek = false,
                allowCommandSeek = false,
            ),
        )
        verify { mockPlayer.play() }
        verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
        verify(exactly = 0) { mockPlayer.seekToDefaultPosition(any()) }
    }

    @Test
    fun applyPartyTransport_castUnmapped_commandFalse_doesNotSeekOrJump() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        PlayerHolder.isCasting = true
        val actions = mutableListOf<CastQueueAction>()
        m.castQueueListener = { actions.add(it) }
        every { mockPlayer.currentMediaItem } returns null
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2
        every { mockPlayer.currentPosition } returns 0L
        every { mockPlayer.isPlaying } returns false
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        every { mockPlayer.isPlaying } returns false
        every { mockPlayer.currentPosition } returns 0L
        every { mockPlayer.currentMediaItem } returns null
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2

        assertFalse(
            m.applyPartyTransport(
                index = 1,
                playing = true,
                positionMs = 5_000L,
                pureSeek = false,
                allowCommandSeek = false,
            ),
        )
        assertTrue(actions.none { it is CastQueueAction.JumpTo })
        verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
        verify { mockPlayer.play() }
    }

    @Test
    fun applyPartyTransport_identicalPosition_commandTrue_doesNotSeek() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.currentPosition } returns 12_000L
        every { mockPlayer.isPlaying } returns true
        every { mockPlayer.mediaItemCount } returns 2
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        every { mockPlayer.currentPosition } returns 12_000L
        every { mockPlayer.isPlaying } returns true
        assertFalse(
            m.applyPartyTransport(
                index = 0,
                playing = true,
                positionMs = 12_000L,
                pureSeek = true,
                allowCommandSeek = true,
            ),
        )
        verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
    }

    @Test
    fun applyPartyTransport_pureSeek_insideTwoSecondBand() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.currentPosition } returns 10_000L
        every { mockPlayer.isPlaying } returns true
        every { mockPlayer.mediaItemCount } returns 2
        m.applyPartyTransport(index = 0, playing = true, positionMs = 11_500L, pureSeek = true)
        verify { mockPlayer.seekTo(11_500L) }
    }

    @Test
    fun applyPartyTransport_shortDrift_withoutPureSeek_doesNotSeek() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.currentPosition } returns 10_000L
        every { mockPlayer.isPlaying } returns true
        every { mockPlayer.mediaItemCount } returns 2
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        m.applyPartyTransport(index = 0, playing = true, positionMs = 11_500L)
        verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
    }

    @Test
    fun applyPartyTransport_pauseDoesNotLeavePlayingAfterIndexJump() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2
        every { mockPlayer.currentPosition } returns 1_000L
        every { mockPlayer.isPlaying } returns true
        m.applyPartyTransport(index = 1, playing = false, positionMs = 0L)
        verify { mockPlayer.pause() }
    }

    @Test
    fun applyPartyTransport_idleWithItems_preparesThenPlays_withoutMovingSeat() {
        val m = albumMgr()
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        seatPlayer(state = Player.STATE_IDLE, playing = false, positionMs = 88_778L)
        m.applyPartyTransport(index = 0, playing = true, positionMs = 88_778L)
        verify(exactly = 1) { mockPlayer.prepare() }
        verify(exactly = 1) { mockPlayer.play() }
        verifyOrder {
            mockPlayer.prepare()
            mockPlayer.play()
        }
        verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
        verify(exactly = 0) { mockPlayer.stop() }
        verify(exactly = 0) { mockPlayer.clearMediaItems() }
    }

    @Test
    fun applyPartyTransport_readyPaused_playsWithoutPrepare() {
        val m = albumMgr()
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        seatPlayer(state = Player.STATE_READY, playing = false)
        m.applyPartyTransport(index = 0, playing = true, positionMs = 10_000L)
        verify(exactly = 1) { mockPlayer.play() }
        verify(exactly = 0) { mockPlayer.prepare() }
        verify(exactly = 0) { mockPlayer.pause() }
        verify(exactly = 0) { mockPlayer.stop() }
        verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
        verify(exactly = 0) { mockPlayer.clearMediaItems() }
    }

    @Test
    fun applyPartyTransport_alreadyPlaying_doesNotPrepareOrPlay() {
        val m = albumMgr()
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        seatPlayer(state = Player.STATE_READY, playing = true)
        m.applyPartyTransport(index = 0, playing = true, positionMs = 10_000L)
        verify(exactly = 0) { mockPlayer.play() }
        verify(exactly = 0) { mockPlayer.prepare() }
        verify(exactly = 0) { mockPlayer.pause() }
    }

    @Test
    fun applyPartyTransport_buffering_playsWithoutPrepare() {
        val m = albumMgr()
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        seatPlayer(state = Player.STATE_BUFFERING, playing = false)
        m.applyPartyTransport(index = 0, playing = true, positionMs = 10_000L)
        verify(exactly = 1) { mockPlayer.play() }
        verify(exactly = 0) { mockPlayer.prepare() }
        verify(exactly = 0) { mockPlayer.pause() }
        verify(exactly = 0) { mockPlayer.stop() }
        verify(exactly = 0) { mockPlayer.clearMediaItems() }
    }

    @Test
    fun applyPartyTransport_pause_doesNotPrepare() {
        val m = albumMgr()
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        seatPlayer(state = Player.STATE_READY, playing = false)
        m.applyPartyTransport(index = 0, playing = false, positionMs = 10_000L)
        verify(exactly = 1) { mockPlayer.pause() }
        verify(exactly = 0) { mockPlayer.prepare() }
        verify(exactly = 0) { mockPlayer.play() }
        verify(exactly = 0) { mockPlayer.stop() }
        verify(exactly = 0) { mockPlayer.clearMediaItems() }
    }

    @Test
    fun applyPartyTransport_castIdle_playsWithoutPrepare() {
        val m = albumMgr()
        PlayerHolder.isCasting = true
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        seatPlayer(state = Player.STATE_IDLE, playing = false)
        m.applyPartyTransport(index = 0, playing = true, positionMs = 10_000L)
        verify { mockPlayer.play() }
        verify(exactly = 0) { mockPlayer.prepare() }
    }

    @Test
    fun applyPartyTransport_idleWithNoItems_doesNotPrepare() {
        val m = albumMgr()
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        seatPlayer(state = Player.STATE_IDLE, playing = false, count = 0)
        m.applyPartyTransport(index = 0, playing = true, positionMs = 10_000L)
        verify { mockPlayer.play() }
        verify(exactly = 0) { mockPlayer.prepare() }
    }

    private fun albumMgr(): PlaybackManager {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        return m
    }

    private fun seatPlayer(
        state: Int,
        playing: Boolean,
        count: Int = 2,
        positionMs: Long = 10_000L,
    ) {
        every { mockPlayer.playbackState } returns state
        every { mockPlayer.isPlaying } returns playing
        every { mockPlayer.mediaItemCount } returns count
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.currentPosition } returns positionMs
    }

    @Test
    fun applyPartyTransport_castUnmappedCanonicalIndex_skipsJumpTo_stillPlays() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        PlayerHolder.isCasting = true
        val actions = mutableListOf<CastQueueAction>()
        m.castQueueListener = { actions.add(it) }
        // Unmapped Cast item → currentCanonicalIndex fail-closes to -1.
        every { mockPlayer.currentMediaItem } returns null
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2
        every { mockPlayer.currentPosition } returns 0L
        every { mockPlayer.isPlaying } returns false
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        every { mockPlayer.isPlaying } returns false
        every { mockPlayer.currentPosition } returns 0L
        every { mockPlayer.currentMediaItem } returns null

        m.applyPartyTransport(index = 1, playing = true, positionMs = 5_000L)

        assertTrue(actions.none { it is CastQueueAction.JumpTo })
        verify { mockPlayer.play() }
        verify { mockPlayer.seekTo(5_000L) }
    }

    @Test
    fun applyPartyTransport_castMappedDifferentIndex_emitsJumpTo() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        PlayerHolder.isCasting = true
        val actions = mutableListOf<CastQueueAction>()
        m.castQueueListener = { actions.add(it) }
        val itemA = MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
            .withQueueEntryId(m.mergedMediaItems()[0].queueEntryId())
        every { mockPlayer.currentMediaItem } returns itemA
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2
        every { mockPlayer.currentPosition } returns 1_000L
        every { mockPlayer.isPlaying } returns true

        m.applyPartyTransport(index = 1, playing = true, positionMs = 0L)

        assertEquals(1, actions.filterIsInstance<CastQueueAction.JumpTo>().size)
    }

    @Test
    fun applyPartyQueue_cast_seatsStartPosition() {
        val m = mgr()
        PlayerHolder.isCasting = true
        PlayerHolder.exoPlayer = mockPlayer
        val actions = mutableListOf<CastQueueAction>()
        m.castQueueListener = { actions.add(it) }
        every { mockPlayer.mediaItemCount } returns 2
        m.applyPartyQueue(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            startIndex = 1,
            positionMs = 12_000L,
            playWhenReady = false,
        )
        val clear = actions.filterIsInstance<CastQueueAction.ClearAndPlay>().single()
        assertEquals(1, clear.startIndex)
        assertEquals(12_000L, clear.startPositionMs)
        verify { mockPlayer.pause() }
    }

    @Test
    fun applyPartyQueue_preservesPriorityBandForUpNext() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b"), track("c")),
                listOf(url("a"), url("b"), url("c")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = true,
                bands = listOf("CONTEXT", "PRIORITY", "CONTEXT"),
            )
        }
        assertEquals(listOf(false, true, false), m.isPriorityFlags())
        assertEquals(1, m.priorityQueueSize)
    }

    @Test
    fun applyPartyQueue_cast_incrementalAdd_syncsExoBeforeCastAdd() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        val exo: Player = mockk(relaxed = true)
        PlayerHolder.isCasting = true
        PlayerHolder.exoPlayer = exo
        PlayerHolder.player = mockPlayer
        val actions = mutableListOf<CastQueueAction>()
        m.castQueueListener = { actions.add(it) }
        every { exo.mediaItemCount } returns 2
        every { exo.currentMediaItemIndex } returns 0
        every { exo.currentPosition } returns 1_000L
        every { exo.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 1_000L
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.isPlaying } returns true
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b")),
                listOf(url("a"), url("b")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = true,
                bands = listOf("CONTEXT", "CONTEXT"),
            )
        }
        io.mockk.clearMocks(exo, mockPlayer, answers = false, recordedCalls = true)
        every { exo.mediaItemCount } returns 2
        every { exo.currentMediaItemIndex } returns 0
        every { exo.currentPosition } returns 55_000L
        every { exo.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 55_000L
        every { mockPlayer.isPlaying } returns true
        actions.clear()
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b"), track("c")),
                listOf(url("a"), url("b"), url("c")),
                startIndex = 0,
                positionMs = 12_000L,
                playWhenReady = true,
                bands = listOf("CONTEXT", "PRIORITY", "CONTEXT"),
            )
        }
        // Exo must be rebuilt from Dual before Cast Add (remote>exo guard).
        verify(atLeast = 1) { exo.setMediaItems(any(), any<Int>(), any<Long>()) }
        assertEquals(1, actions.filterIsInstance<CastQueueAction.Add>().size)
        assertEquals(3, m.dualQueueSize)
        assertEquals(listOf(false, true, false), m.isPriorityFlags())
    }

    @Test
    fun applyPartyQueue_cast_playNext_keepsNeighborEntryId() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        val exo: Player = mockk(relaxed = true)
        PlayerHolder.isCasting = true
        PlayerHolder.exoPlayer = exo
        PlayerHolder.player = mockPlayer
        val actions = mutableListOf<CastQueueAction>()
        m.castQueueListener = { actions.add(it) }
        every { exo.currentMediaItemIndex } returns 0
        every { exo.currentPosition } returns 1_000L
        every { exo.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 1_000L
        every { mockPlayer.isPlaying } returns true
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b"), track("c")),
                listOf(url("a"), url("b"), url("c")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = true,
                bands = listOf("CONTEXT", "CONTEXT", "CONTEXT"),
            )
        }
        val seeded = m.entryIds()
        assertEquals(3, seeded.size)
        actions.clear()
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("x"), track("b"), track("c")),
                listOf(url("a"), url("x"), url("b"), url("c")),
                startIndex = 0,
                positionMs = 4_000L,
                playWhenReady = true,
                bands = listOf("CONTEXT", "PRIORITY", "CONTEXT", "CONTEXT"),
            )
        }
        val add = actions.filterIsInstance<CastQueueAction.Add>().single()
        assertEquals(seeded[1], add.beforeEntryId)
        assertEquals(seeded[0], m.entryIds()[0])
        assertEquals(seeded[1], m.entryIds()[2])
        assertEquals(listOf(false, true, false, false), m.isPriorityFlags())
    }

    @Test
    fun applyPartyQueue_leadingPriority_staysFlatContext() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("p"), track("a")),
                listOf(url("p"), url("a")),
                startIndex = 1,
                positionMs = 0L,
                playWhenReady = true,
                bands = listOf("PRIORITY", "CONTEXT"),
            )
        }
        assertEquals(listOf("p", "a"), m.currentQueueMediaIdList())
        assertEquals(listOf(false, false), m.isPriorityFlags())
    }

    @Test
    fun applyPartyQueue_incrementalAppend_usesAddMediaItemNotSetMediaItems() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b")),
                listOf(url("a"), url("b")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = true,
            )
        }
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 55_000L
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2
        every { mockPlayer.isPlaying } returns true
        io.mockk.clearMocks(mockPlayer, answers = false, recordedCalls = true)
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 55_000L
        every { mockPlayer.isPlaying } returns true
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b"), track("c")),
                listOf(url("a"), url("b"), url("c")),
                startIndex = 0,
                positionMs = 12_000L, // stale session pos — must not setMediaItems rewind
                playWhenReady = true,
            )
        }
        verify(exactly = 0) { mockPlayer.setMediaItems(any(), any<Int>(), any<Long>()) }
        verify(atLeast = 1) { mockPlayer.addMediaItem(any<Int>(), any()) }
        assertEquals(3, m.dualQueueSize)
    }

    @Test
    fun applyPartyQueue_singleMove_usesMoveMediaItemNotSetMediaItems() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b"), track("c")),
                listOf(url("a"), url("b"), url("c")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = true,
            )
        }
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 77_000L
        every { mockPlayer.isPlaying } returns true
        io.mockk.clearMocks(mockPlayer, answers = false, recordedCalls = true)
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 77_000L
        every { mockPlayer.isPlaying } returns true
        // C7: reorder must moveMediaItem — never setMediaItems hiccup
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("c"), track("b")),
                listOf(url("a"), url("c"), url("b")),
                startIndex = 0,
                positionMs = 5_000L,
                playWhenReady = true,
            )
        }
        verify(exactly = 0) { mockPlayer.setMediaItems(any(), any<Int>(), any<Long>()) }
        // [a,b,c] → [a,c,b] is moveMediaItem(1, 2) (b forward) / equivalent to c back
        verify(exactly = 1) { mockPlayer.moveMediaItem(1, 2) }
    }

    @Test
    fun applyPartyQueue_duplicateTrackIds_entryIdMove_usesMoveMediaItemNotSetMediaItems() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("A"), track("A"), track("B")),
                listOf(url("A"), url("A"), url("B")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = true,
                prevEntryIds = null,
                nextEntryIds = listOf("e1", "e2", "e3"),
                prevTrackIds = null,
            )
        }
        assertEquals(listOf("A", "A", "B"), m.currentQueueMediaIdList())
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("A").setUri(url("A")).build()
        every { mockPlayer.currentPosition } returns 40_000L
        every { mockPlayer.isPlaying } returns true
        io.mockk.clearMocks(mockPlayer, answers = false, recordedCalls = true)
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("A").setUri(url("A")).build()
        every { mockPlayer.currentPosition } returns 40_000L
        every { mockPlayer.isPlaying } returns true

        // Swap first two duplicate A entries: e1,e2,e3 → e2,e1,e3
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("A"), track("A"), track("B")),
                listOf(url("A"), url("A"), url("B")),
                startIndex = 0,
                positionMs = 40_000L,
                playWhenReady = true,
                prevEntryIds = listOf("e1", "e2", "e3"),
                nextEntryIds = listOf("e2", "e1", "e3"),
                prevTrackIds = listOf("A", "A", "B"),
            )
        }
        verify(exactly = 0) { mockPlayer.setMediaItems(any(), any<Int>(), any<Long>()) }
        verify(exactly = 1) { mockPlayer.moveMediaItem(0, 1) }
        assertEquals(listOf("A", "A", "B"), m.currentQueueMediaIdList())
    }

    @Test
    fun applyPartyQueue_entryIdMove_preservesDualIntQueueEntryIds() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val dual = DualQueueManager()
        val m = PlaybackManager(
            queueManager,
            mockPersistenceManager,
            mockOfflineModeManager,
            mockDownloadManager,
            castPreferences,
            mockAppContext,
            mockQueueJournalDao,
            dual,
            OptimisticQueueDelegate(dual),
            storage = null,
            partyFence = fence,
        )
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b"), track("c")),
                listOf(url("a"), url("b"), url("c")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = false,
                nextEntryIds = listOf("e1", "e2", "e3"),
            )
        }
        val intsBefore = dual.getMerged().map { it.queueEntryId() }
        assertEquals(3, intsBefore.distinct().size)
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 10_000L
        io.mockk.clearMocks(mockPlayer, answers = false, recordedCalls = true)
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 10_000L

        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("c"), track("b")),
                listOf(url("a"), url("c"), url("b")),
                startIndex = 0,
                positionMs = 10_000L,
                playWhenReady = false,
                prevEntryIds = listOf("e1", "e2", "e3"),
                nextEntryIds = listOf("e1", "e3", "e2"),
                prevTrackIds = listOf("a", "b", "c"),
            )
        }
        val intsAfter = dual.getMerged().map { it.queueEntryId() }
        // Permutation of the same int stamps — no restamp.
        assertEquals(intsBefore.toSet(), intsAfter.toSet())
        assertEquals(listOf(intsBefore[0], intsBefore[2], intsBefore[1]), intsAfter)
        verify(exactly = 0) { mockPlayer.setMediaItems(any(), any<Int>(), any<Long>()) }
        verify(exactly = 1) { mockPlayer.moveMediaItem(1, 2) }
    }

    @Test
    fun applyPartyQueue_dualDesync_fallsBackToFull() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b"), track("c")),
                listOf(url("a"), url("b"), url("c")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = false,
            )
        }
        io.mockk.clearMocks(mockPlayer, answers = false, recordedCalls = true)
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 1_000L
        // Claim prev was x,y,z but Dual is a,b,c → desync Full.
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("c"), track("b")),
                listOf(url("a"), url("c"), url("b")),
                startIndex = 0,
                positionMs = 1_000L,
                playWhenReady = false,
                prevEntryIds = listOf("e1", "e2", "e3"),
                nextEntryIds = listOf("e1", "e3", "e2"),
                prevTrackIds = listOf("x", "y", "z"),
            )
        }
        verify(atLeast = 1) { mockPlayer.setMediaItems(any(), any<Int>(), any<Long>()) }
        verify(exactly = 0) { mockPlayer.moveMediaItem(any(), any()) }
    }

    @Test
    fun applyPartyQueue_cast_entryIdSingleMove_emitsMoveNotClearAndPlay() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val dual = DualQueueManager()
        val m = PlaybackManager(
            queueManager,
            mockPersistenceManager,
            mockOfflineModeManager,
            mockDownloadManager,
            castPreferences,
            mockAppContext,
            mockQueueJournalDao,
            dual,
            OptimisticQueueDelegate(dual),
            storage = null,
            partyFence = fence,
        )
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b"), track("c")),
                listOf(url("a"), url("b"), url("c")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = false,
                nextEntryIds = listOf("e1", "e2", "e3"),
            )
        }
        val intsBefore = dual.getMerged().map { it.queueEntryId() }
        PlayerHolder.isCasting = true
        PlayerHolder.exoPlayer = mockPlayer
        val actions = mutableListOf<CastQueueAction>()
        m.castQueueListener = { actions.add(it) }
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 10_000L
        io.mockk.clearMocks(mockPlayer, answers = false, recordedCalls = true)
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 10_000L

        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("c"), track("b")),
                listOf(url("a"), url("c"), url("b")),
                startIndex = 0,
                positionMs = 10_000L,
                playWhenReady = false,
                prevEntryIds = listOf("e1", "e2", "e3"),
                nextEntryIds = listOf("e1", "e3", "e2"),
                prevTrackIds = listOf("a", "b", "c"),
            )
        }
        assertTrue(actions.none { it is CastQueueAction.ClearAndPlay })
        val move = actions.filterIsInstance<CastQueueAction.Move>().single()
        assertEquals(intsBefore[1], move.entryId)
        verify(exactly = 0) { mockPlayer.setMediaItems(any(), any<Int>(), any<Long>()) }
        verify(exactly = 0) { mockPlayer.moveMediaItem(any(), any()) }
    }

    @Test
    fun applyPartyQueue_cast_multiPermutation_clearAndPlay() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b"), track("c")),
                listOf(url("a"), url("b"), url("c")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = false,
                nextEntryIds = listOf("e1", "e2", "e3"),
            )
        }
        PlayerHolder.isCasting = true
        PlayerHolder.exoPlayer = mockPlayer
        val actions = mutableListOf<CastQueueAction>()
        m.castQueueListener = { actions.add(it) }
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 5_000L
        io.mockk.clearMocks(mockPlayer, answers = false, recordedCalls = true)
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 5_000L

        // Reverse 3 → multi; Cast ADR fence keeps ClearAndPlay.
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("c"), track("b"), track("a")),
                listOf(url("c"), url("b"), url("a")),
                startIndex = 0,
                positionMs = 5_000L,
                playWhenReady = false,
                prevEntryIds = listOf("e1", "e2", "e3"),
                nextEntryIds = listOf("e3", "e2", "e1"),
                prevTrackIds = listOf("a", "b", "c"),
            )
        }
        assertTrue(actions.any { it is CastQueueAction.ClearAndPlay })
        assertTrue(actions.none { it is CastQueueAction.Move })
    }

    @Test
    fun applyPartyQueue_local_multiMove_usesMoveMediaItemNotSetMediaItems() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b"), track("c")),
                listOf(url("a"), url("b"), url("c")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = true,
            )
        }
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 20_000L
        every { mockPlayer.isPlaying } returns true
        io.mockk.clearMocks(mockPlayer, answers = false, recordedCalls = true)
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 20_000L
        every { mockPlayer.isPlaying } returns true

        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("c"), track("b"), track("a")),
                listOf(url("c"), url("b"), url("a")),
                startIndex = 0,
                positionMs = 1_000L,
                playWhenReady = true,
                prevEntryIds = listOf("e1", "e2", "e3"),
                nextEntryIds = listOf("e3", "e2", "e1"),
                prevTrackIds = listOf("a", "b", "c"),
            )
        }
        verify(exactly = 0) { mockPlayer.setMediaItems(any(), any<Int>(), any<Long>()) }
        verify(exactly = 2) { mockPlayer.moveMediaItem(any(), any()) }
        assertEquals(listOf("c", "b", "a"), m.currentQueueMediaIdList())
    }

    @Test
    fun applyPartyQueue_movePlayingEntry_keepsLivePosition() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b"), track("c")),
                listOf(url("a"), url("b"), url("c")),
                startIndex = 1,
                positionMs = 20_000L,
                playWhenReady = true,
            )
        }
        PlayerHolder.isCasting = true
        PlayerHolder.exoPlayer = mockPlayer
        val actions = mutableListOf<CastQueueAction>()
        m.castQueueListener = { actions.add(it) }
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("b").setUri(url("b")).build()
        every { mockPlayer.currentPosition } returns 20_000L
        every { mockPlayer.isPlaying } returns true
        clearMocks(mockPlayer, answers = false, recordedCalls = true)
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("b").setUri(url("b")).build()
        every { mockPlayer.currentPosition } returns 20_000L
        every { mockPlayer.isPlaying } returns true

        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("c"), track("b")),
                listOf(url("a"), url("c"), url("b")),
                startIndex = 2,
                positionMs = 1_000L,
                playWhenReady = true,
            )
        }

        assertEquals(listOf("a", "c", "b"), m.currentQueueMediaIdList())
        assertEquals(2, m.currentQueueIndex())
        assertEquals(1, actions.filterIsInstance<CastQueueAction.Move>().size)
        assertTrue(actions.none { it is CastQueueAction.JumpTo })
        verify(exactly = 0) { mockPlayer.setMediaItems(any(), any<Int>(), any<Long>()) }
        verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
        verify(exactly = 0) { mockPlayer.seekTo(1_000L) }
    }

    @Test
    fun applyPartyQueue_singleMoveWithNewTransport_stillSeats() {
        val fence = PartyActiveFence()
        fence.setActive(true)
        val m = mgr(fence)
        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("a"), track("b"), track("c")),
                listOf(url("a"), url("b"), url("c")),
                startIndex = 0,
                positionMs = 0L,
                playWhenReady = true,
            )
        }
        val seatEntry = m.mergedMediaItems()[1].queueEntryId()
        PlayerHolder.isCasting = true
        PlayerHolder.exoPlayer = mockPlayer
        val actions = mutableListOf<CastQueueAction>()
        m.castQueueListener = { actions.add(it) }
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 20_000L
        every { mockPlayer.isPlaying } returns true
        clearMocks(mockPlayer, answers = false, recordedCalls = true)
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri(url("a")).build()
        every { mockPlayer.currentPosition } returns 20_000L
        every { mockPlayer.isPlaying } returns true

        fence.runAsNode {
            m.applyPartyQueue(
                listOf(track("b"), track("a"), track("c")),
                listOf(url("b"), url("a"), url("c")),
                startIndex = 0,
                positionMs = 4_000L,
                playWhenReady = true,
            )
        }

        assertEquals(listOf("b", "a", "c"), m.currentQueueMediaIdList())
        val jump = actions.filterIsInstance<CastQueueAction.JumpTo>().single()
        assertEquals(seatEntry, jump.entryId)
        assertEquals(1, actions.filterIsInstance<CastQueueAction.Move>().size)
        assertTrue(actions.none { it is CastQueueAction.ClearAndPlay })
        verify(exactly = 0) { mockPlayer.setMediaItems(any(), any<Int>(), any<Long>()) }
    }

    @Test
    fun applyPartyTransport_castMinusOne_receiverMapsOtherIndex_emitsOneJumpTo() {
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        val merged = m.mergedMediaItems()
        assertTrue(merged[0].queueEntryId() > 0)
        PlayerHolder.isCasting = true
        val actions = mutableListOf<CastQueueAction>()
        m.castQueueListener = { actions.add(it) }
        m.castReceiverItemId = { merged[0].queueEntryId() }
        every { mockPlayer.currentMediaItem } returns null
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2
        every { mockPlayer.currentPosition } returns 10_000L
        every { mockPlayer.isPlaying } returns false
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        every { mockPlayer.currentMediaItem } returns null
        every { mockPlayer.currentPosition } returns 10_000L
        every { mockPlayer.isPlaying } returns false

        m.applyPartyTransport(index = 1, playing = true, positionMs = 11_500L)

        val jump = actions.filterIsInstance<CastQueueAction.JumpTo>().single()
        assertEquals(merged[1].queueEntryId(), jump.entryId)
        assertEquals(11_500L, jump.positionMs)
        verify { mockPlayer.play() }
        // Position rides on JumpTo — no pre-jump deadband seek on the old item.
        verify(exactly = 0) { mockPlayer.seekTo(any<Long>()) }
        verify(exactly = 0) { mockPlayer.pause() }
    }

    @Test
    fun applyPartyTransport_castMinusOne_insertItemId_usesEntryIdHint_emitsJumpTo() {
        // Insert-without-itemId: receiver assigns 9001; Dual entryId lives in customData.
        val m = mgr()
        m.playAlbum(
            listOf(track("a"), track("b")),
            listOf(url("a"), url("b")),
            skipPersistence = true,
        )
        val merged = m.mergedMediaItems()
        val dualEntry = merged[0].queueEntryId()
        assertTrue(dualEntry > 0)
        PlayerHolder.isCasting = true
        val actions = mutableListOf<CastQueueAction>()
        m.castQueueListener = { actions.add(it) }
        m.castReceiverItemId = { 9001 }
        m.castEntryIdHint = { id -> dualEntry.takeIf { id == 9001 } }
        every { mockPlayer.currentMediaItem } returns null
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2
        every { mockPlayer.currentPosition } returns 10_000L
        every { mockPlayer.isPlaying } returns false
        clearMocks(mockPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        every { mockPlayer.currentMediaItem } returns null
        every { mockPlayer.currentPosition } returns 10_000L
        every { mockPlayer.isPlaying } returns false

        m.applyPartyTransport(index = 1, playing = true, positionMs = 11_500L)

        val jump = actions.filterIsInstance<CastQueueAction.JumpTo>().single()
        assertEquals(merged[1].queueEntryId(), jump.entryId)
    }

    @Test
    fun setPartyVolume_setsPlayerGainOnly() {
        val audio = mockk<AudioManager>(relaxed = true)
        every { mockAppContext.getSystemService(Context.AUDIO_SERVICE) } returns audio
        every { mockAppContext.getSystemService(AudioManager::class.java) } returns audio
        every { mockPlayer.volume } returns 1f
        every { mockPlayer.currentMediaItem } returns null
        PlayerHolder.player = mockPlayer
        PlayerHolder.exoPlayer = mockPlayer
        PlayerHolder.loudnessMode = LoudnessMode.OFF
        PlayerHolder.userVolume = 1f
        val m = mgr()

        m.setPartyVolume(0.4f)

        assertEquals(0.4f, PlayerHolder.userVolume, 0.001f)
        verify { mockPlayer.volume = 0.4f }
        verify(exactly = 0) { audio.setStreamVolume(AudioManager.STREAM_MUSIC, any(), any()) }
        verify(exactly = 0) { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, any(), any()) }
        verify(exactly = 0) { audio.setStreamVolume(any(), any(), any()) }
    }

}
