package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun `dominant axis prefers larger absolute component`() {
        assertTrue(dominantAxisIsVertical(10f, 20f))
        assertFalse(dominantAxisIsVertical(20f, 10f))
    }

    @Test
    fun `axis claim waits for touch slop then locks`() {
        assertNull(shouldClaimVerticalDismiss(Offset(4f, 5f), touchSlop = 18f))
        assertTrue(shouldClaimVerticalDismiss(Offset(5f, 30f), touchSlop = 18f) == true)
        assertTrue(shouldClaimVerticalDismiss(Offset(30f, 5f), touchSlop = 18f) == false)
    }

    @Test
    fun `NP drag disabled while queue lyrics or share open`() {
        assertTrue(npDragDismissEnabled(showQueue = false, showLyrics = false, showShareTrack = false))
        assertFalse(npDragDismissEnabled(showQueue = true, showLyrics = false, showShareTrack = false))
        assertFalse(npDragDismissEnabled(showQueue = false, showLyrics = true, showShareTrack = false))
        assertFalse(npDragDismissEnabled(showQueue = false, showLyrics = false, showShareTrack = true))
    }
}
