package com.lucasdss.ftpmusic.app.ui.player

import android.app.Application
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.DevicesOther
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Usb
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import com.lucasdss.ftpmusic.app.playback.eq.EqualizerController
import com.lucasdss.ftpmusic.app.ui.FtpmusicTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h2000dp")
class EqualizerSheetComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun resetEq() {
        EqualizerController.resetForTests(RuntimeEnvironment.getApplication())
    }

    private fun setContentBody(scrollable: Boolean = false) {
        composeRule.setContent {
            FtpmusicTheme {
                val base = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .testTag("equalizer_sheet")
                EqualizerSheetContent(
                    if (scrollable) {
                        base.verticalScroll(rememberScrollState())
                    } else {
                        base
                    },
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `equalizerOutputIcon maps every route kind`() {
        assertEquals(
            Icons.Default.Equalizer,
            equalizerOutputIcon(EqualizerController.OutputRouteKind.Default),
        )
        assertEquals(
            Icons.Default.Speaker,
            equalizerOutputIcon(EqualizerController.OutputRouteKind.Speaker),
        )
        assertEquals(
            Icons.Default.Headphones,
            equalizerOutputIcon(EqualizerController.OutputRouteKind.Wired),
        )
        assertEquals(
            Icons.Default.Bluetooth,
            equalizerOutputIcon(EqualizerController.OutputRouteKind.Bluetooth),
        )
        assertEquals(
            Icons.Default.Usb,
            equalizerOutputIcon(EqualizerController.OutputRouteKind.Usb),
        )
        assertEquals(
            Icons.Default.DevicesOther,
            equalizerOutputIcon(EqualizerController.OutputRouteKind.Other),
        )
    }

    @Test
    fun `sheet shows output icon bands before save and delete uses Delete glyph`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.setEnabled(ctx, true)
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS)
        EqualizerController.saveNamedPreset(ctx, "Car")
        EqualizerController.onOutputChanged(ctx, EqualizerController.OUTPUT_SPEAKER)

        setContentBody()

        composeRule.onNodeWithTag("equalizer_sheet").assertExists()
        composeRule.onNodeWithTag("equalizer_output_icon").assertExists()
        composeRule.onNodeWithTag("equalizer_bands").assertExists()
        composeRule.onNodeWithTag("equalizer_save_section").assertExists()

        // Composition/layout order: bands Column precedes save section in the sheet tree.
        fun collectTags(node: androidx.compose.ui.semantics.SemanticsNode): List<String> {
            val self = node.config.getOrNull(SemanticsProperties.TestTag)
            val kids = node.children.flatMap { collectTags(it) }
            return if (self != null) listOf(self) + kids else kids
        }
        val tags = collectTags(
            composeRule.onNodeWithTag("equalizer_sheet").fetchSemanticsNode(),
        )
        val bandsIdx = tags.indexOf("equalizer_bands")
        val saveIdx = tags.indexOf("equalizer_save_section")
        assertTrue("equalizer_bands missing in $tags", bandsIdx >= 0)
        assertTrue("equalizer_save_section missing in $tags", saveIdx >= 0)
        assertTrue(
            "bands ($bandsIdx) must precede save ($saveIdx) in $tags",
            bandsIdx < saveIdx,
        )

        composeRule.onNodeWithTag("equalizer_delete_Car").assertExists()
        composeRule.onNodeWithTag("equalizer_delete_icon_Car", useUnmergedTree = true)
            .assertExists()
    }

    @Test
    fun `builtin preset chip applies bass curve`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.setEnabled(ctx, true)
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.FLAT)

        setContentBody()
        composeRule.onNodeWithTag("equalizer_preset_bass").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(EqualizerController.matchesPreset(EqualizerController.Preset.BASS))
        assertTrue(EqualizerController.bandsSnapshot()[0] > 0f)
    }

    @Test
    fun `save named preset then delete removes it`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.setEnabled(ctx, true)
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.TREBLE)

        setContentBody(scrollable = true)
        composeRule.onNodeWithTag("equalizer_preset_name")
            .performScrollTo()
            .performTextInput("Desk")
        composeRule.onNodeWithTag("equalizer_save_preset").performClick()
        composeRule.waitForIdle()
        assertTrue(EqualizerController.namedPresetNames().contains("Desk"))

        composeRule.onNodeWithTag("equalizer_delete_Desk").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(EqualizerController.namedPresetNames().contains("Desk"))
    }
}
