package com.lucasdss.ftpmusic.app.playback.eq

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.media3.common.util.UnstableApi
import com.lucasdss.ftpmusic.app.R
import kotlin.math.abs
import org.json.JSONObject

/**
 * Symfonium-style EQ: global default + optional per-output profiles + named preset library.
 * Spec: specs/local-equalizer-spec.md
 */
@UnstableApi
object EqualizerController {
    private const val PREFS = "ftpmusic_equalizer"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PREAMP = "preamp"
    private const val KEY_BANDS = "bands"
    private const val KEY_GLOBAL_JSON = "global_profile_json"
    private const val KEY_OUTPUT_MAP = "output_profiles_json"
    private const val KEY_NAMED = "named_presets_json"
    private const val KEY_ACTIVE_OUTPUT = "active_output_id"
    const val OUTPUT_GLOBAL = "global"
    const val OUTPUT_SPEAKER = "phone_speaker"
    private const val CURVE_EPS = 0.05f

    @Volatile
    var processor: EqualizerAudioProcessor? = null
        private set

    /**
     * Media3 only copies processors into the active list at pipeline flush /
     * configure time. Enabling EQ mid-song must trigger a sink flush (e.g.
     * seek-to-current) so [EqualizerAudioProcessor.isActive] is re-read.
     */
    @Volatile
    var requestPipelineFlush: (() -> Unit)? = null

    @Volatile
    var enabled: Boolean = false
        private set

    @Volatile
    var preampDb: Float = 0f
        private set

    @Volatile
    var activeOutputId: String = OUTPUT_GLOBAL
        private set

    private var bandsDb: FloatArray = FloatArray(EqualizerAudioProcessor.BAND_COUNT)
    private var outputProfiles: MutableMap<String, EqualizerProfile> = linkedMapOf()
    private var namedPresets: MutableMap<String, EqualizerProfile> = linkedMapOf()

    fun bandsSnapshot(): FloatArray = bandsDb.copyOf()

    fun namedPresetNames(): List<String> = namedPresets.keys.sorted()

    /** Clears in-memory + prefs state so unit tests do not leak across cases. */
    @VisibleForTesting
    fun resetForTests(context: Context) {
        processor = null
        requestPipelineFlush = null
        enabled = false
        preampDb = 0f
        activeOutputId = OUTPUT_GLOBAL
        bandsDb = FloatArray(EqualizerAudioProcessor.BAND_COUNT)
        outputProfiles = linkedMapOf()
        namedPresets = linkedMapOf()
        prefs(context).edit().clear().apply()
    }

    /** True when the live curve matches a built-in [preset] within a small dB epsilon. */
    fun matchesPreset(preset: Preset): Boolean =
        curvesMatch(preampDb, bandsDb, preset.preampDb, preset.bands)

    /** True when the live curve matches a saved named preset. */
    fun matchesNamedPreset(name: String): Boolean {
        val profile = namedPresets[name] ?: return false
        return curvesMatch(preampDb, bandsDb, profile.preampDb, profile.bandsDb)
    }

    /** Visual route kind for [outputId] (sheet glyph + tests). */
    enum class OutputRouteKind {
        Default,
        Speaker,
        Wired,
        Bluetooth,
        Usb,
        Other,
    }

    fun outputRouteKind(outputId: String = activeOutputId): OutputRouteKind {
        val id = outputId.ifBlank { OUTPUT_GLOBAL }
        return when {
            id == OUTPUT_GLOBAL -> OutputRouteKind.Default
            id == OUTPUT_SPEAKER -> OutputRouteKind.Speaker
            id == "wired" -> OutputRouteKind.Wired
            id.startsWith("bt:") -> OutputRouteKind.Bluetooth
            id.startsWith("usb:") -> OutputRouteKind.Usb
            else -> OutputRouteKind.Other
        }
    }

