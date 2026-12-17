package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.Player
import androidx.media3.session.MediaLibraryService
import com.lucasdss.ftpmusic.app.party.PartyHostCommander
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.spyk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

/**
 * Party live: Now Playing transport CAS-es through [PartyHostCommander].
 * Play, pause, skip, and seek must not touch the player. Volume still sets
 * local gain (C9) and then mirrors with setVolume.
 */
class MediaServicePartyControlTest {

    private lateinit var service: MediaService
    private lateinit var player: Player
    private lateinit var party: PartyHostCommander

    @Before
    fun setUp() {
        player = mockk(relaxed = true)
        every { player.currentPosition } returns 8_000L
        every { player.duration } returns 200_000L
        every { player.isPlaying } returns false
        every { player.playbackState } returns Player.STATE_READY
        every { player.mediaItemCount } returns 3
        party = mockk(relaxed = true)
        every { party.isPartyActive() } returns true
        every { party.sessionIsPlaying() } returns false
        service = spyk(MediaService())
        injectField(service, "partyHostCommander", party)
        // SET_VOLUME applies via ReplayGainUtil on MediaService.exoPlayer.
        injectField(service, "exoPlayer", player)
        PlayerHolder.player = player
        PlayerHolder.exoPlayer = player
        PlayerHolder.isCasting = false
        PlayerHolder.loudnessLevelingEnabled = false
        PlayerHolder.loudnessMode = LoudnessMode.OFF
    }

    @After
    fun tearDown() {
        PlayerHolder.player = null
        PlayerHolder.isCasting = false
        PlayerHolder.exoPlayer = null
        PlayerHolder.loudnessLevelingEnabled = false
        PlayerHolder.loudnessMode = LoudnessMode.OFF
    }

    @Test
    fun partyActive_routesTransportToCommander() {
        // Play icon (not playing) starts, even when the session already says playing.
        every { party.sessionIsPlaying() } returns true
        every { player.isPlaying } returns false

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify(exactly = 1) { party.play() }
        verify(exactly = 0) { party.pause(any()) }
        assertPlayerTransportUntouched()

        clearMocks(party, player, answers = false, recordedCalls = true, verificationMarks = true)
        every { party.isPartyActive() } returns true
        every { party.sessionIsPlaying() } returns false
        every { player.isPlaying } returns true
        every { player.currentPosition } returns 8_000L
        every { player.duration } returns 200_000L

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify(exactly = 1) { party.pause(8_000L) }
        verify(exactly = 0) { party.play() }
        assertPlayerTransportUntouched()

        clearMocks(party, player, answers = false, recordedCalls = true, verificationMarks = true)
        every { party.isPartyActive() } returns true
        service.handlePlaybackControl(PlaybackControl.SKIP_NEXT)
        verify(exactly = 1) { party.skip() }
        assertPlayerTransportUntouched()

        clearMocks(party, player, answers = false, recordedCalls = true, verificationMarks = true)
        every { party.isPartyActive() } returns true
        service.handlePlaybackControl(PlaybackControl.SKIP_PREV)
        verify(exactly = 1) { party.previous() }
        assertPlayerTransportUntouched()

        clearMocks(party, player, answers = false, recordedCalls = true, verificationMarks = true)
        every { party.isPartyActive() } returns true
        every { player.duration } returns 200_000L
        service.handlePlaybackControl(PlaybackControl.SEEK_TO(0.5f))
        verify(exactly = 1) { party.seek(100_000L) }
        assertPlayerTransportUntouched()

        clearMocks(party, player, answers = false, recordedCalls = true, verificationMarks = true)
        every { party.isPartyActive() } returns true
        PlayerHolder.isCasting = false
        service.handlePlaybackControl(PlaybackControl.SET_VOLUME(0.4f))
        verify(exactly = 1) { party.setVolume(0.4f) }
        verify { player.volume = 0.4f }
        assertPlayerTransportUntouched()
    }

    @Test
    fun partyPlayPause_localFollowsSpeaker_notSession() {
        every { party.sessionIsPlaying() } returns true
        every { player.isPlaying } returns true
        every { player.playWhenReady } returns true

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify(exactly = 1) { party.pause(8_000L) }
        verify(exactly = 0) { party.play() }
        assertPlayerTransportUntouched()

        clearMocks(party, player, answers = false, recordedCalls = true, verificationMarks = true)
        every { party.isPartyActive() } returns true
        every { party.sessionIsPlaying() } returns false
        every { player.isPlaying } returns false
        every { player.playWhenReady } returns false
        every { player.currentPosition } returns 8_000L

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify(exactly = 1) { party.play() }
        verify(exactly = 0) { party.pause(any()) }
        assertPlayerTransportUntouched()
    }

    @Test
    fun partyPlayPause_bufferingOrIdleWithPlayWhenReady_stillPlays() {
        // Icon is Play until isPlaying. playWhenReady left true by stop() must not pause.
        every { party.sessionIsPlaying() } returns true
        every { player.isPlaying } returns false
        every { player.playWhenReady } returns true
        every { player.playbackState } returns Player.STATE_BUFFERING

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify(exactly = 1) { party.play() }
        verify(exactly = 0) { party.pause(any()) }
        assertPlayerTransportUntouched()

        clearMocks(party, player, answers = false, recordedCalls = true, verificationMarks = true)
        every { party.isPartyActive() } returns true
        every { party.sessionIsPlaying() } returns true
        every { player.isPlaying } returns false
        every { player.playWhenReady } returns true
        every { player.playbackState } returns Player.STATE_IDLE

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify(exactly = 1) { party.play() }
        verify(exactly = 0) { party.pause(any()) }
        assertPlayerTransportUntouched()
    }

