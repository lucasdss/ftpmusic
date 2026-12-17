package com.lucasdss.ftpmusic.app.data.cover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ThemedCoverArtKeysTest {

    @Test
    fun `album prefers coverArt id over names`() {
        assertEquals(
            "nav|al-123",
            ThemedCoverArtKeys.album("al-123", "Artist", "Album"),
        )
    }

    @Test
    fun `album falls back to artist album names`() {
        assertEquals(
            "album|radiohead|ok computer",
            ThemedCoverArtKeys.album(null, "Radiohead", "OK Computer"),
        )
    }

    @Test
    fun `getCoverArt sentinel falls through to names`() {
        assertEquals(
            "album|a|b",
            ThemedCoverArtKeys.album("getCoverArt", "A", "B"),
        )
    }

    @Test
    fun `artist prefers coverArt id`() {
        assertEquals("nav|ar-9", ThemedCoverArtKeys.artist("Maiden", "ar-9"))
        assertEquals("artist|maiden", ThemedCoverArtKeys.artist("Maiden", null))
        assertEquals("artist|maiden", ThemedCoverArtKeys.artist("Maiden", "getCoverArt"))
    }

    @Test
    fun `https url alone extracts nav id`() {
        val https = "https://music.example/rest/getCoverArt?id=al-9&size=160&u=a&t=x&s=y"
        assertEquals("nav|al-9", ThemedCoverArtKeys.fromResolved(https))
    }

    @Test
    fun `file url alone uses navidrome hash key not nav id`() {
        // Authentic covers/ filenames are hash-based; without coverArt id / names
        // we cannot recover nav|<id> — callers must pass artKey for stability.
        val file = "file:///data/user/0/app/cache/covers/navidrome|42.jpg"
        assertEquals("navfile|42", ThemedCoverArtKeys.fromResolved(file))
    }

    @Test
    fun `names beat churning urls`() {
        val a = ThemedCoverArtKeys.fromResolved(
            "https://host/rest/getCoverArt?id=x&s=1",
            "A",
            "B",
        )
        val b = ThemedCoverArtKeys.fromResolved(
            "file:///cache/covers/999.jpg",
            "A",
            "B",
        )
        assertEquals(a, b)
        assertEquals("album|a|b", a)
    }

    @Test
    fun `url only keys differ when urls differ`() {
        val a = ThemedCoverArtKeys.fromResolved("https://a/img?id=1")
        val b = ThemedCoverArtKeys.fromResolved("https://a/img?id=2")
        assertEquals("nav|1", a)
        assertEquals("nav|2", b)
        assertNotEquals(a, b)
    }

    @Test
    fun `blank inputs yield unknown`() {
        assertEquals("unknown", ThemedCoverArtKeys.album(null, null, null))
        assertEquals("unknown", ThemedCoverArtKeys.fromResolved(null))
        assertEquals("unknown", ThemedCoverArtKeys.fromResolved("   "))
    }
}
