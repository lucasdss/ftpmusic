package com.lucasdss.ftpmusic.app.playback.loudness

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.playback.LoudnessMode
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import com.lucasdss.ftpmusic.app.playback.ReplayGainUtil
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoudnessQueuePatcherTest {

    @Before
    fun reset() {
        PlayerHolder.rgMultiplier = 1f
        PlayerHolder.userVolume = 1f
        PlayerHolder.loudnessMode = LoudnessMode.TRACK
        PlayerHolder.loudnessCachedOnly = false
        PlayerHolder.loudnessOfflineLufsEnabled = false
        PlayerHolder.isCasting = false
        LoudnessDsp.resetForTests()
    }

    @After
    fun clearHolder() {
        PlayerHolder.player = null
        PlayerHolder.exoPlayer = null
        PlayerHolder.loudnessMode = LoudnessMode.OFF
    }

    @Test
    fun `onServerTagsMerged patches matching Exo item and reapplies`() {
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
        PlayerHolder.exoPlayer = player
        PlayerHolder.player = player

        LoudnessQueuePatcher.onServerTagsMerged(
            listOf(
                TrackEntity(
                    id = "t1",
                    title = "T",
                    rgTrackGain = -6f,
                    rgAlbumGain = -4f,
                    rgTrackPeak = 0.9f,
                    rgAlbumPeak = 0.95f,
                ),
            ),
        )

        verify { player.replaceMediaItem(0, match { true }) }
        assertEquals(
            -6f,
            replaced.captured.mediaMetadata.extras!!.getFloat(ReplayGainUtil.EXTRA_TRACK_GAIN),
            0.001f,
        )
        assertTrue(PlayerHolder.rgMultiplier in 0.49f..0.51f)
        assertTrue(LoudnessDsp.currentRgLinear() in 0.49f..0.51f)
    }

    @Test
    fun `onServerTagsMerged walks the queue once for multiple tagged rows`() {
        fun item(id: String) = MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(MediaMetadata.Builder().setExtras(Bundle()).build())
            .build()
        val items = listOf(item("t1"), item("skip"), item("t2"))
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns 3
        every { player.getMediaItemAt(0) } returns items[0]
        every { player.getMediaItemAt(1) } returns items[1]
        every { player.getMediaItemAt(2) } returns items[2]
        every { player.currentMediaItemIndex } returns 0
        every { player.currentMediaItem } returns items[0]
        every { player.replaceMediaItem(0, match { true }) } answers {
            every { player.currentMediaItem } returns secondArg()
            every { player.getMediaItemAt(0) } returns secondArg()
        }
        PlayerHolder.exoPlayer = player
        PlayerHolder.player = player

        LoudnessQueuePatcher.onServerTagsMerged(
            listOf(
                TrackEntity(id = "t1", title = "A", rgTrackGain = -6f),
                TrackEntity(id = "t2", title = "B", rgTrackGain = -3f),
            ),
        )

        verify(exactly = 1) { player.getMediaItemAt(0) }
        verify(exactly = 1) { player.getMediaItemAt(1) }
        verify(exactly = 1) { player.getMediaItemAt(2) }
        verify(exactly = 1) { player.replaceMediaItem(0, match { true }) }
        verify(exactly = 1) { player.replaceMediaItem(2, match { true }) }
        verify(exactly = 0) { player.replaceMediaItem(1, match { true }) }
    }

    @Test
    fun `empty merge is a no-op`() {
        val player = mockk<Player>(relaxed = true)
        PlayerHolder.exoPlayer = player
        LoudnessQueuePatcher.onServerTagsMerged(emptyList())
        verify(exactly = 0) { player.replaceMediaItem(match { true }, match { true }) }
    }
}
