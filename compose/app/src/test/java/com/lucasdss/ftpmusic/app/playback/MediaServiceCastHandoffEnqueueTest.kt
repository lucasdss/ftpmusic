package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.Player
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.party.PartyHostCommander
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Cast disconnect TransferCallback seats the receiver window on Exo. The
 * transition warm pass must not enqueue Dual using that window index.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaServiceCastHandoffEnqueueTest {

    private lateinit var service: MediaService
    private lateinit var player: Player
    private lateinit var playbackManager: PlaybackManager
    private lateinit var listener: Player.Listener

    @Before
    fun setUp() {
        player = mockk(relaxed = true)
        every { player.mediaItemCount } returns 11
        every { player.currentMediaItemIndex } returns 10
        every { player.currentMediaItem } returns null
        every { player.isPlaying } returns false
        every { player.playbackState } returns Player.STATE_READY
        playbackManager = mockk(relaxed = true)
        val tracks = (0 until 107).map { Track("t$it", "T$it", duration = 100) }
        val urls = tracks.map { "http://${it.id}" }
        every { playbackManager.buildQueueStateFromDual() } returns (tracks to urls)
        service = MediaService()
        injectField(service, "playbackManager", playbackManager)
        injectField(
            service,
            "partyHostCommander",
            mockk<PartyHostCommander>(relaxed = true).also {
                every { it.isPartyActive() } returns false
            },
        )
        PlayerHolder.player = player
        PlayerHolder.isCasting = false
        listener = playerListener(service)
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        PlayerHolder.player = null
        PlayerHolder.isCasting = false
        service.setCastHandoffFlagsForTest(switching = false, disconnecting = false)
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
    }

    @Test
    fun `handoff transition skips window-index warm enqueue`() {
        service.setCastHandoffFlagsForTest(switching = true, disconnecting = true)

        listener.onMediaItemTransition(
            null,
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
        )

        verify(exactly = 0) {
            playbackManager.enqueuePlayQueue(any(), any(), any(), any())
        }
        val snap = com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.snapshot(
            mockk(relaxed = true),
            offline = false,
            reachable = true,
        )
        assertTrue(snap.contains("enqueue-pass skip src=transition handoff=1 idx=10 count=11"))
    }

    @Test
    fun `local transition still warms Dual after handoff ends`() {
        service.setCastHandoffFlagsForTest(switching = false, disconnecting = false)

        listener.onMediaItemTransition(
            null,
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
        )

        verify(exactly = 1) {
            playbackManager.enqueuePlayQueue(any(), any(), 10, "transition")
        }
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
