package com.lucasdss.ftpmusic.app.playback.loudness

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineLufsAnalyzerWindowTest {
    private val windowUs = 10_000_000L

    @Test
    fun `duration at or below one window yields a single start at zero`() {
        assertArrayEquals(longArrayOf(0L), OfflineLufsAnalyzer.windowStartsUsForTest(0L))
        assertArrayEquals(longArrayOf(0L), OfflineLufsAnalyzer.windowStartsUsForTest(windowUs))
    }

    @Test
    fun `just over one window clamps starts into a tiny range`() {
        // duration-WINDOW=1 → at(0.25)/at(0.5)→0, at(0.75)→1 after coerce.
        val starts = OfflineLufsAnalyzer.windowStartsUsForTest(windowUs + 1L)
        assertTrue(starts.isNotEmpty())
        assertTrue(starts.all { it in 0L..1L })
        assertEquals(starts.toSet().size, starts.size) // already distinct
    }

    @Test
    fun `long tracks yield three distinct interior starts`() {
        val duration = 180_000_000L // 3 minutes
        val starts = OfflineLufsAnalyzer.windowStartsUsForTest(duration)
        assertEquals(3, starts.size)
        assertTrue(starts[0] < starts[1] && starts[1] < starts[2])
        assertTrue(starts[0] >= 0L)
        assertTrue(starts[2] <= duration - windowUs)
    }
}
