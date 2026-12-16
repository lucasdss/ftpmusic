package com.lucasdss.ftpmusic.app.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.lucasdss.ftpmusic.app.ui.ThemeCatalog
import com.lucasdss.ftpmusic.app.ui.art.CoverScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadBadgesTest {
    @Test
    fun `downloadStatus returns downloaded when isDownloaded is true`() {
        assertEquals("downloaded", downloadStatus(true, false, false))
    }

    @Test
    fun `downloadStatus returns downloaded even when also queued and cached`() {
        assertEquals("downloaded", downloadStatus(true, true, true))
    }

    @Test
    fun `downloadStatus returns queued when not downloaded but queued`() {
        assertEquals("queued", downloadStatus(false, true, false))
    }

    @Test
    fun `downloadStatus returns cached when only cached`() {
        assertEquals("cached", downloadStatus(false, false, true))
    }

    @Test
    fun `downloadStatus returns none when all false`() {
        assertEquals("none", downloadStatus(false, false, false))
    }

    @Test
    fun `downloadStatus prioritizes downloaded over queued`() {
        assertEquals("downloaded", downloadStatus(true, true, false))
    }

    @Test
    fun `downloadStatus prioritizes queued over cached`() {
        assertEquals("queued", downloadStatus(false, true, true))
    }

    @Test
    fun `downloaded badge uses opaque secondary so onAccentFor AA holds`() {
        for (id in ThemeCatalog.knownIds()) {
            val secondary = ThemeCatalog.colors(id).secondary
            val (fill, ink) = albumDownloadedBadgeColors(secondary)
            assertEquals("$id fill must stay opaque secondary", secondary, fill)
            assertTrue(
                "$id badge ink must clear AA vs fill",
                CoverScheme.contrastRatio(ink, fill) >= 4.5f,
            )
        }
    }

    @Test
    fun `quiet download ink is navUnselected for every pack`() {
        for (id in ThemeCatalog.knownIds()) {
            val colors = ThemeCatalog.colors(id)
            assertEquals(
                "$id Dot and overlay must share navUnselected for cached/queued",
                colors.navUnselected,
                quietDownloadStatusInk(colors),
            )
        }
    }

    @Test
    fun `quiet download ink clears UI contrast on translucent plate over white art`() {
        for (id in ThemeCatalog.knownIds()) {
            val colors = ThemeCatalog.colors(id)
            val ink = quietDownloadStatusInk(colors)
            val plate = colors.surface.copy(alpha = 0.88f).compositeOver(Color.White)
            assertTrue(
                "$id quiet ink must clear 3:1 vs surface@0.88 over white",
                CoverScheme.contrastRatio(ink, plate) >= 3.0f,
            )
        }
    }

    @Test
    fun `quiet download ink tracks navUnselected across theme flip`() {
        val classic = ThemeCatalog.colors("classic")
        val noir = ThemeCatalog.colors("noir")
        assertEquals(classic.navUnselected, quietDownloadStatusInk(classic))
        assertEquals(noir.navUnselected, quietDownloadStatusInk(noir))
    }
}
