package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.Player
import com.lucasdss.ftpmusic.app.party.PartyHostCommander
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Exo owns audio focus. While a party is live, focus loss and becoming-noisy
 * must CAS pause so the session does not stay playing.
 */
class AudioFocusNoisyPartyTest {

    private lateinit var service: MediaService
    private lateinit var player: Player
    private lateinit var party: PartyHostCommander
    private lateinit var listener: Player.Listener

    @Before
    fun setUp() {
        player = mockk(relaxed = true)
        every { player.currentPosition } returns 12_500L
        every { player.isPlaying } returns true
        every { player.playWhenReady } returns false
        every { player.playbackState } returns Player.STATE_READY
        party = mockk(relaxed = true)
        every { party.isPartyActive() } returns true
        service = MediaService()
        injectField(service, "partyHostCommander", party)
        PlayerHolder.player = player
        PlayerHolder.isCasting = false
        A2dpSpeakerHold.resetForTests()
        listener = playerListener(service)
    }

    @After
    fun tearDown() {
        PlayerHolder.player = null
        PlayerHolder.isCasting = false
        A2dpSpeakerHold.resetForTests()
    }

    @Test
    fun focusLossAndBecomingNoisy_casPause() {
        listener.onPlayWhenReadyChanged(
            false,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
        )
        listener.onPlayWhenReadyChanged(
            false,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
        )

        verify(exactly = 2) { party.pause(12_500L) }
        verify(exactly = 0) { player.pause() }
        verify(exactly = 0) { player.play() }
    }

    @Test
    fun userPauseAndFocusGain_doNotCas() {
        listener.onPlayWhenReadyChanged(
            false,
            Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
        )
        listener.onPlayWhenReadyChanged(
            true,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
        )
        listener.onPlayWhenReadyChanged(
            false,
            Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE,
        )

        verify(exactly = 0) { party.pause(any()) }
    }

    @Test
    fun focusLoss_partyInactive_doesNotCas() {
        every { party.isPartyActive() } returns false

        listener.onPlayWhenReadyChanged(
            false,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
        )

        verify(exactly = 0) { party.pause(any()) }
    }

    @Test
    fun focusGainWhileUnpluggedPausesPhoneSpeaker() {
        BtResumeEvents.resetForTests()
        A2dpSpeakerHold.hold()
        every { party.isPartyActive() } returns false

        listener.onPlayWhenReadyChanged(
            true,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
        )

        verify(exactly = 1) { player.pause() }
        assertTrue(BtResumeEvents.recent().any { it.contains("speaker_resume_blocked") })
    }

    @Test
    fun becomingNoisyHoldsSoLaterFocusGainPauses() {
        BtResumeEvents.resetForTests()
        A2dpSpeakerHold.resetForTests()
        every { party.isPartyActive() } returns false

        listener.onPlayWhenReadyChanged(
            false,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
        )
        assertTrue(A2dpSpeakerHold.held)

        listener.onPlayWhenReadyChanged(
            true,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
        )
        verify(exactly = 1) { player.pause() }
    }

    private fun playerListener(service: MediaService): Player.Listener {
        val field = MediaService::class.java.getDeclaredField("playerListener")
        field.isAccessible = true
        return field.get(service) as Player.Listener
    }

    private fun injectField(target: Any, fieldName: String, value: Any?) {
        val field = generateSequence(target::class.java) { it.superclass }
            .mapNotNull { clazz ->
                runCatching { clazz.getDeclaredField(fieldName) }.getOrNull()
            }
            .first()
        field.isAccessible = true
        field.set(target, value)
    }
}
