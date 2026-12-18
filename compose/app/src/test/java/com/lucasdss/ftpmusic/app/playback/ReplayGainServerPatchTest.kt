package com.lucasdss.ftpmusic.app.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReplayGainServerPatchTest {

    @Before
    fun reset() {
        PlayerHolder.rgMultiplier = 1f
        PlayerHolder.userVolume = 1f
        PlayerHolder.loudnessMode = LoudnessMode.TRACK
        PlayerHolder.loudnessCachedOnly = false
        PlayerHolder.loudnessOfflineLufsEnabled = false
        PlayerHolder.isCasting = false
        PlayerHolder.loudnessTargetLufs = LoudnessReference.RG18.lufs
        com.lucasdss.ftpmusic.app.playback.loudness.LoudnessDsp.resetForTests()
    }

    @Test
    fun `refreshServerGainOnPlayer blank id is no-op`() {
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns 1
        ReplayGainUtil.refreshServerGainOnPlayer(player, " ", -3f, -2f, 0.9f, 0.8f)
        verify(exactly = 0) { player.replaceMediaItem(match { true }, match { true }) }
    }

    @Test
    fun `refreshServerGainOnPlayer patches matching id and reapplies`() {
        val extras = Bundle()
        val item = MediaItem.Builder()
            .setMediaId("t1")
            .setMediaMetadata(MediaMetadata.Builder().setExtras(extras).build())
            .build()
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns 1
        every { player.getMediaItemAt(0) } returns item
        every { player.currentMediaItemIndex } returns 0
        every { player.currentMediaItem } returns item

        val replaced = slot<MediaItem>()
        every { player.replaceMediaItem(0, capture(replaced)) } answers {
            every { player.currentMediaItem } returns replaced.captured
            every { player.getMediaItemAt(0) } returns replaced.captured
        }

        ReplayGainUtil.refreshServerGainOnPlayer(
            player = player,
            trackId = "t1",
            trackGain = -6f,
            albumGain = -4f,
            trackPeak = 0.9f,
            albumPeak = 0.95f,
        )
        verify { player.replaceMediaItem(0, match { true }) }
        assertEquals(1f, PlayerHolder.userVolume, 0.001f)
        assertTrue(PlayerHolder.rgMultiplier in 0.49f..0.51f)
        assertEquals(
            -6f,
            replaced.captured.mediaMetadata.extras!!.getFloat(ReplayGainUtil.EXTRA_TRACK_GAIN),
            0.001f,
        )
    }
}
