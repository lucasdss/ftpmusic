package com.lucasdss.ftpmusic.app.ui

import androidx.compose.ui.graphics.Color
import com.lucasdss.ftpmusic.app.ui.art.CoverScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeCatalogTest {

    @Test
    fun `default id is classic`() {
        assertEquals("classic", ThemeCatalog.DEFAULT_ID)
        assertEquals(FtpColors.Classic, ThemeCatalog.colors("classic"))
        assertEquals(FtpColors.Classic, ThemeCatalog.colors(""))
        assertEquals(FtpColors.Classic, ThemeCatalog.colors("unknown-pack"))
    }

    @Test
    fun `known packs map to distinct primaries`() {
        val classic = ThemeCatalog.colors("classic").primary
        val anime = ThemeCatalog.colors("anime").primary
        val futuristic = ThemeCatalog.colors("futuristic").primary
        val vintage = ThemeCatalog.colors("vintage").primary
        val watercolor = ThemeCatalog.colors("watercolor").primary
        val noir = ThemeCatalog.colors("noir").primary
        assertEquals(Color(0xFF00C8B4), classic)
        assertNotEquals(classic, futuristic)
        assertNotEquals(futuristic, vintage)
        assertNotEquals(vintage, watercolor)
        assertEquals(Color(0xFFE8E8F0), noir)
        assertTrue(ThemeCatalog.knownIds().containsAll(
            listOf("classic", "anime", "futuristic", "vintage", "watercolor", "noir"),
        ))
        // anime may share teal family with classic but secondary differs
        assertNotEquals(
            ThemeCatalog.colors("classic").secondary,
            ThemeCatalog.colors("anime").secondary,
        )
        assertEquals(anime, ThemeCatalog.colors("ANIME").primary)
    }

    @Test
    fun `primary is brighter than background for chrome contrast`() {
        for (id in ThemeCatalog.knownIds()) {
            val c = ThemeCatalog.colors(id)
            assertTrue(
                "$id primary contrast vs background",
                CoverScheme.contrastRatio(c.primary, c.background) >= 3.0f,
            )
            assertTrue(
                "$id secondary contrast vs background",
                CoverScheme.contrastRatio(c.secondary, c.background) >= 3.0f,
            )
        }
    }

    @Test
    fun `noir primary clears usable contrast on background and onAccent is dark`() {
        val noir = ThemeCatalog.colors("noir")
        assertTrue(
            CoverScheme.contrastRatio(noir.primary, noir.background) >= 4.5f,
        )
        assertTrue(
            CoverScheme.contrastRatio(noir.secondary, noir.background) >= 3.0f,
        )
        assertEquals(Color(0xFF101010), onAccentFor(noir.primary))
        assertTrue(
            CoverScheme.contrastRatio(onAccentFor(noir.primary), noir.primary) >= 4.5f,
        )
    }

    @Test
    fun `onAccentFor clears AA on primary and secondary for every pack`() {
        for (id in ThemeCatalog.knownIds()) {
            val c = ThemeCatalog.colors(id)
            for ((role, fill) in listOf("primary" to c.primary, "secondary" to c.secondary)) {
                val ink = onAccentFor(fill)
                assertTrue(
                    "$id $role onAccent must clear AA vs fill",
                    CoverScheme.contrastRatio(ink, fill) >= 4.5f,
                )
            }
        }
        // Mid-luminance Vintage gold must not keep failing white-on-fill.
        assertEquals(Color(0xFF101010), onAccentFor(FtpColors.Vintage.primary))
        // Classic purple: white and #101010 both miss AA → black third rung.
        assertEquals(Color.Black, onAccentFor(FtpColors.Classic.secondary))
        // Vintage terracotta sits just above the #101010 AA floor — pin the ink.
        assertEquals(Color(0xFF101010), onAccentFor(FtpColors.Vintage.secondary))
        assertTrue(
            CoverScheme.contrastRatio(Color(0xFF101010), FtpColors.Vintage.secondary) >= 4.5f,
        )
        // Ladder preconditions for the black rung (Classic secondary).
        assertTrue(CoverScheme.contrastRatio(Color.White, FtpColors.Classic.secondary) < 4.5f)
        assertTrue(CoverScheme.contrastRatio(Color(0xFF101010), FtpColors.Classic.secondary) < 4.5f)
    }

    @Test
    fun `navUnselected clears AA against background for every pack`() {
        for (id in ThemeCatalog.knownIds()) {
            val c = ThemeCatalog.colors(id)
            assertTrue(
                "$id navUnselected must clear AA for labels",
                CoverScheme.contrastRatio(c.navUnselected, c.background) >= 4.5f,
            )
        }
    }

    @Test
    fun `muted clears AA against background for every pack`() {
        for (id in ThemeCatalog.knownIds()) {
            val c = ThemeCatalog.colors(id)
            assertTrue(
                "$id muted must clear AA for secondary labels",
                CoverScheme.contrastRatio(c.muted, c.background) >= 4.5f,
            )
        }
        assertEquals(Color(0xFF7C7C9C), FtpColors.Classic.muted)
        assertEquals(Color(0xFF7A7A7A), FtpColors.Noir.muted)
        assertNotEquals(FtpColors.Noir.navUnselected, FtpColors.Noir.muted)
    }

    @Test
    fun `dimmed clears UI contrast against background for every pack`() {
        for (id in ThemeCatalog.knownIds()) {
            val c = ThemeCatalog.colors(id)
            assertTrue(
                "$id dimmed must clear 3:1 for decorative / disabled chrome",
                CoverScheme.contrastRatio(c.dimmed, c.background) >= 3.0f,
            )
        }
    }

    @Test
    fun `watercolor surfaceChipIdle differs from Classic`() {
        val watercolor = ThemeCatalog.colors("watercolor")
        assertNotEquals(FtpColors.Classic.surfaceChipIdle, watercolor.surfaceChipIdle)
        assertNotEquals(FtpColors.Classic.surface, watercolor.surface)
    }
}
