package com.lucasdss.ftpmusic.app.data.cover

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.ui.ThemeCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ThemeChromeCatalogTest {

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `blank and unknown pack ids normalize to classic`() {
        assertEquals("classic", ThemeChromeCatalog.normalizePackId(""))
        assertEquals("classic", ThemeChromeCatalog.normalizePackId("   "))
        assertEquals("classic", ThemeChromeCatalog.normalizePackId("unknown-pack"))
    }

    @Test
    fun `classic logo path differs from anime`() {
        assertEquals("theme_chrome/classic/logo.webp", ThemeChromeCatalog.logoPath("classic"))
        assertEquals("theme_chrome/anime/logo.webp", ThemeChromeCatalog.logoPath("anime"))
        assertNotEquals(
            ThemeChromeCatalog.logoPath("classic"),
            ThemeChromeCatalog.logoPath("anime"),
        )
        assertNotEquals(
            ThemeChromeCatalog.surpriseMePath("classic"),
            ThemeChromeCatalog.surpriseMePath("anime"),
        )
    }

    @Test
    fun `every ThemeCatalog id has logo and surprise chrome assets`() {
        for (id in ThemeCatalog.knownIds()) {
            assertTrue(
                "missing chrome assets for $id",
                ThemeChromeCatalog.hasChromeAssets(context, id),
            )
        }
    }

    @Test
    fun `assetUri prefixes android_asset`() {
        assertEquals(
            "file:///android_asset/theme_chrome/noir/logo.webp",
            ThemeChromeCatalog.logoUri("noir"),
        )
        assertEquals(
            "file:///android_asset/theme_chrome/vintage/surprise_me.webp",
            ThemeChromeCatalog.surpriseMeUri("vintage"),
        )
    }

    @Test
    fun `classic chrome is not remapped through cover alias`() {
        // Cover catalog aliases classic→anime; chrome must stay classic.
        assertTrue(ThemeChromeCatalog.logoPath("classic").contains("/classic/"))
        assertFalse(ThemeChromeCatalog.logoPath("classic").contains("/anime/"))
    }
}
