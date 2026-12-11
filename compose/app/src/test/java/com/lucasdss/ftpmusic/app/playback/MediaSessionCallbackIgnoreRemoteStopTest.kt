package com.lucasdss.ftpmusic.app.playback

import android.app.Application
import android.content.Intent
import android.view.KeyEvent
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionResult
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MediaSessionCallbackIgnoreRemoteStopTest {

    @After
    fun tearDown() {
        A2dpSpeakerHold.resetForTests()
        BtResumeEvents.resetForTests()
    }

    @Test
    fun stopRemapsToPause() {
        val player = mockk<Player>(relaxed = true)
        val session = mockk<MediaSession>(relaxed = true)
        every { session.player } returns player
        val enabled = callback(ignore = true)
        val controller = mockk<MediaSession.ControllerInfo>(relaxed = true)

        assertEquals(
            SessionResult.RESULT_INFO_SKIPPED,
            enabled.onPlayerCommandRequest(session, controller, Player.COMMAND_STOP),
        )
        assertTrue(
            enabled.onMediaButtonEvent(session, controller, mediaStop(KeyEvent.ACTION_DOWN)),
        )

        verify(exactly = 2) { player.pause() }
        verify(exactly = 0) { player.stop() }
        verify(exactly = 0) { player.clearMediaItems() }

        assertFalse(
            enabled.onMediaButtonEvent(session, controller, mediaStop(KeyEvent.ACTION_UP)),
        )
        verify(exactly = 2) { player.pause() }
    }

    @Test
    fun stopWhenDisabled_isNotRemapped() {
        val player = mockk<Player>(relaxed = true)
        val session = mockk<MediaSession>(relaxed = true)
        every { session.player } returns player
        val disabled = callback(ignore = false)
        val controller = mockk<MediaSession.ControllerInfo>(relaxed = true)

        assertEquals(
            SessionResult.RESULT_SUCCESS,
            disabled.onPlayerCommandRequest(session, controller, Player.COMMAND_STOP),
        )
        assertFalse(
            disabled.onMediaButtonEvent(session, controller, mediaStop(KeyEvent.ACTION_DOWN)),
        )
        verify(exactly = 0) { player.pause() }
        verify(exactly = 0) { player.stop() }
    }

    @Test
    fun stopAndPlayWhileUnpluggedStayPaused() {
        A2dpSpeakerHold.hold()
        val player = mockk<Player>(relaxed = true)
        every { player.isPlaying } returns false
        val session = mockk<MediaSession>(relaxed = true)
        every { session.player } returns player
        val disabled = callback(ignore = false)
        val controller = mockk<MediaSession.ControllerInfo>(relaxed = true)

        assertEquals(
            SessionResult.RESULT_INFO_SKIPPED,
            disabled.onPlayerCommandRequest(session, controller, Player.COMMAND_STOP),
        )
        assertEquals(
            SessionResult.RESULT_INFO_SKIPPED,
            disabled.onPlayerCommandRequest(session, controller, Player.COMMAND_PLAY_PAUSE),
        )
        assertTrue(A2dpSpeakerHold.held)
        verify(exactly = 2) { player.pause() }
        verify(exactly = 0) { player.stop() }
        verify(exactly = 0) { player.play() }
    }

    private fun mediaStop(action: Int): Intent =
        Intent(Intent.ACTION_MEDIA_BUTTON).apply {
            putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(action, KeyEvent.KEYCODE_MEDIA_STOP))
        }

    private fun callback(ignore: Boolean): MediaSessionCallback = MediaSessionCallback(
        trackDao = mockk(relaxed = true),
        metadataDao = mockk(relaxed = true),
        authHelper = SubsonicAuthHelper(),
        api = mockk<SubsonicApi>(relaxed = true),
        playlistDao = mockk(relaxed = true),
        ignoreRemoteStop = { ignore },
    )
}
