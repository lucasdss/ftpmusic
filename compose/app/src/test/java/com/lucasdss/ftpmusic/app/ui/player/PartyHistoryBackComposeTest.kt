package com.lucasdss.ftpmusic.app.ui.player

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.lucasdss.ftpmusic.app.party.PartyHistoryDetail
import com.lucasdss.ftpmusic.app.party.PartyHistorySummary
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
class PartyHistoryBackComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `system back on history detail returns to list`() {
        var backToList = false
        val detail = PartyHistoryDetail(
            summary = PartyHistorySummary(
                id = "h1",
                sessionId = "s1",
                joinCode = "ABCD",
                endedAt = "2026-12-03T12:00:00Z",
                memberCount = 2,
                playedCount = 1,
                suggestCount = 0,
            ),
        )
        lateinit var dispatcher: OnBackPressedDispatcher
        composeRule.setContent {
            BackOwner { d ->
                dispatcher = d
                PartyHistoryContent(
                    items = emptyList(),
                    detail = detail,
                    loading = false,
                    error = null,
                    onOpen = {},
                    onBackToList = { backToList = true },
                )
            }
        }
        composeRule.onNodeWithTag("party_history_back").assertExists()
        composeRule.runOnIdle { dispatcher.onBackPressed() }
        composeRule.waitForIdle()
        assertTrue("Back must invoke onBackToList", backToList)
    }
}

@Composable
private fun BackOwner(content: @Composable (OnBackPressedDispatcher) -> Unit) {
    val owner = remember {
        object : OnBackPressedDispatcherOwner, LifecycleOwner {
            private val registry = LifecycleRegistry(this).apply {
                currentState = Lifecycle.State.RESUMED
            }
            override val lifecycle: Lifecycle = registry
            override val onBackPressedDispatcher = OnBackPressedDispatcher()
        }
    }
    CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides owner) {
        content(owner.onBackPressedDispatcher)
    }
}
