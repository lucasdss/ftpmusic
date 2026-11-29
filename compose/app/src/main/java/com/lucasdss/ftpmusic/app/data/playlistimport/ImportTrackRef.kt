package com.lucasdss.ftpmusic.app.data.playlistimport

/**
 * Source-agnostic playlist import row (ADR-0171).
 * OAuth connectors and file/paste parsers all emit this shape.
 */
data class ImportTrackRef(
    val position: Int,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    val isrc: String? = null,
    val mbid: String? = null,
    val externalId: String? = null,
    val sourceHint: SourceHint = SourceHint.GENERIC,
) {
    enum class SourceHint { SPOTIFY, APPLE, YTM, GENERIC }

    fun identityKey(): String {
        val mb = mbid?.trim()?.takeIf { it.isNotEmpty() }
        if (mb != null) return "mb:TRACK:$mb"
        val isrcKey = isrc?.trim()?.takeIf { it.isNotEmpty() }?.uppercase()
        if (isrcKey != null) return "isrc:$isrcKey"
        val t = title.trim().lowercase()
        val a = artist?.trim()?.lowercase().orEmpty()
        return "nm:TRACK:$t|$a"
    }
}

data class ImportParseResult(
    val rows: List<ImportTrackRef>,
    val truncated: Boolean = false,
    val skippedBlank: Int = 0,
) {
    companion object {
        const val MAX_ROWS = 5000
    }
}

data class ExternalImportResult(
    val playlistId: String,
    val matched: Int,
    val pending: Int,
    val skippedBlank: Int,
    val truncated: Boolean,
)
