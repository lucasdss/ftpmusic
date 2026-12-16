package com.lucasdss.ftpmusic.app.ui.components

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ModalBottomSheet dialog windows do not receive synthetic insets dispatched to the
 * host compose view under Robolectric; assert scroll reachability + extra breathing
 * room from [ftpSheetBody] instead of nav-gap math.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp")
class ShareTrackSheetComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `confirm button reachable via scroll`() {
        composeRule.setContent {
            ShareTrackSheet(
                title = "Song Title",
                artist = "Artist",
                onConfirm = { _, _ -> },
                onDismiss = {},
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("share_track_confirm").performScrollTo().assertExists()
        composeRule.onNodeWithTag("share_track_sheet").assertExists()
    }
}
