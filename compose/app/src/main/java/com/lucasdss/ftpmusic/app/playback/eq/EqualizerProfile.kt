package com.lucasdss.ftpmusic.app.playback.eq

import org.json.JSONArray
import org.json.JSONObject

/** Serializable EQ curve (GEQ + optional PEQ). */
data class EqualizerProfile(
    val enabled: Boolean = false,
    val preampDb: Float = 0f,
    val bandsDb: FloatArray = FloatArray(EqualizerAudioProcessor.BAND_COUNT),
    val name: String? = null,
    val mode: EqualizerAudioProcessor.Mode = EqualizerAudioProcessor.Mode.GEQ,
    val peqBands: List<ParametricBand> = emptyList(),
) {
    fun copyBands(): FloatArray = bandsDb.copyOf()

    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("preampDb", preampDb.toDouble())
        put("bands", JSONArray().apply { bandsDb.forEach { put(it.toDouble()) } })
        put("mode", if (mode == EqualizerAudioProcessor.Mode.PEQ) "peq" else "geq")
        if (peqBands.isNotEmpty()) {
            put("peq", JSONArray().apply { peqBands.forEach { put(it.toJson()) } })
        }
        if (name != null) put("name", name)
    }

    companion object {
        fun flat(): EqualizerProfile = EqualizerProfile()

        fun fromJson(raw: String?): EqualizerProfile? {
            if (raw.isNullOrBlank()) return null
            return try {
                val o = if (raw.trimStart().startsWith("{")) {
                    JSONObject(raw)
                } else {
                    // Caller may pass an already-parsed object stringified.
                    JSONObject(raw)
                }
                fromJsonObject(o)
            } catch (_: Exception) {
                null
            }
        }

        fun fromJsonObject(o: JSONObject): EqualizerProfile? {
            return try {
                val bands = FloatArray(EqualizerAudioProcessor.BAND_COUNT)
                val arr = o.optJSONArray("bands")
                if (arr != null) {
                    for (i in bands.indices) {
                        val raw = arr.optDouble(i, 0.0).toFloat()
                        bands[i] = if (raw.isFinite()) raw else 0f
                    }
                }
                val name = if (o.has("name") && !o.isNull("name")) {
                    o.getString("name").takeIf { it.isNotBlank() }
                } else {
                    null
                }
                val mode = when (o.optString("mode", "geq").lowercase()) {
                    "peq" -> EqualizerAudioProcessor.Mode.PEQ
                    else -> EqualizerAudioProcessor.Mode.GEQ
                }
                val peq = ArrayList<ParametricBand>()
                val peqArr = o.optJSONArray("peq")
                if (peqArr != null) {
                    for (i in 0 until peqArr.length()) {
                        if (peq.size >= ParametricBand.MAX_BANDS) break
                        ParametricBand.fromJson(peqArr.getJSONObject(i))?.let { peq.add(it) }
                    }
                }
                EqualizerProfile(
                    enabled = o.optBoolean("enabled", false),
                    preampDb = o.optDouble("preampDb", 0.0).toFloat().let {
                        if (it.isFinite()) it else 0f
                    },
                    bandsDb = bands,
                    name = name,
                    mode = mode,
                    peqBands = peq,
                )
            } catch (_: Exception) {
                null
            }
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EqualizerProfile) return false
        return enabled == other.enabled &&
            preampDb == other.preampDb &&
            bandsDb.contentEquals(other.bandsDb) &&
            name == other.name &&
            mode == other.mode &&
            peqBands == other.peqBands
    }

    override fun hashCode(): Int {
        var result = enabled.hashCode()
        result = 31 * result + preampDb.hashCode()
        result = 31 * result + bandsDb.contentHashCode()
        result = 31 * result + (name?.hashCode() ?: 0)
        result = 31 * result + mode.hashCode()
        result = 31 * result + peqBands.hashCode()
        return result
    }
}
