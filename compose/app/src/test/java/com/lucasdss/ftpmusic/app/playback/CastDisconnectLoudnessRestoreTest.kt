package com.lucasdss.ftpmusic.app.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.playback.loudness.LoudnessDsp
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CastDisconnectLoudnessRestoreTest {

    @Before
    fun reset() {
        PlayerHolder.isCasting = false
        PlayerHolder.userVolume = 0.4f
        PlayerHolder.loudnessMode = LoudnessMode.TRACK
        PlayerHolder.loudnessCachedOnly = false
        PlayerHolder.loudnessOfflineLufsEnabled = false
        PlayerHolder.loudnessTargetLufs = LoudnessReference.RG18.lufs
        PlayerHolder.rgMultiplier = 1f
        LoudnessDsp.resetForTests()
    }

    @After
    fun clear() {
        PlayerHolder.loudnessMode = LoudnessMode.OFF
        PlayerHolder.userVolume = 1f
        PlayerHolder.rgMultiplier = 1f
        LoudnessDsp.resetForTests()
    }

    @Test
    fun `applySwitchToLocalRestore reapplies tagged ReplayGain after Cast`() {
        val extras = Bundle().apply { putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, -6f) }
        val item = MediaItem.Builder()
            .setMediaId("a")
            .setMediaMetadata(MediaMetadata.Builder().setExtras(extras).build())
            .build()
        val exo = mockk<Player>(relaxed = true)
        every { exo.mediaItemCount } returns 2
        every { exo.currentMediaItem } returns item
        val saved = SavedQueueState(
            tracks = listOf(Track("a", "A", duration = 100), Track("b", "B", duration = 100)),
            urls = listOf("http://a", "http://b"),
            currentIndex = 1,
            positionMs = 9_000L,
            isAutoplayFlags = listOf(false, true),
        )
        val service = MediaService()
        service.applySwitchToLocalRestore(exo, saved)
        verify { exo.volume = 0.4f }
        assertTrue(PlayerHolder.rgMultiplier in 0.49f..0.51f)
        assertTrue(LoudnessDsp.currentRgLinear() in 0.49f..0.51f)
        assertEquals(0.4f, PlayerHolder.userVolume, 0.001f)
    }

    @Test
    fun `switchToLocalPlayback reapplies ReplayGain when Room restore throws`() {
        val extras = Bundle().apply { putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, -6f) }
        val item = MediaItem.Builder()
            .setMediaId("a")
            .setMediaMetadata(MediaMetadata.Builder().setExtras(extras).build())
            .build()
        val exo = mockk<Player>(relaxed = true)
        every { exo.mediaItemCount } returns 1
        every { exo.currentMediaItem } returns item
        val persistence = mockk<QueuePersistenceManager>(relaxed = true)
        coEvery { persistence.restore() } throws IllegalStateException("restore boom")
        val service = MediaService()
        injectField(service, "exoPlayer", exo)
        injectField(service, "playbackProvider", mockk<MediaSessionPlaybackProvider>(relaxed = true))
        injectField(service, "persistenceManager", persistence)
        PlayerHolder.rgMultiplier = 1f
        LoudnessDsp.resetForTests()

        val method = MediaService::class.java.getDeclaredMethod("switchToLocalPlayback")
        method.isAccessible = true
        method.invoke(service)

        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline &&
            PlayerHolder.rgMultiplier !in 0.49f..0.51f
        ) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        verify { exo.volume = 0.4f }
        assertTrue(
            "rgMultiplier=${PlayerHolder.rgMultiplier}",
            PlayerHolder.rgMultiplier in 0.49f..0.51f,
        )
        assertTrue(LoudnessDsp.currentRgLinear() in 0.49f..0.51f)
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
