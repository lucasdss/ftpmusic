package com.lucasdss.ftpmusic.app.data.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackFileExporterTest {

    @Test
    fun `resolveMime prefers audio content type`() {
        assertEquals("audio/flac", TrackFileExporter.resolveMime("audio/flac; charset=binary", "mp3"))
    }

    @Test
    fun `resolveMime maps suffix when content type missing`() {
        assertEquals("audio/flac", TrackFileExporter.resolveMime(null, "flac"))
        assertEquals("audio/mp4", TrackFileExporter.resolveMime(null, "m4a"))
        assertEquals("audio/mpeg", TrackFileExporter.resolveMime(null, null))
    }

    @Test
    fun `buildDisplayName sanitizes path separators`() {
        val name = TrackFileExporter.buildDisplayName("a/b:c", "x|y", "mp3", "audio/mpeg")
        assertFalse(name.contains("/"))
        assertFalse(name.contains(":"))
        assertFalse(name.contains("|"))
        assertTrue(name.endsWith(".mp3"))
        assertTrue(name.contains("a_b_c"))
    }

    @Test
    fun `buildDisplayName falls back title and suffix from mime`() {
        val name = TrackFileExporter.buildDisplayName("  ", null, null, "audio/flac")
        assertEquals("track.flac", name)
    }

    @Test
    fun `sanitizeSegment strips control chars and trims`() {
        // Control chars (incl. newline) become `_` before whitespace collapse.
        assertEquals("Hello_World", TrackFileExporter.sanitizeSegment(" Hello\nWorld "))
        assertEquals("", TrackFileExporter.sanitizeSegment(null))
    }

    @Test
    fun `uniquifyDisplayName preserves extension`() {
        val u = TrackFileExporter.uniquifyDisplayName("Song.mp3")
        assertTrue(u.startsWith("Song-"))
        assertTrue(u.endsWith(".mp3"))
    }

    @Test
    fun `suffixFromMime maps known types`() {
        assertEquals("flac", TrackFileExporter.suffixFromMime("audio/flac"))
        assertEquals("m4a", TrackFileExporter.suffixFromMime("audio/mp4"))
        assertEquals("mp3", TrackFileExporter.suffixFromMime("audio/mpeg"))
    }
}
