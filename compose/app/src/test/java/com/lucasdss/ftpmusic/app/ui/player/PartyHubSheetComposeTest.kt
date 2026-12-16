package com.lucasdss.ftpmusic.app.ui.player

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.lucasdss.ftpmusic.app.party.PartyListeningMode
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp")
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

    @Test
    fun `hub sheet renders invite footer End Party`() {
        composeRule.setContent {
            PartyHubSheet(
                tab = PartyHubTab.Invite,
                onTabChange = {},
                spaUrl = "https://music.example/party/abc",
                joinCode = "AB12",
                listeningMode = PartyListeningMode.HostSpeaker,
                members = emptyList(),
                pendingSuggestions = emptyList(),
                resolvedSuggestions = emptyList(),
                historyItems = emptyList(),
                historyDetail = null,
                historyLoading = false,
                historyError = null,
                onCopy = {},
                onShare = {},
                onResolveSuggestion = { _, _ -> },
                onOpenHistoryDetail = {},
                onBackHistoryList = {},
                onEndParty = {},
                onDismiss = {},
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("party_hub_sheet").assertExists()
        composeRule.onNodeWithTag("party_hub_end").assertExists()
    }
}
