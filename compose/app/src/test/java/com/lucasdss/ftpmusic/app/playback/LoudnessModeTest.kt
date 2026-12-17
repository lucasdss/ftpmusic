package com.lucasdss.ftpmusic.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessModeTest {
    @Test
    fun `album context detection`() {
        assertTrue(LoudnessMode.isAlbumContext("album"))
        assertTrue(LoudnessMode.isAlbumContext("Album"))
        assertFalse(LoudnessMode.isAlbumContext("playlist"))
        assertFalse(LoudnessMode.isAlbumContext("genremix"))
        assertFalse(LoudnessMode.isAlbumContext(null))
        assertFalse(LoudnessMode.isAlbumContext(""))
    }

    @Test
    fun `fromStorage covers modes and legacy`() {
        assertEquals(LoudnessMode.OFF, LoudnessMode.fromStorage(null))
        assertEquals(LoudnessMode.OFF, LoudnessMode.fromStorage(""))
        assertEquals(LoudnessMode.AUTOMATIC, LoudnessMode.fromStorage("true"))
        assertEquals(LoudnessMode.OFF, LoudnessMode.fromStorage("false"))
        assertEquals(LoudnessMode.AUTOMATIC, LoudnessMode.fromStorage("automatic"))
        assertEquals(LoudnessMode.TRACK, LoudnessMode.fromStorage("TRACK"))
        assertEquals(LoudnessMode.ALBUM, LoudnessMode.fromStorage("album"))
        assertEquals(LoudnessMode.OFF, LoudnessMode.fromStorage("nope"))
    }
}
