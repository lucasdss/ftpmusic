package com.lucasdss.ftpmusic.app.ui.library

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Regression tests for the shared Add from Server picker (no nested lazy scroll). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp")
class ServerPlaylistImportSheetComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `non empty server playlists render and scroll without nested scroll crash`() {
        val playlists = (1..20).map { i ->
            PlaylistView(id = "pl-$i", name = "Server Playlist $i", trackCount = i)
        }
        var imported: PlaylistView? = null
        composeRule.setContent {
            ServerPlaylistImportSheet(
                state = ServerPlaylistPickerState.Ready(playlists),
                onImport = { imported = it },
                onRetry = {},
                onDismiss = {},
            )
        }

        composeRule.onNodeWithText("Server Playlist 1").assertIsDisplayed()
        composeRule.onNodeWithText("Server Playlist 20").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Server Playlist 1").performScrollTo().performClick()
        assertEquals("pl-1", imported?.id)
    }

    @Test
    fun `empty ready state shows empty copy`() {
        composeRule.setContent {
            ServerPlaylistImportSheet(
                state = ServerPlaylistPickerState.Ready(emptyList()),
                onImport = {},
                onRetry = {},
                onDismiss = {},
                emptyMessage = "All playlists already imported",
            )
        }
        composeRule.onNodeWithText("All playlists already imported").assertIsDisplayed()
    }

    @Test
    fun `failed state shows retry and invokes callback`() {
        var retried = false
        composeRule.setContent {
            ServerPlaylistImportSheet(
                state = ServerPlaylistPickerState.Failed("Couldn't load playlists from server"),
                onImport = {},
                onRetry = { retried = true },
                onDismiss = {},
            )
        }
        composeRule.onNodeWithText("Couldn't load playlists from server").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").performClick()
        assertEquals(true, retried)
    }

    @Test
    fun `loading state does not show empty copy`() {
        composeRule.setContent {
            ServerPlaylistImportSheet(
                state = ServerPlaylistPickerState.Loading,
                onImport = {},
                onRetry = {},
                onDismiss = {},
            )
        }
        composeRule.onNodeWithText("No playlists found on server").assertDoesNotExist()
    }
}
