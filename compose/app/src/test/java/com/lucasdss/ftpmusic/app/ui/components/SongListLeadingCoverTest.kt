package com.lucasdss.ftpmusic.app.ui.components

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** ADR-0189: mixed-list leading cover / EQ slot. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp")
class SongListLeadingCoverTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `active row shows eq bars not fallback`() {
        composeRule.setContent {
            SongListLeadingCover(
                coverUrl = null,
                isActive = true,
                contentDescription = "Track",
            )
        }
        composeRule.onNodeWithTag("song_list_leading_cover").assertIsDisplayed()
        composeRule.onNodeWithTag("song_list_leading_eq").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("song_list_leading_fallback").assertDoesNotExist()
    }

    @Test
    fun `inactive without cover shows music note fallback`() {
        composeRule.setContent {
            SongListLeadingCover(
                coverUrl = null,
                isActive = false,
                contentDescription = "Track",
            )
        }
        composeRule.onNodeWithTag("song_list_leading_cover").assertIsDisplayed()
        composeRule.onNodeWithTag("song_list_leading_eq").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("song_list_leading_fallback").assertIsDisplayed()
    }

    @Test
    fun `inactive with cover uses content description`() {
        composeRule.setContent {
            SongListLeadingCover(
                coverUrl = "https://example.test/cover.jpg",
                isActive = false,
                contentDescription = "Album Cover",
            )
        }
        composeRule.onNodeWithTag("song_list_leading_cover").assertIsDisplayed()
        composeRule.onNodeWithTag("song_list_leading_eq").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("song_list_leading_fallback").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Album Cover").assertIsDisplayed()
    }
}
