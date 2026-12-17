package com.lucasdss.ftpmusic.app.playback.eq

import org.json.JSONArray
import org.json.JSONObject

/** Serializable EQ curve (GEQ-0.5). */
data class EqualizerProfile(
    val enabled: Boolean = false,
    val preampDb: Float = 0f,
    val bandsDb: FloatArray = FloatArray(EqualizerAudioProcessor.BAND_COUNT),
    val name: String? = null,
) {
    fun copyBands(): FloatArray = bandsDb.copyOf()

    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("preampDb", preampDb.toDouble())
        put("bands", JSONArray().apply { bandsDb.forEach { put(it.toDouble()) } })
        if (name != null) put("name", name)
    }

    companion object {
        fun flat(): EqualizerProfile = EqualizerProfile()

        fun fromJson(raw: String?): EqualizerProfile? {
            if (raw.isNullOrBlank()) return null
            return try {
                val o = JSONObject(raw)
                val bands = FloatArray(EqualizerAudioProcessor.BAND_COUNT)
                val arr = o.optJSONArray("bands")
                if (arr != null) {
                    for (i in bands.indices) {
                        bands[i] = arr.optDouble(i, 0.0).toFloat()
                    }
                }
                val name = if (o.has("name") && !o.isNull("name")) {
                    o.getString("name").takeIf { it.isNotBlank() }
                } else {
                    null
                }
                EqualizerProfile(
                    enabled = o.optBoolean("enabled", false),
                    preampDb = o.optDouble("preampDb", 0.0).toFloat(),
                    bandsDb = bands,
                    name = name,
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
            name == other.name
    }

    override fun hashCode(): Int {
        var result = enabled.hashCode()
        result = 31 * result + preampDb.hashCode()
        result = 31 * result + bandsDb.contentHashCode()
        result = 31 * result + (name?.hashCode() ?: 0)
        return result
    }
}
