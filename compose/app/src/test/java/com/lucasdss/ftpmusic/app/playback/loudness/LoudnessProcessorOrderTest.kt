package com.lucasdss.ftpmusic.app.playback.loudness

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Local Exo chain must stay EQ → RG gain → soft limiter. Limiter-before-gain
 * would leave positive ReplayGain boosts unlimited.
 */
class LoudnessProcessorOrderTest {
    @Test
    fun `MediaService sink processors are EQ then gain then limiter`() {
        val candidates = listOf(
            File("src/main/java/com/lucasdss/ftpmusic/app/playback/MediaService.kt"),
            File("app/src/main/java/com/lucasdss/ftpmusic/app/playback/MediaService.kt"),
        )
        val source = candidates.firstOrNull { it.isFile }
            ?: error("MediaService.kt not found from ${File(".").absolutePath}")
        val text = source.readText()
        assertTrue(
            "expected EQ → gain → limiter processor order",
            text.contains("arrayOf(eqProcessor, gainProcessor, limiterProcessor)"),
        )
    }
}
