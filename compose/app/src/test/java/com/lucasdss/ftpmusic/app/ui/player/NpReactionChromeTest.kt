package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.ui.graphics.Color
import com.lucasdss.ftpmusic.app.ui.BrandTeal
import com.lucasdss.ftpmusic.app.ui.NavUnselected
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards NP on-art reaction idle chrome from regressing to low-contrast #555. */
class NpReactionChromeTest {

    @Test
    fun `idle icon is near-white not NavUnselected`() {
        assertNotEquals(NavUnselected, NpReactionChrome.idleIcon)
        assertTrue(NpReactionChrome.idleIcon.red >= 0.9f)
        // Color stores 8-bit alpha (0.90f → ~0.902)
        assertEquals(0.90f, NpReactionChrome.idleIcon.alpha, 0.01f)
    }

    @Test
    fun `idle border is visible white stroke`() {
        assertEquals(0.50f, NpReactionChrome.idleBorder.alpha, 0.01f)
        assertTrue(NpReactionChrome.idleBorder.red >= 0.99f)
    }

    @Test
    fun `active border is stronger than legacy 0_4`() {
        val border = NpReactionChrome.activeBorder(BrandTeal)
        assertEquals(0.70f, border.alpha, 0.01f)
        assertEquals(BrandTeal.red, border.red, 0.01f)
    }

    @Test
    fun `active fill keeps translucent wash`() {
        val fill = NpReactionChrome.activeFill(Color(0xFFE84040))
        assertEquals(0.18f, fill.alpha, 0.01f)
    }
}
