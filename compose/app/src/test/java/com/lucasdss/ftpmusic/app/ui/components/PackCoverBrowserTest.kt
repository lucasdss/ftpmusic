package com.lucasdss.ftpmusic.app.ui.components

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.luminance
import com.lucasdss.ftpmusic.app.data.cover.DefaultCollectionCoverCatalog
import com.lucasdss.ftpmusic.app.ui.FtpmusicTheme
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.ThemeCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp-mdpi")
class PackCoverBrowserTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `pack asset label is a spoken kind and sentence-case name`() {
        assertEquals(
            "Genre, Thrash metal",
            packAssetContentDescription("genres", "thrash-metal.webp"),
        )
        assertEquals(
            "Mix, Soul mix",
            packAssetContentDescription("mixes", "soul_mix.webp"),
        )
        assertEquals(
            "Playlist, Unstoppable rock anthems",
            packAssetContentDescription("playlists", "unstoppable-rock-anthems.webp"),
        )
        assertEquals("Playlist, Default", packAssetContentDescription("playlists", "default.webp"))
        assertEquals("Stills, Foo bar", packAssetContentDescription("stills", "foo-bar.webp"))
        assertEquals("Genre", packAssetContentDescription("genres", ".webp"))
        assertEquals("Genre", packAssetContentDescription("genres", "---.webp"))
        assertEquals("My folder, Rock", packAssetContentDescription("my-folder", "  ROCK .webp"))
    }

    @Test
    fun `pack browse stays on the spinner until the selected pack is stored`() {
        assertFalse(packBrowseIsLoading(selectedPackId = null, loadedPackId = null))
        assertTrue(packBrowseIsLoading(selectedPackId = "anime", loadedPackId = null))
        assertFalse(packBrowseIsLoading(selectedPackId = "anime", loadedPackId = "anime"))
        assertTrue(packBrowseIsLoading(selectedPackId = "noir", loadedPackId = "anime"))
        assertFalse(packBrowseIsLoading(selectedPackId = null, loadedPackId = "anime"))
        // classic aliases anime assets but browse loading keys on the selected pack id
        assertTrue(packBrowseIsLoading(selectedPackId = "classic", loadedPackId = "anime"))
        assertFalse(packBrowseIsLoading(selectedPackId = "classic", loadedPackId = "classic"))
    }

    @Test
    fun `gallery thumb border uses secondary when primary is near white`() {
        val noirPrimary = Color(0xFFE8E8F0)
        val noirSecondary = Color(0xFFAAAAAA)
        val unselected = Color(0xFF888888)
        assertEquals(
            noirSecondary,
            galleryThumbBorderColor(
                highlighted = true,
                primary = noirPrimary,
                secondary = noirSecondary,
                unselected = unselected,
            ),
        )
        assertEquals(
            unselected,
            galleryThumbBorderColor(
                highlighted = false,
                primary = noirPrimary,
                secondary = noirSecondary,
                unselected = unselected,
            ),
        )
        val classicPrimary = Color(0xFF00C8B4)
        assertEquals(
            classicPrimary,
            galleryThumbBorderColor(
                highlighted = true,
                primary = classicPrimary,
                secondary = Color(0xFFB040E8),
                unselected = unselected,
            ),
        )
        // Futuristic cyan (L≈0.63) also crosses the 0.6 threshold → secondary magenta.
        val futuristicPrimary = Color(0xFF00E5FF)
        val futuristicSecondary = Color(0xFFE040FF)
        assertEquals(
            futuristicSecondary,
            galleryThumbBorderColor(
                highlighted = true,
                primary = futuristicPrimary,
                secondary = futuristicSecondary,
                unselected = unselected,
            ),
        )
        // Threshold is strictly greater than 0.6 — L<=0.6 keeps primary.
        var atOrBelow = Color.Black
        var justOver = Color.White
        for (i in 0..255) {
            val v = i / 255f
            val grey = Color(v, v, v)
            val lum = grey.luminance()
            if (lum <= 0.6f) atOrBelow = grey
            if (lum > 0.6f && justOver == Color.White) justOver = grey
        }
        assertTrue(atOrBelow.luminance() <= 0.6f)
        assertTrue(justOver.luminance() > 0.6f)
        assertEquals(
            atOrBelow,
            galleryThumbBorderColor(
                highlighted = true,
                primary = atOrBelow,
                secondary = noirSecondary,
                unselected = unselected,
            ),
        )
        assertEquals(
            noirSecondary,
            galleryThumbBorderColor(
                highlighted = true,
                primary = justOver,
                secondary = noirSecondary,
                unselected = unselected,
            ),
        )
    }

    @Test
    fun `pack gallery cells are larger than a thumbnail`() {
        val thrash = DefaultCollectionCoverCatalog.PackAsset(
            packId = "anime",
            folder = "genres",
            fileName = "thrash-metal.webp",
            assetPath = "collection_defaults/anime/genres/thrash-metal.webp",
        )
        val rock = thrash.copy(
            fileName = "rock.webp",
            assetPath = "collection_defaults/anime/genres/rock.webp",
        )
        composeRule.setContent {
            Box(Modifier.width(360.dp).height(640.dp)) {
                PackCoverBrowser(
                    packLabel = "Anime",
                    loading = false,
                    assets = listOf(thrash, rock),
                    imageData = { it.assetPath },
                    onBack = {},
                    onPick = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("collection_cover_pack_browser").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("genres/thrash-metal.webp").assertDoesNotExist()
        val thrashBounds = composeRule
            .onNodeWithContentDescription("Genre, Thrash metal")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val rockBounds = composeRule
            .onNodeWithContentDescription("Genre, Rock")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val cellWidth = thrashBounds.right - thrashBounds.left
        val cellHeight = thrashBounds.bottom - thrashBounds.top
        assertTrue("cell width $cellWidth should exceed 120.dp", cellWidth > 120.dp)
        assertTrue("cell width $cellWidth should stay under 220.dp", cellWidth < 220.dp)
        assertTrue("cell height $cellHeight should exceed 120.dp", cellHeight > 120.dp)
        assertEquals(thrashBounds.top.value, rockBounds.top.value, 1f)
        assertTrue(rockBounds.left > thrashBounds.right)
    }

    @Test
    fun `empty pack explains that there is nothing to pick`() {
        // Wrap FtpmusicTheme so empty copy reads LocalFtpColors.muted (not only Classic default).
        var providedMuted: Color? = null
        composeRule.setContent {
            FtpmusicTheme(themeId = "noir") {
                providedMuted = LocalFtpColors.current.muted
                Box(Modifier.width(360.dp).height(640.dp)) {
                    PackCoverBrowser(
                        packLabel = "Noir",
                        loading = false,
                        assets = emptyList(),
                        imageData = { it.assetPath },
                        onBack = {},
                        onPick = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        composeRule.onNodeWithText("No images in this pack").assertIsDisplayed()
        composeRule.onNodeWithTag("collection_cover_pack_browser").assertDoesNotExist()
        assertEquals(ThemeCatalog.colors("noir").muted, providedMuted)
    }

    @Test
    fun `empty pack under watercolor provides themed muted`() {
        var providedMuted: Color? = null
        composeRule.setContent {
            FtpmusicTheme(themeId = "watercolor") {
                providedMuted = LocalFtpColors.current.muted
                Box(Modifier.width(360.dp).height(640.dp)) {
                    PackCoverBrowser(
                        packLabel = "Watercolor",
                        loading = false,
                        assets = emptyList(),
                        imageData = { it.assetPath },
                        onBack = {},
                        onPick = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        composeRule.onNodeWithText("No images in this pack").assertIsDisplayed()
        assertEquals(ThemeCatalog.colors("watercolor").muted, providedMuted)
        assertTrue(providedMuted != ThemeCatalog.colors("classic").muted)
    }

    @Test
    fun `loading hides an empty or stale asset list`() {
        val stale = DefaultCollectionCoverCatalog.PackAsset(
            packId = "anime",
            folder = "genres",
            fileName = "rock.webp",
            assetPath = "collection_defaults/anime/genres/rock.webp",
        )
        composeRule.setContent {
            Box(Modifier.width(360.dp).height(640.dp)) {
                PackCoverBrowser(
                    packLabel = "Anime",
                    loading = true,
                    assets = listOf(stale),
                    imageData = { it.assetPath },
                    onBack = {},
                    onPick = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.onNodeWithText("No images in this pack").assertDoesNotExist()
        composeRule.onNodeWithTag("collection_cover_pack_browser").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Genre, Rock").assertDoesNotExist()
        composeRule.onNodeWithTag("collection_cover_pack_back").assertIsDisplayed()
    }

    @Test
    fun `tap applies the asset path and back leaves the pack`() {
        val thrash = DefaultCollectionCoverCatalog.PackAsset(
            packId = "anime",
            folder = "genres",
            fileName = "thrash-metal.webp",
            assetPath = "collection_defaults/anime/genres/thrash-metal.webp",
        )
        var picked: String? = null
        var backed = false
        composeRule.setContent {
            Box(Modifier.width(360.dp).height(640.dp)) {
                PackCoverBrowser(
                    packLabel = "Anime",
                    loading = false,
                    assets = listOf(thrash),
                    imageData = { it.assetPath },
                    onBack = { backed = true },
                    onPick = { picked = it },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.onNodeWithContentDescription("Genre, Thrash metal").performClick()
        assertEquals(thrash.assetPath, picked)
        composeRule.onNodeWithTag("collection_cover_pack_back").performClick()
        assertTrue(backed)
    }

    @Test
    fun `sheet gallery lays out and back returns to the source list`() {
        composeRule.setContent {
            PackGallerySheetHarness()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("From albums").assertIsDisplayed()
        composeRule.onNodeWithText("Open Anime").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("collection_cover_pack_browser").assertIsDisplayed()
        composeRule.onNodeWithText("From albums").assertDoesNotExist()
        val bounds = composeRule
            .onNodeWithContentDescription("Genre, Thrash metal")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue(bounds.right - bounds.left > 120.dp)
        composeRule.onNodeWithTag("collection_cover_pack_back").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("From albums").assertIsDisplayed()
        composeRule.onNodeWithTag("collection_cover_pack_browser").assertDoesNotExist()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PackGallerySheetHarness() {
    var packId by remember { mutableStateOf<String?>(null) }
    val sheetState = rememberModalBottomSheetState()
    val thrash = DefaultCollectionCoverCatalog.PackAsset(
        packId = "anime",
        folder = "genres",
        fileName = "thrash-metal.webp",
        assetPath = "collection_defaults/anime/genres/thrash-metal.webp",
    )
    val rock = thrash.copy(
        fileName = "rock.webp",
        assetPath = "collection_defaults/anime/genres/rock.webp",
    )
    ModalBottomSheet(onDismissRequest = {}, sheetState = sheetState) {
        Column(
            Modifier.then(if (packId != null) Modifier.fillMaxHeight() else Modifier),
        ) {
            if (packId != null) {
                PackCoverBrowser(
                    packLabel = "Anime",
                    loading = false,
                    assets = listOf(thrash, rock),
                    imageData = { it.assetPath },
                    onBack = { packId = null },
                    onPick = {},
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            } else {
                Text(
                    "Open Anime",
                    modifier = Modifier.clickable { packId = "anime" },
                )
                Text("From albums")
            }
        }
    }
}
