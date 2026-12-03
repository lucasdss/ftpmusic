package com.lucasdss.ftpmusic.app.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure dismiss-threshold helpers shared by NP / Queue / Lyrics (ADR-0063). */
class PlayerDismissTest {

    @Test
    fun `vertical drag past threshold dismisses`() {
        assertTrue(shouldDismissVerticalDrag(49f, 48f))
        assertTrue(shouldDismissVerticalDrag(100f, 48f))
    }

    @Test
    fun `vertical drag at or below threshold keeps surface`() {
        assertFalse(shouldDismissVerticalDrag(48f, 48f))
        assertFalse(shouldDismissVerticalDrag(0f, 48f))
        assertFalse(shouldDismissVerticalDrag(47.9f, 48f))
    }

    @Test
    fun `sheet fraction below midpoint closes`() {
        assertTrue(shouldCloseSheetFraction(0.49f))
        assertTrue(shouldCloseSheetFraction(0f))
    }

    @Test
    fun `sheet fraction at or above midpoint stays open`() {
        assertFalse(shouldCloseSheetFraction(0.5f))
        assertFalse(shouldCloseSheetFraction(1f))
    }
}
