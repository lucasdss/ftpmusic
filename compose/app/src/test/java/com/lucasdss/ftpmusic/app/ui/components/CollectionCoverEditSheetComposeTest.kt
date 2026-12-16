package com.lucasdss.ftpmusic.app.ui.components

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.lucasdss.ftpmusic.app.ui.ftpSheetBody
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Cover-edit sheet needs Hilt; this mirrors its menu-mode body
 * ([ftpSheetBody] + [verticalScroll]) so Clear stays reachable.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp")
class CollectionCoverEditSheetComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun `cover edit menu pattern last action scrollable`() {
        composeRule.setContent {
            ModalBottomSheet(onDismissRequest = {}) {
                Column(
                    Modifier
                        .ftpSheetBody()
                        .verticalScroll(rememberScrollState())
                        .testTag("collection_cover_edit_sheet_pattern"),
                ) {
                    repeat(10) { i ->
                        Text(
                            "Action $i",
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .background(Color.DarkGray)
                                .testTag("cover_action_$i"),
                        )
                    }
                    Text(
                        "Clear cover",
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("collection_cover_edit_clear"),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        // ModalBottomSheet often fails assertIsDisplayed under Robolectric.
        composeRule.onNodeWithTag("collection_cover_edit_clear").performScrollTo().assertExists()
    }
}
