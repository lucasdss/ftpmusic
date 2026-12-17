package com.lucasdss.ftpmusic.app.playback.eq

import android.content.Context
import android.content.SharedPreferences
import androidx.media3.common.util.UnstableApi
import kotlin.math.abs

/**
 * Global EQ-0.5 state (uno-reverse: no per-output yet).
 */
@UnstableApi
object EqualizerController {
    private const val PREFS = "ftpmusic_equalizer"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PREAMP = "preamp"
    private const val KEY_BANDS = "bands"

    @Volatile
    var processor: EqualizerAudioProcessor? = null
        private set

    @Volatile
    var enabled: Boolean = false
        private set

    @Volatile
    var preampDb: Float = 0f
        private set

    private var bandsDb: FloatArray = FloatArray(EqualizerAudioProcessor.BAND_COUNT)

    fun bandsSnapshot(): FloatArray = bandsDb.copyOf()

    fun attach(processor: EqualizerAudioProcessor, context: Context) {
        this.processor = processor
        load(context)
        pushToProcessor()
    }

    fun setEnabled(context: Context, on: Boolean) {
        enabled = on
        processor?.setEnabled(on)
        prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
    }

    fun setPreamp(context: Context, db: Float) {
        preampDb = db.coerceIn(-12f, 12f)
        pushToProcessor()
        persist(context)
    }

    fun setBand(context: Context, index: Int, db: Float) {
        if (index !in bandsDb.indices) return
        bandsDb[index] = db.coerceIn(-12f, 12f)
        pushToProcessor()
        persist(context)
    }

    fun applyPreset(context: Context, preset: Preset) {
        bandsDb = preset.bands.copyOf()
        preampDb = preset.preampDb
        enabled = true
        pushToProcessor()
        processor?.setEnabled(true)
        persist(context)
        prefs(context).edit().putBoolean(KEY_ENABLED, true).apply()
    }

    private fun pushToProcessor() {
        processor?.applyProfile(preampDb, bandsDb)
    }

    private fun load(context: Context) {
        val p = prefs(context)
        enabled = p.getBoolean(KEY_ENABLED, false)
        preampDb = p.getFloat(KEY_PREAMP, 0f)
        val raw = p.getString(KEY_BANDS, null)
        if (raw != null) {
            val parts = raw.split(',')
            for (i in bandsDb.indices) {
                bandsDb[i] = parts.getOrNull(i)?.toFloatOrNull() ?: 0f
            }
        }
        processor?.setEnabled(enabled)
    }

    private fun persist(context: Context) {
        prefs(context).edit()
            .putFloat(KEY_PREAMP, preampDb)
            .putString(KEY_BANDS, bandsDb.joinToString(","))
            .apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    enum class Preset(val label: String, val preampDb: Float, val bands: FloatArray) {
        FLAT("Flat", 0f, FloatArray(EqualizerAudioProcessor.BAND_COUNT)),
        BASS(
            "Bass",
            -1f,
            floatArrayOf(6f, 5f, 3f, 1f, 0f, 0f, 0f, 0f, 0f, 0f),
        ),
        TREBLE(
            "Treble",
            -1f,
            floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f, 3f, 5f, 6f, 6f),
        ),
    }

    fun isFlat(): Boolean =
        abs(preampDb) < 0.01f && bandsDb.all { abs(it) < 0.01f }
}
