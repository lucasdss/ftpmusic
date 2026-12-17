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
    fun `resolved https and file urls map to same nav id`() {
        val https = "https://music.example/rest/getCoverArt?id=al-9&size=160&u=a&t=x&s=y"
        val file = "file:///data/user/0/app/cache/covers/navidrome|42.jpg"
        assertEquals("nav|al-9", ThemedCoverArtKeys.fromResolved(https))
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
}
