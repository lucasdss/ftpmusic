package com.lucasdss.ftpmusic.app.data.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySessionJsonTest {
    @Test
    fun formatPairCodeGroupsEightChars() {
        assertEquals("AB7K-2P9Q", LibrarySessionJson.formatPairCode("ab7k2p9q"))
        assertEquals("AB7K-2P9Q", LibrarySessionJson.formatPairCode("AB7K-2P9Q"))
    }

    @Test
    fun parseStartGroupsCode() {
        val got = LibrarySessionJson.parseStart(
            """{"id":"aa","code":"ab7k2p9q","expiresIn":180,"pageUrl":"https://host/library"}""",
        )
        assertEquals("aa", got.id)
        assertEquals("AB7K-2P9Q", got.code)
        assertEquals(180, got.expiresIn)
        assertEquals("https://host/library", got.pageUrl)
    }

    @Test
    fun parseListOmitsSecretsAndOrdersRows() {
        val rows = LibrarySessionJson.parseList(
            """[{"id":"1","status":"pending","label":"Pixel","createdAt":"t","lastSeen":"","current":false},
               {"id":"2","status":"active","label":"Chrome","createdAt":"t","lastSeen":"t2","current":true}]""",
        )
        assertEquals(2, rows.size)
        assertEquals("pending", rows[0].status)
        assertTrue(rows[1].current)
        assertFalse(rows[0].current)
        assertEquals("Chrome", rows[1].label)
    }

    @Test
    fun parseErrorReadsJsonField() {
        assertEquals("sessionLimit", LibrarySessionJson.parseError("""{"error":"sessionLimit"}"""))
        assertEquals("nope", LibrarySessionJson.parseError("nope"))
    }
}
