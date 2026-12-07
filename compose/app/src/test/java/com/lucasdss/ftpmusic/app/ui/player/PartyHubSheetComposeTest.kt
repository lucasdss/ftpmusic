package com.lucasdss.ftpmusic.app.ui.player

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PartyHubSheetComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `invite footer End Party invokes callback`() {
        var ended = false
        composeRule.setContent {
            PartyHubFooter(
                tab = PartyHubTab.Invite,
                onEndParty = { ended = true },
                onDismiss = {},
            )
        }
        composeRule.onNodeWithTag("party_hub_end").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("party_hub_done").assertDoesNotExist()
        assertTrue(ended)
    }

    @Test
    fun `people footer Done dismisses`() {
        var dismissed = false
        composeRule.setContent {
            PartyHubFooter(
                tab = PartyHubTab.People,
                onEndParty = {},
                onDismiss = { dismissed = true },
            )
        }
        composeRule.onNodeWithTag("party_hub_done").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("party_hub_end").assertDoesNotExist()
        assertTrue(dismissed)
    }
}
