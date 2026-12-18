package com.lucasdss.ftpmusic.app.playback.eq

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.media3.common.util.UnstableApi
import com.lucasdss.ftpmusic.app.R
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Symfonium-style EQ: global default + optional per-output profiles + named preset library.
 * Spec: specs/local-equalizer-spec.md (EQ-2 PEQ / EQ-3 AutoEQ).
 */
@UnstableApi
object EqualizerController {
    private const val PREFS = "ftpmusic_equalizer"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PREAMP = "preamp"
    private const val KEY_BANDS = "bands"
    private const val KEY_MODE = "eq_mode"
    private const val KEY_PEQ = "peq_bands_json"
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

    @Volatile
    var mode: EqualizerAudioProcessor.Mode = EqualizerAudioProcessor.Mode.GEQ
        private set

    private var bandsDb: FloatArray = FloatArray(EqualizerAudioProcessor.BAND_COUNT)
    private var peqBands: List<ParametricBand> = ParametricBand.flat(5)
    private var outputProfiles: MutableMap<String, EqualizerProfile> = linkedMapOf()
    private var namedPresets: MutableMap<String, EqualizerProfile> = linkedMapOf()

    fun bandsSnapshot(): FloatArray = bandsDb.copyOf()

    fun peqSnapshot(): List<ParametricBand> = peqBands.toList()

    fun namedPresetNames(): List<String> = namedPresets.keys.sorted()

    /** Clears in-memory + prefs state so unit tests do not leak across cases. */
    @VisibleForTesting
    fun resetForTests(context: Context) {
        processor = null
        requestPipelineFlush = null
        enabled = false
        preampDb = 0f
        activeOutputId = OUTPUT_GLOBAL
        mode = EqualizerAudioProcessor.Mode.GEQ
        bandsDb = FloatArray(EqualizerAudioProcessor.BAND_COUNT)
        peqBands = ParametricBand.flat(5)
        outputProfiles = linkedMapOf()
        namedPresets = linkedMapOf()
        prefs(context).edit().clear().apply()
    }

    /** True when the live curve matches a built-in [preset] within a small dB epsilon. */
    fun matchesPreset(preset: Preset): Boolean =
        mode == EqualizerAudioProcessor.Mode.GEQ &&
            curvesMatch(preampDb, bandsDb, preset.preampDb, preset.bands)

    /** True when the live curve matches a saved named preset (mode-aware). */
    fun matchesNamedPreset(name: String): Boolean {
        val profile = namedPresets[name] ?: return false
        if (profile.mode != mode) return false
        if (abs(preampDb - profile.preampDb) >= CURVE_EPS) return false
        return when (mode) {
            EqualizerAudioProcessor.Mode.GEQ ->
                curvesMatch(preampDb, bandsDb, profile.preampDb, profile.bandsDb)
            EqualizerAudioProcessor.Mode.PEQ -> peqBandsMatch(peqBands, profile.peqBands)
        }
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
        // Prefs may enable EQ before LoudnessDsp.attach; arming here covers
        // either attach order so EQ boosts are not left unlimited.
        syncLoudnessLimiter()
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
        syncLoudnessLimiter()
        if (enabled) requestActivePipelineFlush()
    }

    fun setEnabled(context: Context, on: Boolean) {
        val wasEnabled = enabled
        enabled = on
        processor?.setEnabled(on)
        persistActive(context)
        // Soft limiter arms when EQ boosts risk headroom. DSP flush is activity-
        // gated and skips when the limiter is already armed (RG boost), so EQ
        // isActive flips must always request their own sink flush.
        syncLoudnessLimiter()
        if (on != wasEnabled) {
            requestActivePipelineFlush()
        }
    }

    fun setPreamp(context: Context, db: Float) {
        preampDb = finiteDb(db).coerceIn(-12f, 12f)
        pushToProcessor()
        persistActive(context)
    }

    fun setBand(context: Context, index: Int, db: Float) {
        if (index !in bandsDb.indices) return
        bandsDb[index] = finiteDb(db).coerceIn(-12f, 12f)
        pushToProcessor()
        persistActive(context)
    }

    fun setMode(context: Context, next: EqualizerAudioProcessor.Mode) {
        mode = next
        processor?.setMode(next)
        pushToProcessor()
        persistActive(context)
        if (enabled) requestActivePipelineFlush()
    }

    fun setPeqBand(context: Context, index: Int, band: ParametricBand) {
        if (index !in peqBands.indices) return
        val copy = peqBands.toMutableList()
        copy[index] = band.copy(
            freqHz = if (band.freqHz.isFinite()) band.freqHz.coerceIn(5f, 22_000f) else 1000f,
            gainDb = finiteDb(band.gainDb).coerceIn(-12f, 12f),
            q = if (band.q.isFinite()) band.q.coerceIn(0.1f, 10f) else 1.4f,
        )
        peqBands = copy
        pushToProcessor()
        persistActive(context)
    }

