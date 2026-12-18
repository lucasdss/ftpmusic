package com.lucasdss.ftpmusic.app.playback.eq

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
class EqualizerAudioProcessorTest {

    private fun pcm16Format(
        sampleRate: Int = 44_100,
        channelCount: Int = 2,
    ) = AudioProcessor.AudioFormat(sampleRate, channelCount, C.ENCODING_PCM_16BIT)

    private fun configuredDisabled(): EqualizerAudioProcessor {
        val p = EqualizerAudioProcessor()
        p.setEnabled(false)
        p.configure(pcm16Format())
        p.flush()
        return p
    }

    @Test
    fun `disabled isActive is false after configure`() {
        val p = configuredDisabled()
        assertFalse(p.isActive)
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
    fun `restore prepare cycle disabled stays inactive and tolerates empty poll`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(false)
        p.configure(pcm16Format())
        p.flush()
        assertFalse(p.isActive)

        // ExoPlayer.prepare / track advance resets the processor chain.
        p.reset()
        p.configure(pcm16Format())
        p.flush()
        assertFalse(
            "EQ off must stay inactive after prepare/reset or sink will call queueInput",
            p.isActive,
        )

        // Even if the sink still polls (defense in depth), EMPTY must not throw.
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
    fun `toggling enabled off after reset keeps isActive false`() {
        val p = EqualizerAudioProcessor()
        p.setEnabled(true)
        p.configure(pcm16Format())
        p.flush()
        assertTrue(p.isActive)
        p.setEnabled(false)
        assertFalse(p.isActive)
        p.reset()
        p.configure(pcm16Format())
        p.flush()
        assertFalse(p.isActive)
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
}
