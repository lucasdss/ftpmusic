package com.lucasdss.ftpmusic.app.playback.loudness

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Broadband linear gain for ReplayGain so boosts can exceed ExoPlayer.volume's 0..1 ceiling.
 * Chain: EQ → Gain → SoftLimiter. Spec: specs/replaygain-loudness-spec.md
 */
@UnstableApi
class LoudnessGainAudioProcessor : BaseAudioProcessor() {
    @Volatile
    private var gainLinear: Float = 1f

    /** Keep the processor in the Media3 chain while leveling is on, even at unity. */
    @Volatile
    private var chainArmed: Boolean = false

    private var channelCount: Int = 0

    @Synchronized
    fun setGainLinear(gain: Float) {
        gainLinear = if (gain.isFinite() && gain > 0f) gain else 1f
    }

    fun setChainArmed(armed: Boolean) {
        chainArmed = armed
    }

    fun currentGainLinear(): Float = gainLinear

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        channelCount = inputAudioFormat.channelCount
        return inputAudioFormat
    }

    /**
     * Stay active while leveling is armed so per-track unity/boost flips do not
     * force a sink flush. Unity still pass-through in [queueInput].
     */
    override fun isActive(): Boolean =
        (chainArmed || abs(gainLinear - 1f) > GAIN_EPS) && super.isActive()

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val remaining = inputBuffer.remaining()
        val out = replaceOutputBuffer(remaining)
        val g = gainLinear
        if (abs(g - 1f) <= GAIN_EPS) {
            if (out !== inputBuffer) out.put(inputBuffer)
            out.flip()
            return
        }
        while (inputBuffer.hasRemaining()) {
            for (ch in 0 until channelCount) {
                if (!inputBuffer.hasRemaining()) break
                // Linear RG in PCM. SoftLimiter after this stage owns the musical
                // knee; applying it here would compress overs twice.
                val boosted = inputBuffer.short.toFloat() / Short.MAX_VALUE * g
                val pcm = boosted.coerceIn(-1f, 1f)
                out.putShort((pcm * Short.MAX_VALUE).toInt().toShort())
            }
        }
        out.flip()
    }

    companion object {
        private const val GAIN_EPS = 0.001f
    }
}
