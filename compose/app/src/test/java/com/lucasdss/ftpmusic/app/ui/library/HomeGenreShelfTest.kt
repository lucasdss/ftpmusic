package com.lucasdss.ftpmusic.app.ui.library

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeGenreShelfTest {

    @Test
    fun `single recent genre is padded from popularity up to the cap`() {
        val merged = mergeHomeGenres(
            recent = listOf("Ambient"),
            popular = listOf("Rock", "Jazz", "Blues", "Soul", "Folk", "Metal", "Pop", "Classical"),
        )
        assertEquals(
            listOf("Ambient", "Rock", "Jazz", "Blues", "Soul", "Folk", "Metal", "Pop"),
            merged,
        )
    }

    @Test
    fun `recent order leads and duplicates and blanks are dropped`() {
        val merged = mergeHomeGenres(
            recent = listOf("  ", "Jazz", "Jazz", "Rock"),
            popular = listOf("Rock", "", "Electronic"),
        )
        assertEquals(listOf("Jazz", "Rock", "Electronic"), merged)
    }

    @Test
    fun `empty inputs stay an empty shelf`() {
        assertEquals(emptyList<String>(), mergeHomeGenres(emptyList(), emptyList()))
    }
}
