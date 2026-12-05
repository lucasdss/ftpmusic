package com.lucasdss.ftpmusic.app.ui.artist

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistBioUiTest {
    @Test
    fun `about hidden when no bio and no rating`() {
        assertFalse(ArtistBioUi.shouldShowAbout(null, null))
        assertFalse(ArtistBioUi.shouldShowAbout("", null))
        assertFalse(ArtistBioUi.shouldShowAbout("   ", null))
    }

    @Test
    fun `about shown when bio present`() {
        assertTrue(ArtistBioUi.shouldShowAbout("A short bio.", null))
    }

    @Test
    fun `about shown when rating present without bio`() {
        assertTrue(ArtistBioUi.shouldShowAbout(null, 4.2))
        assertTrue(ArtistBioUi.shouldShowAbout("", 4.2))
    }

    @Test
    fun `about shown when both bio and rating present`() {
        assertTrue(ArtistBioUi.shouldShowAbout("Bio text", 3.8))
    }
}
