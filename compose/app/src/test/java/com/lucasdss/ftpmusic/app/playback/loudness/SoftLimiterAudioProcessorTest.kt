package com.lucasdss.ftpmusic.app.playback.loudness

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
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
class SoftLimiterAudioProcessorTest {

    private fun pcm16() = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)

    @Test
    fun `disabled isActive is false after configure`() {
        val p = SoftLimiterAudioProcessor()
        p.setEnabled(false)
        p.configure(pcm16())
        p.flush()
        assertFalse(p.isActive)
    }

    @Test
    fun `armed disabled limiter stays active after configure`() {
        val p = SoftLimiterAudioProcessor()
        p.setChainArmed(true)
        p.setEnabled(false)
        p.configure(pcm16())
        p.flush()
        assertTrue(p.isActive)
    }

    @Test
    fun `armed disabled limiter copies pcm unchanged`() {
        val p = SoftLimiterAudioProcessor()
        p.setChainArmed(true)
        p.setEnabled(false)
        p.configure(pcm16())
        p.flush()
        val input = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.nativeOrder())
        input.putShort(Short.MAX_VALUE)
        input.putShort((-12_000).toShort())
        input.flip()
        p.queueInput(input)
        val out = p.getOutput()
        assertEquals(Short.MAX_VALUE.toInt(), out.short.toInt())
        assertEquals(-12_000, out.short.toInt())
    }

    @Test
    fun `enabled isActive is true after configure`() {
        val p = SoftLimiterAudioProcessor()
        p.setEnabled(true)
        p.configure(pcm16())
        p.flush()
        assertTrue(p.isActive)
    }

    @Test
    fun `EMPTY_BUFFER queueInput does not throw when enabled`() {
        val p = SoftLimiterAudioProcessor()
        p.setEnabled(true)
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
    fun `EMPTY_BUFFER queueInput does not throw when disabled after reset`() {
        val p = SoftLimiterAudioProcessor()
        p.setEnabled(false)
        p.configure(pcm16())
        p.flush()
        p.reset()
        p.configure(pcm16())
        p.flush()
        p.setEnabled(false)
        p.queueInput(AudioProcessor.EMPTY_BUFFER)
        while (p.getOutput().hasRemaining()) {
            // drain
        }
    }

    @Test
    fun `enabled limiter soft-caps full-scale samples`() {
        val p = SoftLimiterAudioProcessor()
        p.setEnabled(true)
        p.configure(pcm16())
        p.flush()
        val input = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.nativeOrder())
        input.putShort(Short.MAX_VALUE)
        input.putShort(Short.MAX_VALUE)
        input.flip()
        p.queueInput(input)
        val out = p.getOutput()
        assertTrue(out.hasRemaining())
        val s0 = out.short
        assertTrue(s0 < Short.MAX_VALUE)
        assertTrue(s0 > (Short.MAX_VALUE * 0.9f).toInt())
        val under = SoftLimiterAudioProcessor.softLimit(0.5f)
        assertTrue(under in 0.49f..0.51f)
    }
}
