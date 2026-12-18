package com.lucasdss.ftpmusic.app.playback.loudness

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoudnessGainAudioProcessorTest {

    private fun pcm16() = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)

    @Test
    fun `unity gain is inactive after configure`() {
        val p = LoudnessGainAudioProcessor()
        p.setGainLinear(1f)
        p.configure(pcm16())
        p.flush()
        assertFalse(p.isActive)
    }

    @Test
    fun `boost gain is active after configure`() {
        val p = LoudnessGainAudioProcessor()
        p.setGainLinear(2f)
        p.configure(pcm16())
        p.flush()
        assertTrue(p.isActive)
    }

    @Test
    fun `EMPTY_BUFFER queueInput does not throw when inactive`() {
        val p = LoudnessGainAudioProcessor()
        p.setGainLinear(1f)
        p.configure(pcm16())
        p.flush()
        p.reset()
        p.configure(pcm16())
        p.flush()
        p.queueInput(AudioProcessor.EMPTY_BUFFER)
        while (p.getOutput().hasRemaining()) {
            // drain
        }
    }

    @Test
    fun `boost soft-limits instead of hard brick-wall only`() {
        val p = LoudnessGainAudioProcessor()
        p.setGainLinear(4f)
        p.configure(pcm16())
        p.flush()
        // Full-scale sample * 4 would hard-clip; softLimit should keep under ceiling.
        val input = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder())
        input.putShort(Short.MAX_VALUE)
        input.putShort(Short.MAX_VALUE)
        input.flip()
        p.queueInput(input)
        val out = p.getOutput()
        assertTrue(out.hasRemaining())
        val s0 = out.short
        // Soft ceiling ~0.99 * Short.MAX_VALUE
        assertTrue(s0 < Short.MAX_VALUE)
        assertTrue(s0 > (Short.MAX_VALUE * 0.9f).toInt())
    }
}