    /** Human-readable label for [outputId] (never the raw persistence key alone). */
    fun outputDisplayName(context: Context, outputId: String = activeOutputId): String {
        val id = outputId.ifBlank { OUTPUT_GLOBAL }
        return when {
            id == OUTPUT_GLOBAL -> context.getString(R.string.player_equalizer_output_default)
            id == OUTPUT_SPEAKER -> context.getString(R.string.player_equalizer_output_speaker)
            id == "wired" -> context.getString(R.string.player_equalizer_output_wired)
            id.startsWith("bt:") -> {
                val rest = id.removePrefix("bt:")
                if (rest.isBlank() || looksLikeDeviceId(rest)) {
                    context.getString(R.string.player_equalizer_output_bluetooth)
                } else {
                    rest
                }
            }
            id.startsWith("usb:") -> {
                val rest = id.removePrefix("usb:")
                if (rest.isBlank() || looksLikeDeviceId(rest)) {
                    context.getString(R.string.player_equalizer_output_usb)
                } else {
                    rest
                }
            }
            id.startsWith("out:") -> context.getString(R.string.player_equalizer_output_other)
            else -> id
        }
    }

    fun attach(processor: EqualizerAudioProcessor, context: Context) {
        this.processor = processor
        load(context)
        pushToProcessor()
    }

    /** Route change: load that output's profile, else global/default. */
    fun onOutputChanged(context: Context, outputId: String?) {
        val key = outputId?.takeIf { it.isNotBlank() } ?: OUTPUT_SPEAKER
        if (key == activeOutputId) {
            // Same output already active — avoid clobbering in-flight edits
            // even when the profile is not yet persisted under this key.
            return
        }
        activeOutputId = key
        prefs(context).edit().putString(KEY_ACTIVE_OUTPUT, key).apply()
        val profile = outputProfiles[key]
            ?: outputProfiles[OUTPUT_GLOBAL]
            ?: EqualizerProfile.flat()
        applyProfileInternal(profile, persistActive = false)
        pushToProcessor()
        processor?.setEnabled(enabled)
        if (enabled) requestActivePipelineFlush()
    }

    fun setEnabled(context: Context, on: Boolean) {
        val wasEnabled = enabled
        enabled = on
        processor?.setEnabled(on)
        persistActive(context)
        // Off→on mid-song: processor was inactive at last flush and stays out
        // of Media3's active list until the sink flushes again.
        if (on && !wasEnabled) requestActivePipelineFlush()
    }

    fun setPreamp(context: Context, db: Float) {
        preampDb = db.coerceIn(-12f, 12f)
        pushToProcessor()
        persistActive(context)
    }

    fun setBand(context: Context, index: Int, db: Float) {
        if (index !in bandsDb.indices) return
        bandsDb[index] = db.coerceIn(-12f, 12f)
        pushToProcessor()
        persistActive(context)
    }

    fun applyPreset(context: Context, preset: Preset) {
        val wasEnabled = enabled
        bandsDb = preset.bands.copyOf()
        preampDb = preset.preampDb
        enabled = true
        pushToProcessor()
        processor?.setEnabled(true)
        persistActive(context)
        if (!wasEnabled) requestActivePipelineFlush()
    }

    fun saveNamedPreset(context: Context, name: String) {
        val trimmed = name.trim().take(48)
        if (trimmed.isEmpty()) return
        namedPresets[trimmed] = currentAsProfile().copy(name = trimmed, enabled = true)
        persistNamed(context)
    }

    fun loadNamedPreset(context: Context, name: String) {
        val profile = namedPresets[name] ?: return
        val wasEnabled = enabled
        applyProfileInternal(profile.copy(enabled = true), persistActive = true)
        persistActive(context)
        processor?.setEnabled(true)
        if (!wasEnabled) requestActivePipelineFlush()
    }

    private fun requestActivePipelineFlush() {
        try {
            requestPipelineFlush?.invoke()
        } catch (_: Exception) {
            // Seek/flush is best-effort; EQ still applies on the next track change.
        }
    }

    fun deleteNamedPreset(context: Context, name: String) {
        if (namedPresets.remove(name) != null) persistNamed(context)
    }

    private fun applyProfileInternal(profile: EqualizerProfile, persistActive: Boolean) {
        enabled = profile.enabled
        preampDb = profile.preampDb.coerceIn(-12f, 12f)
        bandsDb = profile.copyBands()
        pushToProcessor()
        processor?.setEnabled(enabled)
    }

