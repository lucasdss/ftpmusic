package com.lucasdss.ftpmusic.app.playback.loudness

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.tanh

/**
 * Soft sample limiter after EQ + ReplayGain boosts. Soft-knee into ~0.99 FS;
 * not Spotify-Loud style DRC. Spec: specs/replaygain-loudness-spec.md
 */
@UnstableApi
class SoftLimiterAudioProcessor : BaseAudioProcessor() {
    @Volatile
    private var enabled: Boolean = false

    /** Keep the processor in the chain while leveling or EQ can still need it. */
    @Volatile
    private var chainArmed: Boolean = false

    private var channelCount: Int = 0

    @Synchronized
    fun setEnabled(on: Boolean) {
        enabled = on
    }

    fun setChainArmed(armed: Boolean) {
        chainArmed = armed
    }

    fun isEnabled(): Boolean = enabled

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        channelCount = inputAudioFormat.channelCount
        return inputAudioFormat
    }

    override fun isActive(): Boolean = (chainArmed || enabled) && super.isActive()

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        if (!enabled) {
            val out = replaceOutputBuffer(inputBuffer.remaining())
            if (out !== inputBuffer) out.put(inputBuffer)
            out.flip()
            return
        }
        val remaining = inputBuffer.remaining()
        val out = replaceOutputBuffer(remaining)
        while (inputBuffer.hasRemaining()) {
            for (ch in 0 until channelCount) {
                if (!inputBuffer.hasRemaining()) break
                val sample = inputBuffer.short.toFloat() / Short.MAX_VALUE
                val limited = softLimit(sample)
                out.putShort((limited * Short.MAX_VALUE).toInt().toShort())
            }
        }
        out.flip()
    }

    companion object {
        private const val THRESHOLD = 0.95f
        private const val CEILING = 0.99f

        /** Soft knee above [THRESHOLD]; soft-tanh beyond for overs. */
        fun softLimit(x: Float): Float {
            val a = abs(x)
            if (a <= THRESHOLD) return x
            if (!x.isFinite()) return 0f
            val s = sign(x)
            // Map excess into a soft asymptote under CEILING.
            val over = a - THRESHOLD
            val soft = THRESHOLD + (CEILING - THRESHOLD) * tanh(over * 4.0).toFloat()
            return s * soft.coerceAtMost(CEILING)
        }
    }
}
