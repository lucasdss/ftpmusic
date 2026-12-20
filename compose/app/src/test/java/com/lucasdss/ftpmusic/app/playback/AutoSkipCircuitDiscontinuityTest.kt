package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.Player
import com.lucasdss.ftpmusic.app.party.PartyHostCommander
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Auto-skip used to clear [PlayerHolder.playbackErrorAutoSkipInFlight] in
 * onMediaItemTransition, so the following SEEK_ADJUSTMENT reset the circuit as
 * a false "user-seek". Flag must survive transition; SEEK/ADJUSTMENT must not
 * wipe consecutive errors.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutoSkipCircuitDiscontinuityTest {

    private lateinit var service: MediaService
    private lateinit var player: Player
    private lateinit var listener: Player.Listener

    @Before
    fun setUp() {
        player = mockk(relaxed = true)
        // Skip enqueue / Dual path in onMediaItemTransition
        every { player.mediaItemCount } returns 0
        every { player.currentMediaItemIndex } returns 0
        every { player.currentMediaItem } returns null
        every { player.isPlaying } returns false
        every { player.playbackState } returns Player.STATE_BUFFERING
        every { player.isCommandAvailable(any()) } returns false
        service = MediaService()
        injectField(service, "playbackManager", mockk<PlaybackManager>(relaxed = true))
        injectField(
            service,
            "partyHostCommander",
            mockk<PartyHostCommander>(relaxed = true).also {
                every { it.isPartyActive() } returns false
            },
        )
        PlayerHolder.player = player
        PlayerHolder.isCasting = false
        PlayerHolder.playbackErrorAutoSkipInFlight = false
        PlayerHolder.pipelineFlushSeekInFlight = false
        PlayerHolder.dismissPlaybackError()
        listener = playerListener(service)
        seedCircuit(consecutive = 2)
    }

    @After
    fun tearDown() {
        PlayerHolder.player = null
        PlayerHolder.isCasting = false
        PlayerHolder.playbackErrorAutoSkipInFlight = false
        PlayerHolder.pipelineFlushSeekInFlight = false
        PlayerHolder.dismissPlaybackError()
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
    }

    @Test
    fun `auto-skip transition then SEEK and ADJUSTMENT preserve circuit`() {
        PlayerHolder.playbackErrorAutoSkipInFlight = true

        listener.onMediaItemTransition(
            null,
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
        )
        assertTrue(
            "Flag must survive transition so discontinuity guard still works",
            PlayerHolder.playbackErrorAutoSkipInFlight,
        )
        assertEquals(2, circuitConsecutive())

        val pos = mockk<Player.PositionInfo>(relaxed = true)
        listener.onPositionDiscontinuity(
            pos,
            pos,
            Player.DISCONTINUITY_REASON_SEEK,
        )
        assertEquals(2, circuitConsecutive())
        assertFalse(PlayerHolder.playbackErrorAutoSkipInFlight)

        // Second discontinuity must not treat cleared flag as a user seek.
        listener.onPositionDiscontinuity(
            pos,
            pos,
            Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT,
        )
        assertEquals(2, circuitConsecutive())
    }

    @Test
    fun `user SEEK without auto-skip flag clears circuit`() {
        PlayerHolder.playbackErrorAutoSkipInFlight = false
        val pos = mockk<Player.PositionInfo>(relaxed = true)
        listener.onPositionDiscontinuity(
            pos,
            pos,
            Player.DISCONTINUITY_REASON_SEEK,
        )
        assertEquals(0, circuitConsecutive())
    }

    /**
     * Restore-cascade pattern from Share diagnostics: every SKIP_NEXT emitted
     * SEEK then SEEK_ADJUSTMENT and logged circuit clear src=user-seek. After
     * N skips the consecutive counter must still grow if errors are recorded
     * between discontinuities — at minimum discontinuities alone must not wipe it.
     */
    @Test
    fun `repeated auto-skip SEEK ADJUSTMENT pairs never wipe circuit`() {
        val pos = mockk<Player.PositionInfo>(relaxed = true)
        repeat(8) {
            PlayerHolder.playbackErrorAutoSkipInFlight = true
            listener.onMediaItemTransition(
                null,
                Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
            )
            assertTrue(PlayerHolder.playbackErrorAutoSkipInFlight)
            listener.onPositionDiscontinuity(
                pos,
                pos,
                Player.DISCONTINUITY_REASON_SEEK,
            )
            listener.onPositionDiscontinuity(
                pos,
                pos,
                Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT,
            )
            assertEquals(
                "circuit must survive auto-skip discontinuity pair #$it",
                2,
                circuitConsecutive(),
            )
        }
    }

    @Test
    fun `pipelineFlushSeekInFlight SEEK does not reset circuit and logs flush intent`() {
        PlayerHolder.pipelineFlushSeekInFlight = true
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
        val pos = mockk<Player.PositionInfo>(relaxed = true)
        listener.onPositionDiscontinuity(
            pos,
            pos,
            Player.DISCONTINUITY_REASON_SEEK,
        )
        assertEquals(2, circuitConsecutive())
        assertFalse(PlayerHolder.pipelineFlushSeekInFlight)
        listener.onPositionDiscontinuity(
            pos,
            pos,
            Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT,
        )
        assertEquals(2, circuitConsecutive())
        val snap = com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.snapshot(
            mockk(relaxed = true),
            offline = false,
            reachable = true,
        )
        assertTrue(snap.contains("intent=PIPELINE_FLUSH"))
    }

    @Test
    fun `SEEK_ADJUSTMENT alone with auto-skip flag does not clear circuit`() {
        PlayerHolder.playbackErrorAutoSkipInFlight = true
        val pos = mockk<Player.PositionInfo>(relaxed = true)
        listener.onPositionDiscontinuity(
            pos,
            pos,
            Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT,
        )
        assertEquals(2, circuitConsecutive())
        assertFalse(PlayerHolder.playbackErrorAutoSkipInFlight)
    }

    private fun seedCircuit(consecutive: Int) {
        val field = MediaService::class.java.getDeclaredField("sourceErrorCircuit")
        field.isAccessible = true
        field.set(
            service,
            SourceErrorCircuitState(consecutiveErrors = consecutive, windowStartMs = 1L),
        )
    }

    private fun circuitConsecutive(): Int {
        val field = MediaService::class.java.getDeclaredField("sourceErrorCircuit")
        field.isAccessible = true
        return (field.get(service) as SourceErrorCircuitState).consecutiveErrors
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