    private fun currentAsProfile(): EqualizerProfile =
        EqualizerProfile(enabled = enabled, preampDb = preampDb, bandsDb = bandsDb.copyOf())

    private fun pushToProcessor() {
        processor?.applyProfile(preampDb, bandsDb)
    }

    private fun load(context: Context) {
        val p = prefs(context)
        activeOutputId = p.getString(KEY_ACTIVE_OUTPUT, OUTPUT_GLOBAL) ?: OUTPUT_GLOBAL
        namedPresets = loadNamedMap(p.getString(KEY_NAMED, null))
        outputProfiles = loadOutputMap(p.getString(KEY_OUTPUT_MAP, null))
        // Migrate legacy flat keys into global profile once.
        val legacy = legacyProfile(p)
        if (!outputProfiles.containsKey(OUTPUT_GLOBAL)) {
            val fromJson = EqualizerProfile.fromJson(p.getString(KEY_GLOBAL_JSON, null))
            outputProfiles[OUTPUT_GLOBAL] = fromJson ?: legacy
        }
        val active = outputProfiles[activeOutputId]
            ?: outputProfiles[OUTPUT_GLOBAL]
            ?: legacy
        applyProfileInternal(active, persistActive = false)
        processor?.setEnabled(enabled)
    }

    private fun legacyProfile(p: SharedPreferences): EqualizerProfile {
        val enabled = p.getBoolean(KEY_ENABLED, false)
        val preamp = p.getFloat(KEY_PREAMP, 0f)
        val bands = FloatArray(EqualizerAudioProcessor.BAND_COUNT)
        val raw = p.getString(KEY_BANDS, null)
        if (raw != null) {
            val parts = raw.split(',')
            for (i in bands.indices) {
                bands[i] = parts.getOrNull(i)?.toFloatOrNull() ?: 0f
            }
        }
        return EqualizerProfile(enabled = enabled, preampDb = preamp, bandsDb = bands)
    }

    private fun persistActive(context: Context) {
        val profile = currentAsProfile()
        val key = activeOutputId.ifBlank { OUTPUT_GLOBAL }
        outputProfiles[key] = profile
        // Always keep global as fallback copy when editing global or first run.
        if (key == OUTPUT_GLOBAL || !outputProfiles.containsKey(OUTPUT_GLOBAL)) {
            outputProfiles[OUTPUT_GLOBAL] = profile
        }
        prefs(context).edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putFloat(KEY_PREAMP, preampDb)
            .putString(KEY_BANDS, bandsDb.joinToString(","))
            .putString(KEY_GLOBAL_JSON, outputProfiles[OUTPUT_GLOBAL]?.toJson()?.toString())
            .putString(KEY_OUTPUT_MAP, dumpOutputMap())
            .putString(KEY_ACTIVE_OUTPUT, key)
            .apply()
    }

    private fun persistNamed(context: Context) {
        prefs(context).edit().putString(KEY_NAMED, dumpNamedMap()).apply()
    }

    private fun dumpOutputMap(): String {
        val o = JSONObject()
        outputProfiles.forEach { (k, v) -> o.put(k, v.toJson()) }
        return o.toString()
    }

    private fun dumpNamedMap(): String {
        val o = JSONObject()
        namedPresets.forEach { (k, v) -> o.put(k, v.toJson()) }
        return o.toString()
    }

