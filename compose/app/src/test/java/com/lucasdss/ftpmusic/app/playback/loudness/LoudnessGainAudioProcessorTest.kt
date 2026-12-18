package com.lucasdss.ftpmusic.app.playback.loudness

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoudnessGainAudioProcessorTest {

    private fun pcm16() = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)

    private fun stereo(left: Short, right: Short = left): ByteBuffer {
        val input = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder())
        input.putShort(left)
        input.putShort(right)
        input.flip()
        return input
    }

    private fun firstSample(processor: AudioProcessor): Short {
        val out = processor.output
        assertTrue(out.hasRemaining())
        return out.short
    }

    @Test
    fun `float pcm configure throws UnhandledAudioFormatException`() {
        val p = LoudnessGainAudioProcessor()
        try {
            p.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_FLOAT))
            throw AssertionError("float PCM must be rejected")
        } catch (_: AudioProcessor.UnhandledAudioFormatException) {
            // expected: sink forces PCM16 and this processor rejects float
        }
    }

    @Test
    fun `unity gain is inactive after configure`() {
        val p = LoudnessGainAudioProcessor()
        p.setGainLinear(1f)
        p.configure(pcm16())
        p.flush()
        assertFalse(p.isActive)
    }

    @Test
    fun `armed unity gain stays active after configure`() {
        val p = LoudnessGainAudioProcessor()
        p.setChainArmed(true)
        p.setGainLinear(1f)
        p.configure(pcm16())
        p.flush()
        assertTrue(p.isActive)
    }

    @Test
    fun `armed unity gain copies pcm unchanged`() {
        val p = LoudnessGainAudioProcessor()
        p.setChainArmed(true)
        p.setGainLinear(1f)
        p.configure(pcm16())
        p.flush()
        p.queueInput(stereo(10_000, -8_000))
        val out = p.output
        assertEquals(10_000, out.short.toInt())
        assertEquals(-8_000, out.short.toInt())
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
        while (p.output.hasRemaining()) {
            // drain
        }
    }

    @Test
    fun `EMPTY_BUFFER queueInput does not throw when boost is active`() {
        val p = LoudnessGainAudioProcessor()
        p.setGainLinear(2f)
        p.configure(pcm16())
        p.flush()
        p.reset()
        p.configure(pcm16())
        p.flush()
        assertTrue(p.isActive)
        p.queueInput(AudioProcessor.EMPTY_BUFFER)
        while (p.output.hasRemaining()) {
            // drain
        }
    }

    @Test
    fun `attenuation halves mid-level samples`() {
        val p = LoudnessGainAudioProcessor()
        p.setGainLinear(0.5f)
        p.configure(pcm16())
        p.flush()
        assertTrue(p.isActive)
        p.queueInput(stereo(10_000, -8_000))
        val out = p.output
        val left = out.short.toInt()
        val right = out.short.toInt()
        assertTrue("left=$left", abs(left - 5_000) <= 2)
        assertTrue("right=$right", abs(right + 4_000) <= 2)
    }

    @Test
    fun `boost doubles mid-level samples under the limiter knee`() {
        val p = LoudnessGainAudioProcessor()
        p.setGainLinear(2f)
        p.configure(pcm16())
        p.flush()
        // 0.25 FS * 2 = 0.50 FS, below SoftLimiter threshold if it were applied.
        p.queueInput(stereo(8_192))
        val out = firstSample(p).toInt()
        assertTrue("boosted=$out", abs(out - 16_384) <= 2)
    }

    @Test
    fun `non-finite or non-positive gain falls back to unity`() {
        val p = LoudnessGainAudioProcessor()
        p.setGainLinear(Float.NaN)
        assertEquals(1f, p.currentGainLinear(), 0.0001f)
        p.setGainLinear(0f)
        assertEquals(1f, p.currentGainLinear(), 0.0001f)
        p.setGainLinear(-2f)
        assertEquals(1f, p.currentGainLinear(), 0.0001f)
    }

    @Test
    fun `gain then limiter applies the musical knee only once`() {
        val gain = LoudnessGainAudioProcessor()
        val limiter = SoftLimiterAudioProcessor()
        gain.setGainLinear(4f)
        limiter.setEnabled(true)
        gain.configure(pcm16())
        limiter.configure(pcm16())
        gain.flush()
        limiter.flush()

        gain.queueInput(stereo(Short.MAX_VALUE))
        val afterGain = gain.output
        limiter.queueInput(afterGain)
        val limited = firstSample(limiter).toInt()
        val once = (SoftLimiterAudioProcessor.softLimit(1f) * Short.MAX_VALUE).toInt()
        val twice = (
            SoftLimiterAudioProcessor.softLimit(SoftLimiterAudioProcessor.softLimit(1f)) *
                Short.MAX_VALUE
            ).toInt()
        assertTrue("limited=$limited once=$once", abs(limited - once) <= 3)
        assertTrue(
            "double-limit would land near $twice, got $limited",
            abs(limited - twice) > 20,
        )
        assertTrue(limited < Short.MAX_VALUE)
        assertTrue(limited > (Short.MAX_VALUE * 0.9f).toInt())
    }
}
