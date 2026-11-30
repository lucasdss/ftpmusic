package com.lucasdss.ftpmusic.app.data.playlistimport

import com.lucasdss.ftpmusic.app.data.playlistimport.ImportTrackRef.SourceHint
import java.util.Locale

/**
 * File/paste ingest adapters → [ImportTrackRef] (ADR-0171).
 */
object PlaylistImportParsers {

    fun parse(
        text: String,
        sourceHint: SourceHint = SourceHint.GENERIC,
        fileName: String? = null,
    ): ImportParseResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ImportParseResult(emptyList())
        val lowerName = fileName?.lowercase(Locale.US).orEmpty()
        return when {
            lowerName.endsWith(".m3u") || lowerName.endsWith(".m3u8") || looksLikeM3u(trimmed) ->
                parseM3u(trimmed, sourceHint)
            // Filename .csv forces CSV; paste/text needs a real header (not "Title - Artist, Live").
            lowerName.endsWith(".csv") || looksLikeCsv(trimmed) -> parseCsv(trimmed, sourceHint)
            else -> parsePlainText(trimmed, sourceHint)
        }
    }

    fun parseCsv(text: String, sourceHint: SourceHint = SourceHint.GENERIC): ImportParseResult {
        val lines = text.lineSequence().map { it.trimEnd('\r') }.filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return ImportParseResult(emptyList())
        val headerCells = splitCsvLine(lines.first()).map { normalizeHeader(it) }
        val hasHeader = headerCells.any { it in TITLE_KEYS || it in ARTIST_KEYS }
        val dataLines = if (hasHeader) lines.drop(1) else lines
        val col = if (hasHeader) {
            ColumnMap(
                title = headerCells.indexOfFirst { it in TITLE_KEYS },
                artist = headerCells.indexOfFirst { it in ARTIST_KEYS },
                album = headerCells.indexOfFirst { it in ALBUM_KEYS },
                duration = headerCells.indexOfFirst { it in DURATION_KEYS },
                isrc = headerCells.indexOfFirst { it in ISRC_KEYS },
                uri = headerCells.indexOfFirst { it in URI_KEYS },
                mbid = headerCells.indexOfFirst { it in MBID_KEYS },
            )
        } else {
            // Heuristic: Artist, Title[, Album]
            ColumnMap(title = 1, artist = 0, album = 2, duration = -1, isrc = -1, uri = -1, mbid = -1)
        }
        if (col.title < 0 && col.artist < 0) {
            return parsePlainText(text, sourceHint)
        }
        val titleIdx = if (col.title >= 0) col.title else 0
        val artistIdx = if (col.artist >= 0) col.artist else -1
        val rows = mutableListOf<ImportTrackRef>()
        var skipped = 0
        var truncated = false
        for (line in dataLines) {
            if (rows.size >= ImportParseResult.MAX_ROWS) {
                truncated = true
                break
            }
            val cells = splitCsvLine(line)
            val title = cells.getOrNull(titleIdx)?.trim().orEmpty()
            if (title.isEmpty()) {
                skipped++
                continue
            }
            val artist = artistIdx.takeIf { it >= 0 }?.let { cells.getOrNull(it)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            val album = col.album.takeIf { it >= 0 }?.let { cells.getOrNull(it)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            val durationMs = col.duration.takeIf { it >= 0 }?.let { cells.getOrNull(it) }?.let { parseDurationMs(it) }
            val isrc = col.isrc.takeIf { it >= 0 }?.let { cells.getOrNull(it)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            val mbid = col.mbid.takeIf { it >= 0 }?.let { cells.getOrNull(it)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            val uri = col.uri.takeIf { it >= 0 }?.let { cells.getOrNull(it)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            val externalId = uri?.let { extractExternalId(it) }
            val hint = when {
                uri?.contains("spotify", ignoreCase = true) == true -> SourceHint.SPOTIFY
                uri?.contains("music.apple", ignoreCase = true) == true -> SourceHint.APPLE
                uri?.contains("youtube", ignoreCase = true) == true ||
                    uri?.contains("youtu.be", ignoreCase = true) == true -> SourceHint.YTM
                else -> sourceHint
            }
            rows.add(
                ImportTrackRef(
                    position = rows.size,
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = durationMs,
                    isrc = isrc,
                    mbid = mbid,
                    externalId = externalId,
                    sourceHint = hint,
                ),
            )
        }
        return ImportParseResult(rows = rows, truncated = truncated, skippedBlank = skipped)
    }

    fun parsePlainText(text: String, sourceHint: SourceHint = SourceHint.GENERIC): ImportParseResult {
        val rows = mutableListOf<ImportTrackRef>()
        var skipped = 0
        var truncated = false
        for (raw in text.lineSequence()) {
            if (rows.size >= ImportParseResult.MAX_ROWS) {
                truncated = true
                break
            }
            val line = raw.trim().trimEnd('\r')
            if (line.isEmpty() || line.startsWith("#")) {
                if (line.isEmpty()) skipped++
                continue
            }
            val (artist, title) = splitArtistTitle(line)
            if (title.isBlank()) {
                skipped++
                continue
            }
            rows.add(
                ImportTrackRef(
                    position = rows.size,
                    title = title.trim(),
                    artist = artist?.trim()?.takeIf { it.isNotEmpty() },
                    sourceHint = sourceHint,
                ),
            )
        }
        return ImportParseResult(rows = rows, truncated = truncated, skippedBlank = skipped)
    }

    fun parseM3u(text: String, sourceHint: SourceHint = SourceHint.GENERIC): ImportParseResult {
        val rows = mutableListOf<ImportTrackRef>()
        var skipped = 0
        var truncated = false
        var pendingExtInf: ExtInf? = null
        for (raw in text.lineSequence()) {
            if (rows.size >= ImportParseResult.MAX_ROWS) {
                truncated = true
                break
            }
            val line = raw.trim().trimEnd('\r')
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                pendingExtInf = parseExtInf(line)
                continue
            }
            if (line.startsWith("#")) continue
            val ext = pendingExtInf
            pendingExtInf = null
            val title: String
            val artist: String?
            val durationMs: Long?
            if (ext != null && ext.title.isNotBlank()) {
                title = ext.title
                artist = ext.artist
                durationMs = ext.durationMs
            } else {
                title = pathBasename(line)
                artist = null
                durationMs = ext?.durationMs
            }
            if (title.isBlank()) {
                skipped++
                continue
            }
            rows.add(
                ImportTrackRef(
                    position = rows.size,
                    title = title,
                    artist = artist,
                    durationMs = durationMs,
                    sourceHint = sourceHint,
                ),
            )
        }
        return ImportParseResult(rows = rows, truncated = truncated, skippedBlank = skipped)
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private data class ColumnMap(
        val title: Int,
        val artist: Int,
        val album: Int,
        val duration: Int,
        val isrc: Int,
        val uri: Int,
        val mbid: Int,
    )

    private data class ExtInf(val durationMs: Long?, val artist: String?, val title: String)

    private fun looksLikeM3u(text: String): Boolean {
        val head = text.lineSequence().take(5).joinToString("\n")
        return head.contains("#EXTM3U", ignoreCase = true) ||
            head.contains("#EXTINF:", ignoreCase = true)
    }

    /**
     * CSV only when the first line looks like a header (title/artist keys).
     * A lone comma in paste text (e.g. `The Beatles - Hey Jude, Live`) must stay
     * plain-text — not Artist/Title column mis-route.
     */
    private fun looksLikeCsv(text: String): Boolean {
        val first = text.lineSequence().firstOrNull()?.trim().orEmpty()
        if (first.isEmpty()) return false
        val cells = splitCsvLine(first).map { normalizeHeader(it) }
        return cells.any { it in TITLE_KEYS || it in ARTIST_KEYS }
    }

    private fun normalizeHeader(raw: String): String =
        raw.trim().lowercase(Locale.US).removePrefix("\uFEFF")

    private fun splitCsvLine(line: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        sb.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                c == ',' && !inQuotes -> {
                    out.add(sb.toString())
                    sb.clear()
                }
                else -> sb.append(c)
            }
            i++
        }
        out.add(sb.toString())
        return out
    }

    /**
     * Prefer `Artist - Title` (streaming export convention).
     */
    internal fun splitArtistTitle(line: String): Pair<String?, String> {
        val sep = " - "
        val idx = line.indexOf(sep)
        if (idx <= 0) return null to line
        val left = line.substring(0, idx).trim()
        val right = line.substring(idx + sep.length).trim()
        if (left.isEmpty() || right.isEmpty()) return null to line
        return left to right
    }

    private fun parseExtInf(line: String): ExtInf {
        // #EXTINF:123,Artist - Title
        val body = line.substringAfter(':', missingDelimiterValue = "")
        val comma = body.indexOf(',')
        val durationPart = if (comma >= 0) body.substring(0, comma).trim() else body.trim()
        val meta = if (comma >= 0) body.substring(comma + 1).trim() else ""
        val durationSec = durationPart.toDoubleOrNull()?.toLong()
        val durationMs = durationSec?.takeIf { it >= 0 }?.times(1000)
        val (artist, title) = if (meta.contains(" - ")) {
            splitArtistTitle(meta)
        } else {
            null to meta
        }
        return ExtInf(durationMs = durationMs, artist = artist, title = title.ifBlank { meta })
    }

    private fun pathBasename(path: String): String {
        val name = path.substringAfterLast('/').substringAfterLast('\\')
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }

    private fun parseDurationMs(raw: String): Long? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        // ms integer
        t.toLongOrNull()?.let { n ->
            return if (n > 10_000) n else n * 1000 // treat small ints as seconds
        }
        t.toDoubleOrNull()?.let { d ->
            return (d * 1000).toLong()
        }
        // mm:ss or hh:mm:ss
        val parts = t.split(':').mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60L + parts[1]) * 1000
            3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000
            else -> null
        }
    }

    private fun extractExternalId(uri: String): String? {
        val spotify = Regex("""spotify:track:([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
            .find(uri)?.groupValues?.getOrNull(1)
        if (spotify != null) return spotify
        val spotifyUrl = Regex("""open\.spotify\.com/track/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
            .find(uri)?.groupValues?.getOrNull(1)
        if (spotifyUrl != null) return spotifyUrl
        return uri.takeIf { it.isNotBlank() }
    }

    private val TITLE_KEYS = setOf(
        "title", "track", "track name", "trackname", "song", "song name", "name",
    )
    private val ARTIST_KEYS = setOf(
        "artist", "artists", "artist name", "album artist", "albumartist",
    )
    private val ALBUM_KEYS = setOf("album", "album name", "albumname", "release")
    private val DURATION_KEYS = setOf(
        "duration", "duration_ms", "duration (ms)", "length", "time", "track duration",
    )
    private val ISRC_KEYS = setOf("isrc")
    private val URI_KEYS = setOf(
        "uri", "url", "spotify uri", "track uri", "spotify track uri", "link",
    )
    private val MBID_KEYS = setOf("mbid", "musicbrainz id", "musicbrainz recording id")
}
