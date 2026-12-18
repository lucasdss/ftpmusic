package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.security.SecureStorage

/**
 * When casting with Cast RG transcode enabled, request a Navidrome player
 * format that bakes ReplayGain (`opus_rg` / `mp3_rg`). See
 * docs/NAVIDROME_CAST_RG.md.
 */
object CastRgStreamPolicy {
    const val DEFAULT_FORMAT = "opus_rg"

    fun streamFormat(storage: SecureStorage?): String? {
        if (!PlayerHolder.isCasting) return null
        val on = storage?.get(SecureStorage.KEY_CAST_RG_TRANSCODE)
            ?.toBooleanStrictOrNull() == true
        if (!on) return null
        return storage.get(SecureStorage.KEY_CAST_RG_FORMAT)
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_FORMAT
    }

    /**
     * Append/replace `format=` on Subsonic `/rest/stream` URLs for the Cast
     * receiver. Local Dual/Exo and download URLs must stay original so Cast
     * disconnect cannot double-apply baked RG + client RG.
     */
    fun withStreamFormat(url: String, format: String?): String {
        if (format.isNullOrBlank() || url.isBlank()) return url
        if (!url.contains("/rest/stream")) return url
        val stripped = stripStreamFormat(url)
        val sep = if (stripped.contains('?')) '&' else '?'
        return "$stripped${sep}format=$format"
    }

    /**
     * Cast MediaInfo contentType for a bake-in format. Original track MIME
     * (flac/mpeg) is wrong once Navidrome transcodes to opus_rg / mp3_rg.
     */
    fun mimeTypeForFormat(format: String?): String? {
        val f = format?.trim()?.lowercase().orEmpty()
        if (f.isEmpty()) return null
        return when {
            f.contains("opus") || f.contains("ogg") -> "audio/ogg;codecs=opus"
            f.contains("mp3") -> "audio/mpeg"
            f.contains("aac") -> "audio/aac"
            f.contains("flac") -> "audio/flac"
            else -> null
        }
    }

    /** Drop `format=` so Cast→local restore keeps original stream URLs. */
    fun stripStreamFormat(url: String): String {
        val q = url.indexOf('?')
        if (q < 0) return url
        val base = url.substring(0, q)
        val kept = url.substring(q + 1)
            .split('&')
            .filter { part ->
                part.isNotEmpty() && !part.startsWith("format=")
            }
        return if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
    }
}