    private fun loadOutputMap(raw: String?): MutableMap<String, EqualizerProfile> {
        val map = linkedMapOf<String, EqualizerProfile>()
        if (raw.isNullOrBlank()) return map
        try {
            val o = JSONObject(raw)
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                EqualizerProfile.fromJson(o.getJSONObject(k).toString())?.let { map[k] = it }
            }
        } catch (_: Exception) {
        }
        return map
    }

    private fun loadNamedMap(raw: String?): MutableMap<String, EqualizerProfile> {
        val map = linkedMapOf<String, EqualizerProfile>()
        if (raw.isNullOrBlank()) return map
        try {
            val o = JSONObject(raw)
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                EqualizerProfile.fromJson(o.getJSONObject(k).toString())?.let { map[k] = it }
            }
        } catch (_: Exception) {
        }
        return map
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Built-in curves (Apple/Evermusic 10-band reference). See
     * docs/EQ_MARKET_RESEARCH.md and specs/local-equalizer-spec.md.
     */
    enum class Preset(val label: String, val preampDb: Float, val bands: FloatArray) {
        FLAT("Flat", 0f, FloatArray(EqualizerAudioProcessor.BAND_COUNT)),
        BASS_BOOST(
            "Bass Boost",
            -1f,
            floatArrayOf(5.5f, 4.3f, 3.5f, 2.5f, 1.3f, 0f, 0f, 0f, 0f, 0f),
        ),
        TREBLE_BOOST(
            "Treble Boost",
            -1f,
            floatArrayOf(0f, 0f, 0f, 0f, 0f, 1.3f, 2.5f, 3.5f, 4.3f, 5.5f),
        ),
        VOCAL(
            "Vocal",
            -1f,
            floatArrayOf(-1.5f, -3f, -3f, 1.5f, 3.8f, 3.8f, 3f, 1.5f, 0f, -1.5f),
        ),
        POP(
            "Pop",
            -1f,
            floatArrayOf(-1.5f, -1f, 0f, 2f, 4f, 4f, 2f, 0f, -1f, -1.5f),
        ),
        ROCK(
            "Rock",
            -1f,
            floatArrayOf(5f, 4f, 3f, 1.5f, -0.5f, -1f, 0.5f, 2.5f, 3.5f, 4.5f),
        ),
        JAZZ(
            "Jazz",
            -1f,
            floatArrayOf(4f, 3f, 1.5f, 2.3f, -1.5f, -1.5f, 0f, 1.5f, 3f, 3.8f),
        ),
        CLASSICAL(
            "Classical",
            -1f,
            floatArrayOf(4.8f, 3.8f, 3f, 2.5f, -1.5f, -1.5f, 0f, 2.3f, 3.3f, 3.8f),
        ),
        DANCE(
            "Dance",
            -2f,
            floatArrayOf(3.6f, 6.6f, 5f, 0f, 1.9f, 3.7f, 5.2f, 4.5f, 3.6f, 0f),
        ),
        HIP_HOP(
            "Hip-Hop",
            -1f,
            floatArrayOf(5f, 4.3f, 1.5f, 3f, -1f, -1f, 1.5f, -0.5f, 2f, 3f),
        ),
        ELECTRONIC(
            "Electronic",
            -1f,
            floatArrayOf(4.3f, 3.8f, 1.2f, 0f, -2.2f, 2.3f, 0.9f, 1.3f, 4f, 4.8f),
        ),
        ACOUSTIC(
            "Acoustic",
            -2f,
            floatArrayOf(5f, 4.9f, 4f, 1.1f, 2.2f, 1.8f, 3.5f, 4.1f, 3.6f, 2.2f),
        ),
    }

    fun isFlat(): Boolean =
        abs(preampDb) < 0.01f && bandsDb.all { abs(it) < 0.01f }

    /** EQ is shaping audio (on and not a flat curve). */
    fun isActiveCurve(): Boolean = enabled && !isFlat()

    private fun looksLikeDeviceId(value: String): Boolean {
        // MAC-ish or bare numeric AudioDeviceInfo id — not a product name.
        if (value.all { it.isDigit() }) return true
        val hexMac = value.replace(":", "").replace("-", "")
        return hexMac.length in 12..16 && hexMac.all { it in "0123456789abcdefABCDEF" }
    }

    private fun curvesMatch(
        preampA: Float,
        bandsA: FloatArray,
        preampB: Float,
        bandsB: FloatArray,
    ): Boolean {
        if (abs(preampA - preampB) >= CURVE_EPS) return false
        if (bandsA.size != bandsB.size) return false
        return bandsA.indices.all { abs(bandsA[it] - bandsB[it]) < CURVE_EPS }
    }
}
