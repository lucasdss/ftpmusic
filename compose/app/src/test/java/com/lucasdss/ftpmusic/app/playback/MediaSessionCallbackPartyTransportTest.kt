package com.lucasdss.ftpmusic.app.playback

import android.app.Application
import android.content.Intent
import android.view.KeyEvent
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionResult
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.party.PartyHostCommander
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MediaSessionCallbackPartyTransportTest {

    private lateinit var commander: PartyHostCommander
    private lateinit var player: Player
    private lateinit var session: MediaSession

    @Before
    fun setUp() {
        commander = mockk(relaxed = true)
        every { commander.isPartyActive() } returns true
        every { commander.sessionIsPlaying() } returns true
        player = mockk(relaxed = true)
        every { player.isPlaying } returns false
        every { player.currentPosition } returns 9_000L
        every { player.duration } returns 180_000L
        every { player.currentMediaItemIndex } returns 0
        every { player.seekBackIncrement } returns 10_000L
        every { player.seekForwardIncrement } returns 10_000L
        session = mockk(relaxed = true)
        every { session.player } returns player
    }

    @After
    fun tearDown() {
        PlayerHolder.player = null
    }

    @Test
    fun sessionCommands_casAndSkipResult() {
        val callback = callback()
        val controller = mockk<MediaSession.ControllerInfo>(relaxed = true)

        assertEquals(
            SessionResult.RESULT_INFO_SKIPPED,
            callback.onPlayerCommandRequest(session, controller, Player.COMMAND_PLAY_PAUSE),
        )
        verify(exactly = 1) { commander.pause(9_000L) }
        verify(exactly = 0) { commander.play() }

        every { commander.sessionIsPlaying() } returns false
        assertEquals(
            SessionResult.RESULT_INFO_SKIPPED,
            callback.onPlayerCommandRequest(session, controller, Player.COMMAND_PLAY_PAUSE),
        )
        verify(exactly = 1) { commander.play() }

        assertEquals(
            SessionResult.RESULT_INFO_SKIPPED,
            callback.onPlayerCommandRequest(session, controller, Player.COMMAND_SEEK_TO_NEXT),
        )
        assertEquals(
            SessionResult.RESULT_INFO_SKIPPED,
            callback.onPlayerCommandRequest(
                session,
                controller,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            ),
        )
        verify(exactly = 2) { commander.skip() }

        assertEquals(
            SessionResult.RESULT_INFO_SKIPPED,
            callback.onPlayerCommandRequest(session, controller, Player.COMMAND_SEEK_TO_PREVIOUS),
        )
        assertEquals(
            SessionResult.RESULT_INFO_SKIPPED,
            callback.onPlayerCommandRequest(
                session,
                controller,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            ),
        )
        verify(exactly = 2) { commander.previous() }

        assertTrue(callback.onMediaButtonEvent(session, controller, key(KeyEvent.KEYCODE_MEDIA_NEXT)))
        assertTrue(callback.onMediaButtonEvent(session, controller, key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)))
        assertTrue(callback.onMediaButtonEvent(session, controller, key(KeyEvent.KEYCODE_MEDIA_PLAY)))
        assertTrue(callback.onMediaButtonEvent(session, controller, key(KeyEvent.KEYCODE_MEDIA_PAUSE)))
        every { commander.sessionIsPlaying() } returns true
        assertTrue(callback.onMediaButtonEvent(session, controller, key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)))

        verify(exactly = 3) { commander.skip() }
        verify(exactly = 3) { commander.previous() }
        verify(exactly = 2) { commander.play() }
        verify(exactly = 3) { commander.pause(9_000L) }
        verify(exactly = 0) { player.play() }
        verify(exactly = 0) { player.pause() }
        verify(exactly = 0) { player.seekToNext() }
        verify(exactly = 0) { player.seekToPrevious() }
        verify(exactly = 0) { player.seekTo(any<Long>()) }
    }

    @Test
    fun sessionSeek_returnsSuccess_transportPlayerCasSkipsDelegate() {
        val callback = callback()
        val code = callback.onPlayerCommandRequest(
            session,
            mockk(relaxed = true),
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
        )
        assertEquals(SessionResult.RESULT_SUCCESS, code)
        verify(exactly = 0) { commander.seek(any()) }
        verify(exactly = 0) { player.seekTo(any<Long>()) }

        val transport = PartySessionTransportPlayer(player, commander)
        transport.seekTo(120_000L)
        verify(exactly = 1) { commander.seek(120_000L) }
        verify(exactly = 0) { player.seekTo(any<Long>()) }
        verify(exactly = 0) { player.seekTo(any<Int>(), any<Long>()) }

        transport.seekTo(250_000L)
        verify(exactly = 1) { commander.seek(180_000L) }

        transport.seekBack()
        verify { commander.seek(0L) }

        every { player.currentPosition } returns 20_000L
        transport.seekForward()
        verify { commander.seek(30_000L) }
    }

    @Test
    fun sessionSeek_unknownDuration_doesNotCasOrDelegate() {
        every { player.duration } returns 0L
        val transport = PartySessionTransportPlayer(player, commander)
        transport.seekTo(12_000L)
        verify(exactly = 0) { commander.seek(any()) }
        verify(exactly = 0) { player.seekTo(any<Long>()) }
    }

    @Test
    fun sessionSeek_otherIndex_casPlayEntry_notDelegate() {
        every { player.currentMediaItemIndex } returns 0
        every { player.mediaItemCount } returns 4
        every { player.getMediaItemAt(any()) } answers {
            androidx.media3.common.MediaItem.Builder()
                .setMediaId("t${firstArg<Int>()}")
                .build()
        }
        every { commander.entryIdAtDualIndex(any(), 3) } returns "entry-3"
        val transport = PartySessionTransportPlayer(player, commander)
        transport.seekTo(3, 1_000L)
        verify { commander.playEntry("entry-3", 1_000L) }
        verify(exactly = 0) { player.seekTo(3, 1_000L) }
        verify(exactly = 0) { commander.seek(any()) }
    }

    @Test
    fun sessionSeek_partyInactive_reachesDelegate() {
        every { commander.isPartyActive() } returns false
        val transport = PartySessionTransportPlayer(player, commander)
        transport.seekTo(12_000L)
        verify(exactly = 0) { commander.seek(any()) }
        verify(exactly = 1) { player.seekTo(12_000L) }
    }

    @Test
    fun sessionCommands_partyInactive_returnSuccess() {
        every { commander.isPartyActive() } returns false
        val callback = callback()
        val code = callback.onPlayerCommandRequest(
            session,
            mockk(relaxed = true),
            Player.COMMAND_PLAY_PAUSE,
        )
        assertEquals(SessionResult.RESULT_SUCCESS, code)
        verify(exactly = 0) { commander.play() }
        verify(exactly = 0) { commander.pause(any()) }
        assertFalse(
            callback.onMediaButtonEvent(
                session,
                mockk(relaxed = true),
                key(KeyEvent.KEYCODE_MEDIA_PLAY),
            ),
        )
    }

    private fun key(code: Int): Intent =
        Intent(Intent.ACTION_MEDIA_BUTTON).apply {
            putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, code))
        }

    private fun callback(): MediaSessionCallback = MediaSessionCallback(
        trackDao = mockk(relaxed = true),
        metadataDao = mockk(relaxed = true),
        authHelper = SubsonicAuthHelper(),
        api = mockk<SubsonicApi>(relaxed = true),
        playlistDao = mockk(relaxed = true),
        partyHostCommander = commander,
    )
}
