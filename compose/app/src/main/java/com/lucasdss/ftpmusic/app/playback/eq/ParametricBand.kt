package com.lucasdss.ftpmusic.app.playback.eq

import org.json.JSONObject

/**
 * One peaking PEQ band (EQ-2). Defaults match a 5-band starter curve.
 */
data class ParametricBand(
    val freqHz: Float,
    val gainDb: Float,
    val q: Float = 1.4f,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("f", freqHz.toDouble())
        .put("g", gainDb.toDouble())
        .put("q", q.toDouble())

    companion object {
        const val MAX_BANDS = 10
        val DEFAULT_FREQS = floatArrayOf(63f, 160f, 400f, 1000f, 2500f, 6300f, 16000f)

        fun flat(count: Int = 5): List<ParametricBand> =
            DEFAULT_FREQS.take(count.coerceIn(1, MAX_BANDS)).map {
                ParametricBand(freqHz = it, gainDb = 0f, q = 1.4f)
            }

        fun fromJson(obj: JSONObject): ParametricBand? {
            val f = obj.optDouble("f", Double.NaN).toFloat()
            val g = obj.optDouble("g", 0.0).toFloat()
            val q = obj.optDouble("q", 1.4).toFloat()
            if (!f.isFinite() || f < 5f || f > 22_000f) return null
            return ParametricBand(
                freqHz = f,
                gainDb = (if (g.isFinite()) g else 0f).coerceIn(-12f, 12f),
                q = (if (q.isFinite()) q else 1.4f).coerceIn(0.1f, 10f),
            )
        }
    }
}