    @Test
    fun partyPlayPause_castKeepsSessionFirst() {
        PlayerHolder.isCasting = true
        every { party.sessionIsPlaying() } returns true
        every { player.isPlaying } returns false

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify(exactly = 1) { party.pause(8_000L) }
        verify(exactly = 0) { party.play() }
        assertPlayerTransportUntouched()

        clearMocks(party, player, answers = false, recordedCalls = true, verificationMarks = true)
        every { party.isPartyActive() } returns true
        every { party.sessionIsPlaying() } returns false
        every { player.isPlaying } returns true
        every { player.currentPosition } returns 8_000L

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify(exactly = 1) { party.play() }
        verify(exactly = 0) { party.pause(any()) }
        assertPlayerTransportUntouched()

        clearMocks(party, player, answers = false, recordedCalls = true, verificationMarks = true)
        every { party.isPartyActive() } returns true
        every { party.sessionIsPlaying() } returns null
        every { player.isPlaying } returns true
        every { player.currentPosition } returns 8_000L

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify(exactly = 1) { party.pause(8_000L) }
        verify(exactly = 0) { party.play() }
        assertPlayerTransportUntouched()
    }

    @Test
    fun onPartyExternalPause_noisyCasPauses_userRequestDoesNot() {
        service.onPartyExternalPause(
            playWhenReady = false,
            reason = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
        )
        verify(exactly = 1) { party.pause(8_000L) }

        clearMocks(party, answers = false, recordedCalls = true, verificationMarks = true)
        every { party.isPartyActive() } returns true
        service.onPartyExternalPause(
            playWhenReady = false,
            reason = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
        )
        verify(exactly = 1) { party.pause(8_000L) }

        clearMocks(party, answers = false, recordedCalls = true, verificationMarks = true)
        every { party.isPartyActive() } returns true
        service.onPartyExternalPause(
            playWhenReady = true,
            reason = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
        )
        service.onPartyExternalPause(
            playWhenReady = false,
            reason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
        )
        verify(exactly = 0) { party.pause(any()) }
    }

    @Test
    fun partyPlayPause_nullSessionPlaying_followsPlayer() {
        every { party.sessionIsPlaying() } returns null
        every { player.isPlaying } returns true

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify(exactly = 1) { party.pause(8_000L) }
        verify(exactly = 0) { party.play() }
        assertPlayerTransportUntouched()

        clearMocks(party, player, answers = false, recordedCalls = true, verificationMarks = true)
        every { party.isPartyActive() } returns true
        every { party.sessionIsPlaying() } returns null
        every { player.isPlaying } returns false

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify(exactly = 1) { party.play() }
        verify(exactly = 0) { party.pause(any()) }
        assertPlayerTransportUntouched()
    }

    @Test
    fun partySeek_nonPositiveDuration_doesNotCas() {
        every { player.duration } returns 0L
        service.handlePlaybackControl(PlaybackControl.SEEK_TO(0.5f))
        verify(exactly = 0) { party.seek(any()) }
        assertPlayerTransportUntouched()

        clearMocks(party, player, answers = false, recordedCalls = true, verificationMarks = true)
        every { party.isPartyActive() } returns true
        every { player.duration } returns -1L
        service.handlePlaybackControl(PlaybackControl.SEEK_TO(0.5f))
        verify(exactly = 0) { party.seek(any()) }
        assertPlayerTransportUntouched()
    }

    @Test
    fun seatSessionPlayer_partySeekCasSkipsDelegate() {
        val session = mockk<MediaLibraryService.MediaLibrarySession>(relaxed = true)
        val seated = slot<Player>()
        every { session.setPlayer(capture(seated)) } returns Unit
        injectField(service, "mediaSession", session)
        every { player.duration } returns 180_000L
        every { player.currentMediaItemIndex } returns 1

        service.seatSessionPlayer(player)

        seated.captured.seekTo(42_000L)
        verify(exactly = 1) { party.seek(42_000L) }
        verify(exactly = 0) { player.seekTo(any<Long>()) }
        verify(exactly = 0) { player.seekTo(any<Int>(), any<Long>()) }
        assertSame(player, (seated.captured as PartySessionTransportPlayer).delegate)
        assertEquals(player, service.unwrapSessionPlayer(seated.captured))
    }

    private fun assertPlayerTransportUntouched() {
        verify(exactly = 0) { player.play() }
        verify(exactly = 0) { player.pause() }
        verify(exactly = 0) { player.seekTo(any<Long>()) }
        verify(exactly = 0) { player.seekTo(any<Int>(), any<Long>()) }
        verify(exactly = 0) { player.seekToNextMediaItem() }
        verify(exactly = 0) { player.seekToPreviousMediaItem() }
        verify(exactly = 0) { player.seekToNext() }
        verify(exactly = 0) { player.seekToPrevious() }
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
