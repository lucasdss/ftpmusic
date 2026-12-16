package com.lucasdss.ftpmusic.app.ui

import android.app.Application
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Validates [ftpSheetBody] clears synthetic navigation-bar insets (main window)
 * and that tall sheet bodies remain scrollable to the last action.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp")
class SheetInsetsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun ftpSheetBody_appliesWithoutCrash() {
        composeRule.setContent {
            Column(
                Modifier
                    .fillMaxWidth()
                    .ftpSheetBody()
                    .testTag("sheet_body"),
            ) {
                Text("sheet body", modifier = Modifier.testTag("sheet_child"))
            }
        }
        composeRule.onNodeWithTag("sheet_body").assertIsDisplayed()
        composeRule.onNodeWithTag("sheet_child").assertIsDisplayed()
    }

    @Test
    fun ftpSheetBody_clearsSyntheticNavigationBar() {
        val barPx = 200
        val observed = intArrayOf(0, 0)
        var composeView: View? = null
        try {
            composeRule.setContent {
                SystemBarProbe(observed) { composeView = it }
                Box(Modifier.fillMaxSize()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .ftpSheetBody()
                            .testTag("sheet_body"),
                    ) {
                        Spacer(Modifier.weight(1f))
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .testTag("last_row"),
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            composeRule.runOnIdle {
                ViewCompat.dispatchApplyWindowInsets(
                    composeView!!,
                    systemBars(statusTop = 0, navBottom = barPx),
                )
            }
            composeRule.waitForIdle()

            val navDp = with(composeRule.density) { observed[1].toDp() }
            assertTrue("navigation inset was not applied (bottom=${observed[1]})", navDp > 48.dp)

            val screenBottom = with(composeRule.density) { 800.dp.toPx() }
            val rowBottom = composeRule.onNodeWithTag("last_row").fetchSemanticsNode().boundsInRoot.bottom
            val gap = with(composeRule.density) { (screenBottom - rowBottom).toDp() }
            // navigationBarsPadding + spacing3XL (~32dp adaptive)
            assertTrue(
                "last row gap $gap does not clear nav $navDp (+ breathing room)",
                gap >= navDp + 24.dp,
            )
            assertTrue(
                "last row gap $gap looks like double-consumed nav ($navDp)",
                gap < navDp * 2 + 48.dp,
            )
        } finally {
            composeView?.let { view ->
                composeRule.runOnIdle {
                    ViewCompat.dispatchApplyWindowInsets(view, systemBars(statusTop = 0, navBottom = 0))
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun ftpSheetBody_modalSheet_lastActionReachableViaScroll() {
        composeRule.setContent {
            ModalBottomSheet(onDismissRequest = {}) {
                Column(
                    Modifier
                        .ftpSheetBody()
                        .verticalScroll(rememberScrollState())
                        .testTag("sheet_scroll_body"),
                ) {
                    repeat(24) { i ->
                        Text(
                            "Action $i",
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("action_$i"),
                        )
                    }
                    Text(
                        "Delete Playlist",
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("sheet_last_action"),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        // ModalBottomSheet often fails assertIsDisplayed under Robolectric; existence + scroll is enough.
        composeRule.onNodeWithTag("sheet_last_action").performScrollTo().assertExists()
        composeRule.onNodeWithText("Delete Playlist").assertExists()
    }
}

@Composable
private fun SystemBarProbe(observed: IntArray, onView: (View) -> Unit) {
    val density = LocalDensity.current
    onView(LocalView.current)
    observed[0] = WindowInsets.statusBars.getTop(density)
    observed[1] = WindowInsets.navigationBars.getBottom(density)
}

private fun systemBars(statusTop: Int, navBottom: Int): WindowInsetsCompat {
    val platform = android.view.WindowInsets.Builder()
        .setInsets(
            android.view.WindowInsets.Type.statusBars(),
            android.graphics.Insets.of(0, statusTop, 0, 0),
        )
        .setInsets(
            android.view.WindowInsets.Type.navigationBars(),
            android.graphics.Insets.of(0, 0, 0, navBottom),
        )
        .build()
    return WindowInsetsCompat.toWindowInsetsCompat(platform)
}
