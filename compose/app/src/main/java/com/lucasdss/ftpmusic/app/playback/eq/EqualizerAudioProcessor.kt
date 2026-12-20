package com.lucasdss.ftpmusic.app.playback.eq

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
/**
 * Graphic EQ + optional parametric peaking bands + preamp for local ExoPlayer.
 * Spec: specs/local-equalizer-spec.md (EQ-2 PEQ / EQ-3 AutoEQ).
 */
@UnstableApi
class EqualizerAudioProcessor : BaseAudioProcessor() {
    companion object {
        val BAND_HZ = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
        const val BAND_COUNT = 10
    }

    enum class Mode { GEQ, PEQ }

    @Volatile
    private var enabled: Boolean = false

    @Volatile
    private var mode: Mode = Mode.GEQ

    private var sampleRateHz: Int = 0
    private var channelCount: Int = 0
    private var preampLinear: Float = 1f
    private var bandGainsDb: FloatArray = FloatArray(BAND_COUNT)
    private var peqBands: List<ParametricBand> = emptyList()
    private var filters: Array<Biquad?> = arrayOfNulls(BAND_COUNT)

    @Synchronized
    fun setEnabled(on: Boolean) {
        enabled = on
    }

    @Synchronized
    fun setMode(next: Mode) {
        mode = next
        rebuildFilters()
    }

    @Synchronized
    fun applyProfile(preampDb: Float, bandsDb: FloatArray) {
        preampLinear = 10.0.pow((finiteDb(preampDb).coerceIn(-12f, 12f) / 20.0)).toFloat()
        for (i in 0 until BAND_COUNT) {
            bandGainsDb[i] = finiteDb(bandsDb.getOrElse(i) { 0f }).coerceIn(-12f, 12f)
        }
        if (mode == Mode.GEQ) rebuildFilters()
    }

    @Synchronized
    fun applyParametric(preampDb: Float, bands: List<ParametricBand>) {
        preampLinear = 10.0.pow((finiteDb(preampDb).coerceIn(-12f, 12f) / 20.0)).toFloat()
        peqBands = bands.take(ParametricBand.MAX_BANDS).map { band ->
            band.copy(
                freqHz = if (band.freqHz.isFinite()) band.freqHz else 1000f,
                gainDb = finiteDb(band.gainDb).coerceIn(-12f, 12f),
                q = if (band.q.isFinite()) band.q.coerceIn(0.1f, 10f) else 1.4f,
            )
        }
        if (mode == Mode.PEQ) rebuildFilters()
    }

    private fun finiteDb(value: Float): Float = if (value.isFinite()) value else 0f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRateHz = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        rebuildFilters()
        return inputAudioFormat
    }

    /**
     * Stay on the live Media3 chain once configured. Media3 copies [isActive]
     * only at pipeline flush/configure, so following the on/off flag would
     * force a sink seek on every mid-song toggle. Disabled [queueInput]
     * passthroughs PCM. EMPTY_BUFFER guards in [queueInput] are the crash
     * fix after [reset]/prepare — inactivity is not.
     */
    override fun isActive(): Boolean = super.isActive()

    override fun queueInput(inputBuffer: ByteBuffer) {
        // Media3 polls the chain with EMPTY_BUFFER; never put that into itself.
        if (!inputBuffer.hasRemaining()) return
        if (!enabled) {
            val out = replaceOutputBuffer(inputBuffer.remaining())
            if (out !== inputBuffer) {
                out.put(inputBuffer)
            }
            out.flip()
            return
        }
        val remaining = inputBuffer.remaining()
        val out = replaceOutputBuffer(remaining)
        val localFilters = synchronized(this) { filters.copyOf() }
        val pre = synchronized(this) { preampLinear }
        while (inputBuffer.hasRemaining()) {
            for (ch in 0 until channelCount) {
                if (!inputBuffer.hasRemaining()) break
                var sample = inputBuffer.short.toFloat() / Short.MAX_VALUE
                sample *= pre
                for (f in localFilters) {
                    if (f != null) sample = f.process(ch, sample)
                }
                val clamped = sample.coerceIn(-1f, 1f)
                out.putShort((clamped * Short.MAX_VALUE).toInt().toShort())
            }
        }
        out.flip()
    }

    @Synchronized
    private fun rebuildFilters() {
        if (sampleRateHz <= 0 || channelCount <= 0) return
        when (mode) {
            Mode.GEQ -> {
                filters = arrayOfNulls(BAND_COUNT)
                for (i in 0 until BAND_COUNT) {
                    val g = bandGainsDb[i]
                    filters[i] = if (kotlin.math.abs(g) < 0.01f || !belowNyquist(BAND_HZ[i])) {
                        null
                    } else {
                        Biquad.peaking(
                            sampleRateHz,
                            BAND_HZ[i],
                            g,
                            q = 1.4f,
                            channels = channelCount,
                        )
                    }
                }
            }
            Mode.PEQ -> {
                filters = arrayOfNulls(peqBands.size.coerceAtLeast(1))
                for (i in peqBands.indices) {
                    val band = peqBands[i]
                    filters[i] = if (
                        kotlin.math.abs(band.gainDb) < 0.01f || !belowNyquist(band.freqHz)
                    ) {
                        null
                    } else {
                        Biquad.peaking(
                            sampleRateHz,
                            band.freqHz,
                            band.gainDb,
                            q = band.q,
                            channels = channelCount,
                        )
                    }
                }
            }
        }
    }

    /** RBJ peaking is unstable at/above Nyquist (sin(w0) ≤ 0). */
    private fun belowNyquist(freqHz: Float): Boolean =
        freqHz.isFinite() && freqHz > 0f && freqHz < sampleRateHz * 0.5f - 1f

    private class Biquad(
        private val b0: Float,
        private val b1: Float,
        private val b2: Float,
        private val a1: Float,
        private val a2: Float,
        channels: Int,
    ) {
        private val z1 = FloatArray(channels)
        private val z2 = FloatArray(channels)

        fun process(channel: Int, x: Float): Float {
            val y = b0 * x + z1[channel]
            z1[channel] = b1 * x - a1 * y + z2[channel]
            z2[channel] = b2 * x - a2 * y
            return y
        }

        companion object {
            fun peaking(
                sampleRate: Int,
                freq: Float,
                gainDb: Float,
                q: Float,
                channels: Int,
            ): Biquad {
                val a = 10.0.pow(gainDb / 40.0)
                val w0 = 2.0 * PI * freq / sampleRate
                val alpha = sin(w0) / (2.0 * q)
                val cosW = cos(w0)
                val b0 = 1 + alpha * a
                val b1 = -2 * cosW
                val b2 = 1 - alpha * a
                val a0 = 1 + alpha / a
                val a1 = -2 * cosW
                val a2 = 1 - alpha / a
                return Biquad(
                    (b0 / a0).toFloat(),
                    (b1 / a0).toFloat(),
                    (b2 / a0).toFloat(),
                    (a1 / a0).toFloat(),
                    (a2 / a0).toFloat(),
                    channels,
                )
            }
        }
    }
}
