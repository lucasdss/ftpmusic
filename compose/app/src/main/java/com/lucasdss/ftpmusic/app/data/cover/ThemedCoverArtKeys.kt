package com.lucasdss.ftpmusic.app.data.cover

/**
 * Stable identity for themed cover cache entries.
 *
 * Must NOT use the resolved Coil URL: [rememberPreferredCoverArt] flips between
 * `https://…getCoverArt` and `file://…/covers/` as the authentic disk cache
 * fills, which caused scroll thrash (miss → show original → re-filter).
 */
object ThemedCoverArtKeys {

    fun album(coverArtId: String?, artist: String?, album: String?): String {
        val id = coverArtId?.trim().orEmpty()
        if (id.isNotEmpty() && id != "getCoverArt") return "nav|$id"
        val a = artist?.trim().orEmpty()
        val b = album?.trim().orEmpty()
        if (a.isNotEmpty() && b.isNotEmpty()) return "album|${a.lowercase()}|${b.lowercase()}"
        if (a.isNotEmpty()) return "artist|${a.lowercase()}"
        return "unknown"
    }

    fun artist(artistName: String, coverArtId: String? = null): String {
        val id = coverArtId?.trim().orEmpty()
        if (id.isNotEmpty() && id != "getCoverArt") return "nav|$id"
        return "artist|${artistName.trim().lowercase()}"
    }

    /**
     * Best-effort key when callers only have a resolved URL + optional names.
     */
    fun fromResolved(
        url: String?,
        artist: String? = null,
        album: String? = null,
    ): String {
        val fromNames = album(null, artist, album)
        if (fromNames != "unknown") return fromNames
        if (url.isNullOrBlank()) return "unknown"
        // file://…/navidrome|<hash>.jpg or bare path
        val path = url.removePrefix("file://")
        val nav = Regex("""navidrome\|(-?\d+)""").find(path)
        if (nav != null) return "navfile|${nav.groupValues[1]}"
        val id = Regex("""[?&]id=([^&]+)""").find(url)?.groupValues?.get(1)
        if (!id.isNullOrBlank() && id != "getCoverArt") return "nav|$id"
        // Last resort — still better than nothing, but may thrash if URL churns.
        return "url|${url.hashCode()}"
    }
}
