package com.lucasdss.ftpmusic.app.playback.eq

/**
 * Parses Equalizer APO / AutoEQ GraphicEQ and Filter lines into PEQ bands or
 * a 10-band GEQ approximation.
 *
 * Supported lines (case-insensitive prefixes):
 * - `GraphicEQ: 25 0.0; 40 1.2; …` → sampled onto [EqualizerAudioProcessor.BAND_HZ]
 * - `Filter: ON PK …` / `Filter 1: ON PK …` → [ParametricBand] (`OFF` skipped)
 * - `Preamp: -6.0 dB`
 */
object AutoEqApoParser {
    private val FILTER_LINE = Regex("""^filter(\s+\d+)?:""")

    data class Result(
        val preampDb: Float,
        val peqBands: List<ParametricBand>,
        val geqBandsDb: FloatArray?,
    )

    fun parse(text: String): Result {
        var preamp = 0f
        val peq = ArrayList<ParametricBand>()
        var geq: FloatArray? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            val lower = line.lowercase()
            when {
                lower.startsWith("preamp:") -> {
                    preamp = parsePreamp(line) ?: preamp
                }
                lower.startsWith("graphiceq:") -> {
                    geq = parseGraphicEq(line)
                }
                isFilterLine(lower) -> {
                    parseFilter(line)?.let { peq.add(it) }
                }
            }
        }
        return Result(
            preampDb = preamp.coerceIn(-12f, 12f),
            peqBands = peq.take(ParametricBand.MAX_BANDS),
            geqBandsDb = geq,
        )
    }

    private fun parsePreamp(line: String): Float? {
        val m = Regex("""(-?\d+(?:\.\d+)?)\s*dB""", RegexOption.IGNORE_CASE)
            .find(line) ?: return null
        return m.groupValues[1].toFloatOrNull()
    }

    /**
     * GraphicEQ: freq gain; freq gain; …
     * Nearest-neighbour sample onto ISO 10-band centers.
     */
    fun parseGraphicEq(line: String): FloatArray {
        val body = line.substringAfter(':').trim()
        val pairs = ArrayList<Pair<Float, Float>>()
        for (part in body.split(';', ',')) {
            val bits = part.trim().split(Regex("\\s+"))
            if (bits.size < 2) continue
            val f = bits[0].toFloatOrNull() ?: continue
            val g = bits[1].toFloatOrNull() ?: continue
            if (f.isFinite() && g.isFinite()) pairs.add(f to g)
        }
        val out = FloatArray(EqualizerAudioProcessor.BAND_COUNT)
        if (pairs.isEmpty()) return out
        pairs.sortBy { it.first }
        for (i in EqualizerAudioProcessor.BAND_HZ.indices) {
            val target = EqualizerAudioProcessor.BAND_HZ[i]
            val nearest = pairs.minByOrNull { kotlin.math.abs(it.first - target) } ?: continue
            out[i] = nearest.second.coerceIn(-12f, 12f)
        }
        return out
    }

    /** AutoEQ / APO exports use `Filter:` or numbered `Filter 1:`. */
    private fun isFilterLine(lower: String): Boolean =
        FILTER_LINE.containsMatchIn(lower)

    fun parseFilter(line: String): ParametricBand? {
        // Filter: ON PK Fc 1000 Hz Gain -3.5 dB Q 1.41
        // Filter 1: OFF PK … is skipped.
        val body = line.substringAfter(':', missingDelimiterValue = "").trim()
        if (body.startsWith("OFF", ignoreCase = true)) return null
        if (!line.contains("PK", ignoreCase = true) &&
            !line.contains("Peaking", ignoreCase = true)
        ) {
            return null
        }
        val fc = Regex("""Fc\s+(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
            .find(line)?.groupValues?.get(1)?.toFloatOrNull() ?: return null
        val gain = Regex("""Gain\s+(-?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
            .find(line)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
        val q = Regex("""Q\s+(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
            .find(line)?.groupValues?.get(1)?.toFloatOrNull() ?: 1.4f
        return ParametricBand(
            freqHz = fc.coerceIn(5f, 22_000f),
            gainDb = gain.coerceIn(-12f, 12f),
            q = q.coerceIn(0.1f, 10f),
        )
    }
}
