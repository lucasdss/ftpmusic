package com.lucasdss.ftpmusic.app.playback.loudness

import org.junit.Assert.assertEquals
import org.junit.Test

class LibEbur128GainTest {
    @Test
    fun `gain is target minus measured lufs`() {
        assertEquals(-4f, LibEbur128.gainDbFromLufs(-14f, targetLufs = -18f), 0.001f)
        assertEquals(4f, LibEbur128.gainDbFromLufs(-22f, targetLufs = -18f), 0.001f)
        assertEquals(0f, LibEbur128.gainDbFromLufs(-18f), 0.001f)
    }
}
