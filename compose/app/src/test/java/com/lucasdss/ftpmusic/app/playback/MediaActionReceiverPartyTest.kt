package com.lucasdss.ftpmusic.app.playback

import android.app.Application
import android.content.Intent
import androidx.media3.common.Player
import com.lucasdss.ftpmusic.app.party.PartyTransportBridge
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MediaActionReceiverPartyTest {

    private lateinit var receiver: MediaActionReceiver
    private lateinit var player: Player
    private val seen = mutableListOf<PartyTransportBridge.Op>()

    @Before
    fun setUp() {
        receiver = MediaActionReceiver()
        player = mockk(relaxed = true)
        every { player.isPlaying } returns true
        PlayerHolder.player = player
        seen.clear()
        PartyTransportBridge.handler = null
    }

    @After
    fun tearDown() {
        PartyTransportBridge.handler = null
        PlayerHolder.player = null
    }

    @Test
    fun bridgeConsumesTransport() {
        PartyTransportBridge.handler = PartyTransportBridge.Handler { seen += it }

        dispatch(Player.COMMAND_PLAY_PAUSE)
        dispatch(Player.COMMAND_SEEK_TO_NEXT)
        dispatch(Player.COMMAND_SEEK_TO_PREVIOUS)

        assertEquals(
            listOf(
                PartyTransportBridge.Op.PLAY_PAUSE,
                PartyTransportBridge.Op.SKIP_NEXT,
                PartyTransportBridge.Op.SKIP_PREV,
            ),
            seen,
        )
        verify(exactly = 0) { player.play() }
        verify(exactly = 0) { player.pause() }
        verify(exactly = 0) { player.seekToNextMediaItem() }
        verify(exactly = 0) { player.seekToPreviousMediaItem() }
        verify(exactly = 0) { player.seekTo(any<Long>()) }
    }

    @Test
    fun handlerNull_fallsThroughToPlayer() {
        PartyTransportBridge.handler = null
        every { player.isPlaying } returns false

        dispatch(Player.COMMAND_PLAY_PAUSE)

        assertEquals(emptyList<PartyTransportBridge.Op>(), seen)
        verify(exactly = 1) { player.play() }
        verify(exactly = 0) { player.pause() }
    }

    private fun dispatch(command: Int) {
        val intent = Intent(MediaActionReceiver.ACTION).apply {
            putExtra(MediaActionReceiver.EXTRA_COMMAND, command.toLong())
        }
        receiver.onReceive(RuntimeEnvironment.getApplication(), intent)
    }
}
