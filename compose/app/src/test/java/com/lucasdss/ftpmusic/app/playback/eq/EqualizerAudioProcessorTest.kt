package com.lucasdss.ftpmusic.app.playback.eq

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EqualizerAudioProcessorTest {

    private fun pcm16Format(sampleRate: Int = 44_100, channelCount: Int = 2): AudioProcessor.AudioFormat =
        AudioProcessor.AudioFormat(sampleRate, channelCount, C.ENCODING_PCM_16BIT)

    private fun configuredDisabled(): EqualizerAudioProcessor {
        val p = EqualizerAudioProcessor()
        p.setEnabled(false)
        p.configure(pcm16Format())
        p.flush()
        return p
    }

    @Test
    fun `disabled isActive stays true after configure`() {
        val p = configuredDisabled()
        assertTrue(p.isActive)
    }

    @Test
    fun `disabled PCM copies unchanged`() {
        val p = configuredDisabled()
        val input = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        input.putShort(1234)
        input.putShort((-4321).toShort())
        input.flip()
        p.queueInput(input)
        val out = p.getOutput()
        assertEquals(1234, out.short.toInt())
        assertEquals(-4321, out.short.toInt())
    }

    @Test
    fun `enabled isActive is true after configure`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(true)
        p.configure(pcm16Format())
        p.flush()
        assertTrue(p.isActive)
    }

    @Test
    fun `disabled EMPTY_BUFFER queueInput does not throw`() {
        val p = configuredDisabled()
        // Mimic post-reset poll: EMPTY_BUFFER is both input and backing output.
        p.reset()
        p.configure(pcm16Format())
        p.flush()
        p.setEnabled(false)
        p.queueInput(AudioProcessor.EMPTY_BUFFER)
        // Drain any output without asserting content — must not throw.
        while (p.getOutput().hasRemaining()) {
            // consume
        }
    }

    /**
     * Diagnostics 2026-12-17 cold start: restoreSeat → prepare → 1004 within ~500ms
     * with span=PLAYABLE. Media3 resets processors then polls EMPTY_BUFFER before PCM.
     * Old disabled pass-through did replaceOutputBuffer(0).put(EMPTY) → self-put crash.
     */
    @Test
    fun `restore prepare cycle disabled stays active and tolerates empty poll`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(false)
        p.configure(pcm16Format())
        p.flush()
        assertTrue(p.isActive)

        // ExoPlayer.prepare / track advance resets the processor chain.
        p.reset()
        p.configure(pcm16Format())
        p.flush()
        assertTrue(
            "EQ off must stay chain-armed after prepare/reset so mid-song enable is live",
            p.isActive,
        )

        // Sink polls EMPTY_BUFFER on this live path; self-put must not throw.
        repeat(3) {
            p.queueInput(AudioProcessor.EMPTY_BUFFER)
            p.getOutput()
        }
    }

    @Test
    fun `disabled zero-remaining buffer does not throw`() {
        val p = configuredDisabled()
        val empty = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
        p.queueInput(empty)
    }

    @Test
    fun `enabled EMPTY_BUFFER queueInput does not throw`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(true)
        p.configure(pcm16Format())
        p.flush()
        p.reset()
        p.configure(pcm16Format())
        p.flush()
        p.setEnabled(true)
        p.queueInput(AudioProcessor.EMPTY_BUFFER)
    }

    @Test
    fun `toggling enabled off after reset keeps isActive true`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(true)
        p.configure(pcm16Format())
        p.flush()
        assertTrue(p.isActive)
        p.setEnabled(false)
        assertTrue(p.isActive)
        p.reset()
        p.configure(pcm16Format())
        p.flush()
        assertTrue(p.isActive)
        p.queueInput(AudioProcessor.EMPTY_BUFFER)
    }

    @Test
    fun `enabled processes pcm without throw`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(true)
        p.applyProfile(0f, FloatArray(EqualizerAudioProcessor.BAND_COUNT) { 0f })
        p.configure(pcm16Format())
        p.flush()
        val samples = 8 // 4 stereo frames
        val input = ByteBuffer.allocateDirect(samples * 2).order(ByteOrder.nativeOrder())
        repeat(samples) { input.putShort(1000) }
        input.flip()
        p.queueInput(input)
        val out = p.getOutput()
        assertTrue(out.remaining() > 0)
    }

    @Test
    fun `float pcm configure throws UnhandledAudioFormatException`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(true)
        var thrown = false
        try {
            p.configure(
                AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_FLOAT),
            )
        } catch (_: AudioProcessor.UnhandledAudioFormatException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun `non-flat profile processes pcm without throw`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(true)
        val bands = FloatArray(EqualizerAudioProcessor.BAND_COUNT) { i ->
            if (i == 0) 6f else 0f
        }
        p.applyProfile(preampDb = 1f, bandsDb = bands)
        p.configure(pcm16Format())
        p.flush()
        val samples = 8
        val input = ByteBuffer.allocateDirect(samples * 2).order(ByteOrder.nativeOrder())
        repeat(samples) { input.putShort(2000) }
        input.flip()
        p.queueInput(input)
        assertTrue(p.getOutput().remaining() > 0)
    }

    @Test
    fun `GEQ 1 kHz plus 12 dB raises settled sine peak`() {
        fun settledPeak(bands: FloatArray): Int {
            val p = EqualizerAudioProcessor()
            p.setEnabled(true)
            p.applyProfile(preampDb = 0f, bandsDb = bands)
            p.configure(pcm16Format())
            p.flush()
            val frames = 2048
            val input = ByteBuffer.allocateDirect(frames * 2 * 2).order(ByteOrder.nativeOrder())
            for (i in 0 until frames) {
                val s = (4000.0 * kotlin.math.sin(2.0 * Math.PI * 1000.0 * i / 44100.0)).toInt().toShort()
                input.putShort(s)
                input.putShort(s)
            }
            input.flip()
            p.queueInput(input)
            val out = p.getOutput()
            var peak = 0
            var index = 0
            while (out.remaining() >= 2) {
                val sample = kotlin.math.abs(out.short.toInt())
                // Skip the first 256 frames so the biquad can settle.
                if (index >= 256 * 2 && sample > peak) peak = sample
                index++
            }
            return peak
        }
        val flat = settledPeak(FloatArray(EqualizerAudioProcessor.BAND_COUNT))
        val boostedBands = FloatArray(EqualizerAudioProcessor.BAND_COUNT) { i ->
            if (EqualizerAudioProcessor.BAND_HZ[i] == 1000f) 12f else 0f
        }
        val boosted = settledPeak(boostedBands)
        assertTrue("flat sine peak=$flat", flat in 3500..4500)
        assertTrue("GEQ +12 dB peak=$boosted flat=$flat", boosted > flat + 1500)
        assertTrue("GEQ peak stayed finite $boosted", boosted < 16_000)
    }

    @Test
    fun `PEQ mode processes pcm and changes boosted samples`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(true)
        p.setMode(EqualizerAudioProcessor.Mode.PEQ)
        p.applyParametric(
            preampDb = 0f,
            bands = listOf(ParametricBand(freqHz = 1000f, gainDb = 12f, q = 1.4f)),
        )
        p.configure(pcm16Format())
        p.flush()
        val frames = 64
        val input = ByteBuffer.allocateDirect(frames * 2 * 2).order(ByteOrder.nativeOrder())
        repeat(frames * 2) { input.putShort(4000) }
        input.flip()
        p.queueInput(input)
        val out = p.getOutput()
        assertTrue(out.remaining() > 0)
        var changed = false
        while (out.remaining() >= 2) {
            if (out.short.toInt() != 4000) changed = true
        }
        assertTrue("PEQ boost should alter PCM samples", changed)
    }

    @Test
    fun `flat preamp plus 6 dB doubles settled DC`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(true)
        p.applyProfile(6f, FloatArray(EqualizerAudioProcessor.BAND_COUNT))
        p.configure(pcm16Format())
        p.flush()
        val frames = 32
        val input = ByteBuffer.allocateDirect(frames * 2 * 2).order(ByteOrder.nativeOrder())
        repeat(frames * 2) { input.putShort(2000) }
        input.flip()
        p.queueInput(input)
        val out = p.getOutput()
        var last = 0
        while (out.remaining() >= 2) {
            last = out.short.toInt()
        }
        val expected = (2000.0 * Math.pow(10.0, 6.0 / 20.0)).toInt()
        assertTrue("last=$last expected~$expected", kotlin.math.abs(last - expected) <= 8)
    }

    @Test
    fun `GEQ band above Nyquist stays bounded at 22050 Hz`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(true)
        val bands = FloatArray(EqualizerAudioProcessor.BAND_COUNT) { i ->
            if (i == EqualizerAudioProcessor.BAND_COUNT - 1) 12f else 0f
        }
        p.applyProfile(0f, bands)
        p.configure(pcm16Format(sampleRate = 22_050))
        p.flush()
        val frames = 256
        val input = ByteBuffer.allocateDirect(frames * 2 * 2).order(ByteOrder.nativeOrder())
        repeat(frames * 2) { input.putShort(4000) }
        input.flip()
        p.queueInput(input)
        val out = p.getOutput()
        assertTrue(out.remaining() > 0)
        var peak = 0
        while (out.remaining() >= 2) {
            val s = kotlin.math.abs(out.short.toInt())
            if (s > peak) peak = s
        }
        // DC through a stable unused/above-Nyquist band should stay near the
        // 4000 input. An unstable biquad slams into the PCM16 rails.
        assertTrue("Nyquist-unstable peak=$peak", peak in 1..12_000)
    }

    @Test
    fun `PEQ band above Nyquist stays bounded at 22050 Hz`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(true)
        p.setMode(EqualizerAudioProcessor.Mode.PEQ)
        p.applyParametric(
            preampDb = 0f,
            bands = listOf(ParametricBand(freqHz = 16_000f, gainDb = 12f, q = 1.4f)),
        )
        p.configure(pcm16Format(sampleRate = 22_050))
        p.flush()
        val frames = 256
        val input = ByteBuffer.allocateDirect(frames * 2 * 2).order(ByteOrder.nativeOrder())
        repeat(frames * 2) { input.putShort(4000) }
        input.flip()
        p.queueInput(input)
        val out = p.getOutput()
        assertTrue(out.remaining() > 0)
        var peak = 0
        while (out.remaining() >= 2) {
            val s = kotlin.math.abs(out.short.toInt())
            if (s > peak) peak = s
        }
        assertTrue("PEQ Nyquist-unstable peak=$peak", peak in 1..12_000)
    }

    @Test
    fun `non-finite preamp and band gains stay finite PCM`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(true)
        val bands = FloatArray(EqualizerAudioProcessor.BAND_COUNT) { i ->
            if (i == 3) Float.NaN else 0f
        }
        p.applyProfile(Float.NaN, bands)
        p.configure(pcm16Format())
        p.flush()
        val frames = 32
        val input = ByteBuffer.allocateDirect(frames * 2 * 2).order(ByteOrder.nativeOrder())
        repeat(frames * 2) { input.putShort(4000) }
        input.flip()
        p.queueInput(input)
        val out = p.getOutput()
        assertTrue(out.remaining() > 0)
        var last = 0
        var peak = 0
        while (out.remaining() >= 2) {
            last = out.short.toInt()
            val a = kotlin.math.abs(last)
            if (a > peak) peak = a
        }
        assertTrue("NaN EQ silenced or slammed PCM last=$last peak=$peak", last in 3000..5000)
        assertTrue("NaN EQ peak=$peak", peak in 1..12_000)
    }

    @Test
    fun `non-finite PEQ gains stay finite PCM`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(true)
        p.setMode(EqualizerAudioProcessor.Mode.PEQ)
        p.applyParametric(
            Float.NaN,
            listOf(ParametricBand(1000f, Float.NaN, Float.NaN)),
        )
        p.configure(pcm16Format())
        p.flush()
        val frames = 32
        val input = ByteBuffer.allocateDirect(frames * 2 * 2).order(ByteOrder.nativeOrder())
        repeat(frames * 2) { input.putShort(4000) }
        input.flip()
        p.queueInput(input)
        val out = p.getOutput()
        assertTrue(out.remaining() > 0)
        var last = 0
        var peak = 0
        while (out.remaining() >= 2) {
            last = out.short.toInt()
            val a = kotlin.math.abs(last)
            if (a > peak) peak = a
        }
        assertTrue("NaN PEQ silenced or slammed PCM last=$last peak=$peak", last in 3000..5000)
        assertTrue("NaN PEQ peak=$peak", peak in 1..12_000)
    }
}
