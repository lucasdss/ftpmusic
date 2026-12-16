package com.lucasdss.ftpmusic.app.ui.components

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.data.cover.CollectionCoverPackOrder
import com.lucasdss.ftpmusic.app.data.cover.DefaultCollectionCoverCatalog
import com.lucasdss.ftpmusic.app.ui.FtpmusicTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Harness for cover-edit gallery highlight/order without Hilt
 * [CollectionCoverEditSheet] (same helpers the sheet uses).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp-mdpi")
class CollectionCoverGalleryLiveFlipComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `classic then noir live flip reorders gallery thumbs and highlight`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val catalog = DefaultCollectionCoverCatalog(context)
        var activePack by mutableStateOf("classic")
        var firstPackId: String? = null
        var highlightId: String? = null

        composeRule.setContent {
            FtpmusicTheme(themeId = activePack) {
                GalleryStripHarness(
                    catalog = catalog,
                    activePack = activePack,
                    onSnapshot = { first, highlight ->
                        firstPackId = first
                        highlightId = highlight
                    },
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals("anime", highlightId)
        assertEquals("anime", firstPackId)
        composeRule.onNodeWithTag("gallery_thumb_anime").assertIsDisplayed()
        composeRule.onNodeWithTag("gallery_highlight_anime").assertIsDisplayed()

        activePack = "noir"
        composeRule.waitForIdle()
        assertEquals("noir", highlightId)
        assertEquals("noir", firstPackId)
        composeRule.onNodeWithTag("gallery_thumb_noir").assertIsDisplayed()
        composeRule.onNodeWithTag("gallery_highlight_noir").assertIsDisplayed()
    }
}

@Composable
private fun GalleryStripHarness(
    catalog: DefaultCollectionCoverCatalog,
    activePack: String,
    onSnapshot: (firstPackId: String?, highlightPackId: String) -> Unit,
) {
    val galleryPacks = remember(catalog) { catalog.packsWithOwnCoverAssets() }
    val highlightPackId = remember(activePack, galleryPacks) {
        CollectionCoverPackOrder.galleryHighlightPackId(
            activePackId = activePack,
            galleryPackIds = galleryPacks.map { it.id },
            coverAssetPackId = catalog::coverAssetPackId,
        )
    }
    val thumbs = remember(activePack, galleryPacks, highlightPackId) {
        CollectionCoverPackOrder.orderedThumbs(
            packs = galleryPacks,
            activePackId = highlightPackId,
            resolveAsset = { packId ->
                "collection_defaults/$packId/mixes/default.webp"
            },
        )
    }
    SideEffect {
        onSnapshot(thumbs.firstOrNull()?.packId, highlightPackId)
    }
    Row {
        thumbs.forEach { thumb ->
            val highlighted = thumb.packId == highlightPackId
            Box(
                Modifier
                    .size(48.dp)
                    .then(
                        if (highlighted) {
                            Modifier.border(
                                2.dp,
                                MaterialTheme.colorScheme.primary,
                                RoundedCornerShape(8.dp),
                            )
                        } else {
                            Modifier
                        },
                    )
                    .background(Color.DarkGray, RoundedCornerShape(8.dp))
                    .testTag("gallery_thumb_${thumb.packId}"),
            )
            if (highlighted) {
                Box(
                    Modifier
                        .size(4.dp)
                        .background(MaterialTheme.colorScheme.primary)
                        .testTag("gallery_highlight_${thumb.packId}"),
                )
            }
        }
    }
}
