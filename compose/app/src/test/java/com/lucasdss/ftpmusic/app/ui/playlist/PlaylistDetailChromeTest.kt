package com.lucasdss.ftpmusic.app.ui.playlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistDetailChromeTest {
    @Test
    fun `B4-2 empty playlist still shows overflow`() {
        assertTrue(PlaylistDetailChrome.showOverflowMenu(0))
        assertTrue(PlaylistDetailChrome.showOverflowMenu(12))
    }

    @Test
    fun `play shuffle only when tracks present`() {
        assertFalse(PlaylistDetailChrome.showPlayShuffle(0))
        assertTrue(PlaylistDetailChrome.showPlayShuffle(1))
    }

    @Test
    fun `visibility action shown for blank owner or matching username`() {
        assertTrue(PlaylistDetailChrome.showVisibilityAction(null, "user"))
        assertTrue(PlaylistDetailChrome.showVisibilityAction("", "user"))
        assertTrue(PlaylistDetailChrome.showVisibilityAction("  ", "user"))
        assertTrue(PlaylistDetailChrome.showVisibilityAction("User", "user"))
        assertFalse(PlaylistDetailChrome.showVisibilityAction("other", "user"))
    }

    @Test
    fun `visibility labels flip with public state`() {
        assertEquals("Make public", PlaylistDetailChrome.visibilityActionLabel(false))
        assertEquals("Make private", PlaylistDetailChrome.visibilityActionLabel(true))
    }

    @Test
    fun `detail subtitle appends Public badge`() {
        assertEquals("12 tracks", PlaylistDetailChrome.detailSubtitle(12, false))
        assertEquals("12 tracks · Public", PlaylistDetailChrome.detailSubtitle(12, true))
    }
}
