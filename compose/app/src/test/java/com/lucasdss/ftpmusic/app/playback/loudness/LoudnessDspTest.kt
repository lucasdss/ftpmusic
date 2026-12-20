package com.lucasdss.ftpmusic.app.playback.loudness

import androidx.media3.common.util.UnstableApi
import com.lucasdss.ftpmusic.app.playback.eq.EqualizerController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoudnessDspTest {

    @Before
    fun reset() {
        LoudnessDsp.resetForTests()
        // Limiter arms on EQ enable — isolate from other EQ unit tests.
        EqualizerController.resetForTests(RuntimeEnvironment.getApplication())
    }

    @Test
    fun `setRgLinear pushes gain and arms limiter when above unity`() {
        val gain = LoudnessGainAudioProcessor()
        val limiter = SoftLimiterAudioProcessor()
        LoudnessDsp.attach(gain, limiter)
        LoudnessDsp.setRgLinear(2f)
        assertEquals(2f, gain.currentGainLinear(), 0.001f)
        assertTrue(limiter.isEnabled())
        LoudnessDsp.setRgLinear(1f)
        assertEquals(1f, gain.currentGainLinear(), 0.001f)
        assertFalse(limiter.isEnabled())
    }

    @Test
    fun `attenuation alone does not arm limiter`() {
        val gain = LoudnessGainAudioProcessor()
        val limiter = SoftLimiterAudioProcessor()
        LoudnessDsp.attach(gain, limiter)
        LoudnessDsp.setRgLinear(0.5f)
        assertEquals(0.5f, gain.currentGainLinear(), 0.001f)
        assertFalse(limiter.isEnabled())
    }

    @Test
    fun `flush when gain becomes active without a leveling session`() {
        val gain = LoudnessGainAudioProcessor()
        val limiter = SoftLimiterAudioProcessor()
        LoudnessDsp.attach(gain, limiter)
        var flushes = 0
        LoudnessDsp.requestPipelineFlush = { flushes++ }
        LoudnessDsp.setRgLinear(2f)
        assertEquals(1, flushes)
        LoudnessDsp.setRgLinear(1f)
        assertEquals(1, flushes)
    }

    @Test
    fun `armed leveling does not flush on per-track gain flips`() {
        val gain = LoudnessGainAudioProcessor()
        val limiter = SoftLimiterAudioProcessor()
        LoudnessDsp.attach(gain, limiter)
        var flushes = 0
        LoudnessDsp.requestPipelineFlush = { flushes++ }
        LoudnessDsp.setChainArmed(true)
        assertEquals(1, flushes)
        LoudnessDsp.setRgLinear(2f)
        LoudnessDsp.setRgLinear(0.5f)
        LoudnessDsp.setRgLinear(1f)
        assertEquals(1, flushes)
        assertEquals(1f, gain.currentGainLinear(), 0.001f)
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(
            44_100,
            2,
            androidx.media3.common.C.ENCODING_PCM_16BIT,
        )
        gain.configure(format)
        limiter.configure(format)
        gain.flush()
        limiter.flush()
        assertTrue(gain.isActive)
        assertTrue(limiter.isActive)
        assertFalse(limiter.isEnabled())
    }

    @Test
    fun `attach chain-arms disabled limiter on the local sink`() {
        val gain = LoudnessGainAudioProcessor()
        val limiter = SoftLimiterAudioProcessor()
        LoudnessDsp.attach(gain, limiter)
        LoudnessDsp.setRgLinear(1f)
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(
            44_100,
            2,
            androidx.media3.common.C.ENCODING_PCM_16BIT,
        )
        limiter.configure(format)
        limiter.flush()
        assertFalse(limiter.isEnabled())
        assertTrue(limiter.isActive)
        var flushes = 0
        LoudnessDsp.requestPipelineFlush = { flushes++ }
        EqualizerController.setEnabled(RuntimeEnvironment.getApplication(), true)
        assertTrue(limiter.isEnabled())
        assertTrue(limiter.isActive)
        assertEquals(0, flushes)
        EqualizerController.setEnabled(RuntimeEnvironment.getApplication(), false)
        assertFalse(limiter.isEnabled())
        assertTrue(limiter.isActive)
        assertEquals(0, flushes)
    }

    @Test
    fun `invalid rg linear falls back to unity`() {
        val gain = LoudnessGainAudioProcessor()
        val limiter = SoftLimiterAudioProcessor()
        LoudnessDsp.attach(gain, limiter)
        LoudnessDsp.setRgLinear(Float.NaN)
        assertEquals(1f, LoudnessDsp.currentRgLinear(), 0.001f)
        assertEquals(1f, gain.currentGainLinear(), 0.001f)
        LoudnessDsp.setRgLinear(0f)
        assertEquals(1f, LoudnessDsp.currentRgLinear(), 0.001f)
        LoudnessDsp.setRgLinear(-1f)
        assertEquals(1f, LoudnessDsp.currentRgLinear(), 0.001f)
        assertFalse(limiter.isEnabled())
    }

    @Test
    fun `softLimit passes under threshold and caps overs`() {
        assertEquals(0.5f, SoftLimiterAudioProcessor.softLimit(0.5f), 0.001f)
        val limited = SoftLimiterAudioProcessor.softLimit(1.5f)
        assertTrue(limited in 0.95f..0.99f)
        assertFalse(limited > 0.99f)
    }
}
