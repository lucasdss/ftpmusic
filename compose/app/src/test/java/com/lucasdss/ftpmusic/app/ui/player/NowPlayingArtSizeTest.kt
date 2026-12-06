package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure sizing rule for the Now Playing album-art hero. */
class NowPlayingArtSizeTest {

    @Test
    fun `wide tall slot uses width minus side insets`() {
        assertEquals(352.dp, nowPlayingArtSize(400.dp, 500.dp, 24.dp))
    }

    @Test
    fun `short slot is height limited`() {
        assertEquals(200.dp, nowPlayingArtSize(400.dp, 200.dp, 24.dp))
    }

    @Test
    fun `never exceeds min of width budget and height`() {
        val size = nowPlayingArtSize(360.dp, 280.dp, 16.dp)
        assertEquals(280.dp, size)
        assertEquals(
            minOf(360.dp - 16.dp * 2, 280.dp),
            size,
        )
    }

    @Test
    fun `zero when insets consume width`() {
        assertEquals(0.dp, nowPlayingArtSize(40.dp, 200.dp, 24.dp))
    }
}