    fun addPeqBand(context: Context) {
        if (peqBands.size >= ParametricBand.MAX_BANDS) return
        peqBands = peqBands + ParametricBand(freqHz = 1000f, gainDb = 0f, q = 1.4f)
        pushToProcessor()
        persistActive(context)
    }

    fun removePeqBand(context: Context, index: Int) {
        if (index !in peqBands.indices || peqBands.size <= 1) return
        peqBands = peqBands.filterIndexed { i, _ -> i != index }
        pushToProcessor()
        persistActive(context)
    }

    /**
     * Import Equalizer APO / AutoEQ text. Prefers Filter: PK lines as PEQ;
     * otherwise samples GraphicEQ onto the 10-band GEQ.
     */
    fun importAutoEq(context: Context, text: String): Boolean {
        val parsed = AutoEqApoParser.parse(text)
        val wasEnabled = enabled
        preampDb = parsed.preampDb
        when {
            parsed.peqBands.isNotEmpty() -> {
                mode = EqualizerAudioProcessor.Mode.PEQ
                peqBands = parsed.peqBands
                bandsDb = FloatArray(EqualizerAudioProcessor.BAND_COUNT)
                processor?.setMode(mode)
            }
            parsed.geqBandsDb != null -> {
                mode = EqualizerAudioProcessor.Mode.GEQ
                bandsDb = parsed.geqBandsDb
                peqBands = ParametricBand.flat(5)
                processor?.setMode(mode)
            }
            else -> return false
        }
        enabled = true
        pushToProcessor()
        processor?.setEnabled(true)
        persistActive(context)
        syncLoudnessLimiter()
        if (!wasEnabled) requestActivePipelineFlush()
        return true
    }

    fun applyPreset(context: Context, preset: Preset) {
        val wasEnabled = enabled
        mode = EqualizerAudioProcessor.Mode.GEQ
        processor?.setMode(mode)
        bandsDb = preset.bands.copyOf()
        // Flat/GEQ presets must not leave a prior AutoEQ PEQ curve to resurrect
        // when the user later switches back to Parametric mode.
        peqBands = ParametricBand.flat(5)
        preampDb = preset.preampDb
        enabled = true
        pushToProcessor()
        processor?.setEnabled(true)
        persistActive(context)
        syncLoudnessLimiter()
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
        syncLoudnessLimiter()
        if (!wasEnabled) requestActivePipelineFlush()
    }

    private fun requestActivePipelineFlush() {
        try {
            requestPipelineFlush?.invoke()
        } catch (_: Exception) {
            // Seek/flush is best-effort; EQ still applies on the next track change.
        }
    }

    /** Arm/disarm the post-EQ limiter whenever EQ enable can change off [setEnabled]. */
    private fun syncLoudnessLimiter() {
        try {
            com.lucasdss.ftpmusic.app.playback.loudness.LoudnessDsp.onEqualizerEnabledChanged()
        } catch (_: Throwable) {
        }
    }

    fun deleteNamedPreset(context: Context, name: String) {
        if (namedPresets.remove(name) != null) persistNamed(context)
    }

    private fun applyProfileInternal(profile: EqualizerProfile, persistActive: Boolean) {
        enabled = profile.enabled
        preampDb = finiteDb(profile.preampDb).coerceIn(-12f, 12f)
        bandsDb = profile.copyBands().also { arr ->
            for (i in arr.indices) {
                arr[i] = finiteDb(arr[i]).coerceIn(-12f, 12f)
            }
        }
        mode = profile.mode
        if (profile.peqBands.isNotEmpty()) {
            peqBands = profile.peqBands.take(ParametricBand.MAX_BANDS).map { band ->
                band.copy(
                    freqHz = if (band.freqHz.isFinite()) band.freqHz else 1000f,
                    gainDb = finiteDb(band.gainDb).coerceIn(-12f, 12f),
                    q = if (band.q.isFinite()) band.q.coerceIn(0.1f, 10f) else 1.4f,
                )
            }
        } else {
            // Empty/missing PEQ (and GEQ profiles) must not keep another curve's filters.
            peqBands = ParametricBand.flat(5)
        }
        processor?.setMode(mode)
        pushToProcessor()
        processor?.setEnabled(enabled)
    }

    private fun currentAsProfile(): EqualizerProfile =
        EqualizerProfile(
            enabled = enabled,
            preampDb = preampDb,
            bandsDb = bandsDb.copyOf(),
            mode = mode,
            peqBands = peqBands,
        )

    private fun pushToProcessor() {
        when (mode) {
            EqualizerAudioProcessor.Mode.GEQ ->
                processor?.applyProfile(preampDb, bandsDb)
            EqualizerAudioProcessor.Mode.PEQ ->
                processor?.applyParametric(preampDb, peqBands)
        }
    }

