package com.lucasdss.ftpmusic.app.ui.components

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import com.lucasdss.ftpmusic.app.ui.issues.AppIssue
import com.lucasdss.ftpmusic.app.ui.issues.AppIssueAction
import com.lucasdss.ftpmusic.app.ui.issues.AppIssueKind
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ModalBottomSheet dialog windows do not receive synthetic insets under Robolectric;
 * assert tall issue lists can scroll to the last action.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp")
class IssueStatusSheetComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `last issue action reachable via scroll`() {
        val issues = (1..6).map { i ->
            AppIssue(
                id = "issue_$i",
                kind = AppIssueKind.PLAYBACK_ERROR,
                title = "Playback issue $i",
                body = "Detail body for issue $i that wraps a bit.",
                action = AppIssueAction.DismissPlaybackError,
            )
        }
        composeRule.setContent {
            IssueStatusSheet(
                issues = issues,
                onDismiss = {},
                onAction = { _, _ -> },
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("issue_status_sheet").assertExists()
        composeRule.onNodeWithTag("issue_status_action_issue_6").performScrollTo().assertExists()
    }
}
