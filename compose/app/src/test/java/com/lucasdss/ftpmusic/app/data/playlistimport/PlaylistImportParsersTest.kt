package com.lucasdss.ftpmusic.app.data.playlistimport

import com.lucasdss.ftpmusic.app.data.playlistimport.ImportTrackRef.SourceHint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistImportParsersTest {

    @Test
    fun `csv with spotify-style header parses title artist album uri`() {
        val csv = """
            Track Name,Artist Name,Album Name,Spotify URI
            Helplessness Blues,Fleet Foxes,Helplessness Blues,spotify:track:abc123
            "Sim Sala Bim","Fleet Foxes","Helplessness Blues",spotify:track:def456
        """.trimIndent()
        val result = PlaylistImportParsers.parseCsv(csv, SourceHint.SPOTIFY)
        assertEquals(2, result.rows.size)
        assertEquals("Helplessness Blues", result.rows[0].title)
        assertEquals("Fleet Foxes", result.rows[0].artist)
        assertEquals("abc123", result.rows[0].externalId)
        assertEquals(SourceHint.SPOTIFY, result.rows[0].sourceHint)
        assertEquals("Sim Sala Bim", result.rows[1].title)
    }

    @Test
    fun `plain text Artist - Title lines`() {
        val text = """
            Fleet Foxes - Helplessness Blues
            Radiohead - Karma Police
        """.trimIndent()
        val result = PlaylistImportParsers.parsePlainText(text)
        assertEquals(2, result.rows.size)
        assertEquals("Fleet Foxes", result.rows[0].artist)
        assertEquals("Helplessness Blues", result.rows[0].title)
        assertEquals("Radiohead", result.rows[1].artist)
    }

    @Test
    fun `m3u EXTINF artist title and duration`() {
        val m3u = """
            #EXTM3U
            #EXTINF:237,Fleet Foxes - Helplessness Blues
            /music/fleet/01.mp3
            #EXTINF:260,Radiohead - Karma Police
            http://example/karma.mp3
        """.trimIndent()
        val result = PlaylistImportParsers.parseM3u(m3u)
        assertEquals(2, result.rows.size)
        assertEquals("Helplessness Blues", result.rows[0].title)
        assertEquals("Fleet Foxes", result.rows[0].artist)
        assertEquals(237_000L, result.rows[0].durationMs)
        assertEquals("Karma Police", result.rows[1].title)
    }

    @Test
    fun `parse routes by filename extension`() {
        val m3u = "#EXTM3U\n#EXTINF:10,A - B\n/x.mp3\n"
        val result = PlaylistImportParsers.parse(m3u, fileName = "mix.m3u")
        assertEquals(1, result.rows.size)
        assertEquals("B", result.rows[0].title)
    }

    @Test
    fun `paste with comma in title is plain text not CSV`() {
        val text = "The Beatles - Hey Jude, Live\nRadiohead - Karma Police\n"
        val result = PlaylistImportParsers.parse(text)
        assertEquals(2, result.rows.size)
        assertEquals("The Beatles", result.rows[0].artist)
        assertEquals("Hey Jude, Live", result.rows[0].title)
        assertEquals("Radiohead", result.rows[1].artist)
        assertEquals("Karma Police", result.rows[1].title)
    }

    @Test
    fun `csv filename without header still uses CSV columns`() {
        val csv = "Fleet Foxes,Helplessness Blues\nRadiohead,Karma Police\n"
        val result = PlaylistImportParsers.parse(csv, fileName = "export.csv")
        assertEquals(2, result.rows.size)
        assertEquals("Fleet Foxes", result.rows[0].artist)
        assertEquals("Helplessness Blues", result.rows[0].title)
    }

    @Test
    fun `csv duration mm colon ss`() {
        val csv = "Title,Artist,Duration\nSong,Band,3:45\n"
        val result = PlaylistImportParsers.parseCsv(csv)
        assertEquals(225_000L, result.rows.single().durationMs)
    }

    @Test
    fun `blank lines skipped`() {
        val text = "A - One\n\n\nB - Two\n"
        val result = PlaylistImportParsers.parsePlainText(text)
        assertEquals(2, result.rows.size)
        assertTrue(result.skippedBlank >= 2)
        assertFalse(result.truncated)
    }

    @Test
    fun `identityKey prefers mbid then isrc then name`() {
        val mb = ImportTrackRef(0, "T", "A", mbid = "mb-1")
        assertEquals("mb:TRACK:mb-1", mb.identityKey())
        val isrc = ImportTrackRef(0, "T", "A", isrc = "usrc123")
        assertEquals("isrc:USRC123", isrc.identityKey())
        val nm = ImportTrackRef(0, "Hello", "World")
        assertEquals("nm:TRACK:hello|world", nm.identityKey())
    }
}