    private fun load(context: Context) {
        try {
            val p = prefs(context)
            activeOutputId = prefString(p, KEY_ACTIVE_OUTPUT) ?: OUTPUT_GLOBAL
            mode = when (prefString(p, KEY_MODE)?.lowercase()) {
                "peq" -> EqualizerAudioProcessor.Mode.PEQ
                else -> EqualizerAudioProcessor.Mode.GEQ
            }
            peqBands = loadPeq(prefString(p, KEY_PEQ))
            namedPresets = loadNamedMap(prefString(p, KEY_NAMED))
            outputProfiles = loadOutputMap(prefString(p, KEY_OUTPUT_MAP))
            // Migrate legacy flat keys into global profile once.
            val legacy = legacyProfile(p)
            if (!outputProfiles.containsKey(OUTPUT_GLOBAL)) {
                val fromJson = EqualizerProfile.fromJson(prefString(p, KEY_GLOBAL_JSON))
                outputProfiles[OUTPUT_GLOBAL] = fromJson ?: legacy
            }
            val active = outputProfiles[activeOutputId]
                ?: outputProfiles[OUTPUT_GLOBAL]
                ?: legacy
            applyProfileInternal(active, persistActive = false)
            processor?.setMode(mode)
            processor?.setEnabled(enabled)
            pushToProcessor()
        } catch (_: ClassCastException) {
            // Mistyped equalizer.json / prefs must not crash MediaService attach.
            enabled = false
            preampDb = 0f
            bandsDb = FloatArray(EqualizerAudioProcessor.BAND_COUNT)
            peqBands = ParametricBand.flat(5)
            mode = EqualizerAudioProcessor.Mode.GEQ
            processor?.setMode(mode)
            processor?.setEnabled(false)
            pushToProcessor()
        }
    }

    private fun prefString(p: SharedPreferences, key: String): String? =
        try {
            p.getString(key, null)
        } catch (_: ClassCastException) {
            null
        }

    private fun loadPeq(raw: String?): List<ParametricBand> {
        if (raw.isNullOrBlank()) return ParametricBand.flat(5)
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<ParametricBand>(arr.length())
            for (i in 0 until arr.length()) {
                ParametricBand.fromJson(arr.getJSONObject(i))?.let { out.add(it) }
            }
            if (out.isEmpty()) ParametricBand.flat(5) else out.take(ParametricBand.MAX_BANDS)
        } catch (_: Exception) {
            ParametricBand.flat(5)
        }
    }

    private fun legacyProfile(p: SharedPreferences): EqualizerProfile {
        val enabled = try {
            p.getBoolean(KEY_ENABLED, false)
        } catch (_: ClassCastException) {
            false
        }
        val preamp = try {
            p.getFloat(KEY_PREAMP, 0f)
        } catch (_: ClassCastException) {
            0f
        }
        val bands = FloatArray(EqualizerAudioProcessor.BAND_COUNT)
        val raw = prefString(p, KEY_BANDS)
        if (raw != null) {
            val parts = raw.split(',')
            for (i in bands.indices) {
                bands[i] = finiteDb(parts.getOrNull(i)?.toFloatOrNull() ?: 0f)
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
        val peqJson = JSONArray().also { arr ->
            peqBands.forEach { arr.put(it.toJson()) }
        }
        prefs(context).edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putFloat(KEY_PREAMP, preampDb)
            .putString(KEY_BANDS, bandsDb.joinToString(","))
            .putString(KEY_MODE, if (mode == EqualizerAudioProcessor.Mode.PEQ) "peq" else "geq")
            .putString(KEY_PEQ, peqJson.toString())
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
                EqualizerProfile.fromJsonObject(o.getJSONObject(k))?.let { map[k] = it }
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
                EqualizerProfile.fromJsonObject(o.getJSONObject(k))?.let { map[k] = it }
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

    fun isFlat(): Boolean {
        if (abs(preampDb) >= 0.01f) return false
        return when (mode) {
            EqualizerAudioProcessor.Mode.GEQ -> bandsDb.all { abs(it) < 0.01f }
            EqualizerAudioProcessor.Mode.PEQ -> peqBands.all { abs(it.gainDb) < 0.01f }
        }
    }

    /** EQ is shaping audio (on and not a flat curve). */
    fun isActiveCurve(): Boolean = enabled && !isFlat()

    private fun finiteDb(value: Float): Float = if (value.isFinite()) value else 0f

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

    private fun peqBandsMatch(a: List<ParametricBand>, b: List<ParametricBand>): Boolean {
        if (a.size != b.size) return false
        return a.indices.all { i ->
            abs(a[i].freqHz - b[i].freqHz) < CURVE_EPS &&
                abs(a[i].gainDb - b[i].gainDb) < CURVE_EPS &&
                abs(a[i].q - b[i].q) < CURVE_EPS
        }
    }
}
