package com.lucasdss.ftpmusic.app.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class LoudnessReferenceTest {

    @Test
    fun `fromStorage defaults missing and unknown to rg18`() {
        assertEquals(LoudnessReference.RG18, LoudnessReference.fromStorage(null))
        assertEquals(LoudnessReference.RG18, LoudnessReference.fromStorage(""))
        assertEquals(LoudnessReference.RG18, LoudnessReference.fromStorage("rg18"))
        assertEquals(LoudnessReference.RG18, LoudnessReference.fromStorage("spotify"))
    }

    @Test
    fun `fromStorage accepts ebu aliases`() {
        assertEquals(LoudnessReference.EBU23, LoudnessReference.fromStorage("ebu23"))
        assertEquals(LoudnessReference.EBU23, LoudnessReference.fromStorage(" EBU23 "))
        assertEquals(LoudnessReference.EBU23, LoudnessReference.fromStorage("-23"))
        assertEquals(LoudnessReference.EBU23, LoudnessReference.fromStorage("ebu"))
        assertEquals(LoudnessReference.EBU23, LoudnessReference.fromStorage("r128"))
    }

    @Test
    fun `fromLufs maps near minus 23 otherwise rg18`() {
        assertEquals(LoudnessReference.EBU23, LoudnessReference.fromLufs(-23f))
        assertEquals(LoudnessReference.EBU23, LoudnessReference.fromLufs(-22.7f))
        assertEquals(LoudnessReference.RG18, LoudnessReference.fromLufs(-18f))
        assertEquals(LoudnessReference.RG18, LoudnessReference.fromLufs(-16f))
    }
}
