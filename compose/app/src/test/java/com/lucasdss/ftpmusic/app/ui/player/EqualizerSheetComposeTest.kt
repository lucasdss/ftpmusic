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
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
    fun `preset icons cover every builtin and custom`() {
        EqualizerController.Preset.entries.forEach { preset ->
            assertEquals(
                "icon for ${preset.name}",
                24f,
                EqualizerPresetIcons.forPreset(preset).defaultWidth.value,
                0.01f,
            )
        }
        assertEquals(24f, EqualizerPresetIcons.Custom.defaultWidth.value, 0.01f)
    }

    @Test
    fun `sheet shows preset dropdown and hides bands until advanced expands`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.setEnabled(ctx, true)
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS_BOOST)
        EqualizerController.saveNamedPreset(ctx, "Car")
        EqualizerController.onOutputChanged(ctx, EqualizerController.OUTPUT_SPEAKER)

        setContentBody()

        composeRule.onNodeWithTag("equalizer_sheet").assertExists()
        composeRule.onNodeWithTag("equalizer_output_icon").assertExists()
        composeRule.onNodeWithTag("equalizer_preset_menu").assertExists()
        composeRule.onNodeWithTag("equalizer_preset_field").assertExists()
        composeRule.onNodeWithTag("equalizer_preset_icon", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag("equalizer_preset_blurb").assertIsDisplayed()
        composeRule.onAllNodesWithTag("equalizer_bands").assertCountEquals(0)
        composeRule.onAllNodesWithTag("equalizer_save_section").assertCountEquals(0)

        composeRule.onNodeWithTag("equalizer_advanced").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("equalizer_bands").assertExists()
        composeRule.onNodeWithTag("equalizer_save_section").assertExists()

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
    fun `preset menu applies bass boost curve`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.setEnabled(ctx, true)
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.FLAT)

        setContentBody()
        composeRule.onNodeWithTag("equalizer_preset_field").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("equalizer_preset_bass_boost").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(EqualizerController.matchesPreset(EqualizerController.Preset.BASS_BOOST))
        assertTrue(EqualizerController.bandsSnapshot()[0] > 0f)
        composeRule.onNodeWithTag("equalizer_preset_blurb").assertIsDisplayed()
    }

    @Test
    fun `preset blurb absent when curve does not match builtin`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.setEnabled(ctx, true)
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.VOCAL)
        EqualizerController.setBand(ctx, 0, 0f)
        assertFalse(EqualizerController.matchesPreset(EqualizerController.Preset.VOCAL))

        setContentBody()
        composeRule.onAllNodesWithTag("equalizer_preset_blurb").assertCountEquals(0)
    }

    @Test
    fun `save named preset then delete removes it`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.setEnabled(ctx, true)
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.TREBLE_BOOST)

        setContentBody(scrollable = true)
        composeRule.onNodeWithTag("equalizer_advanced").performClick()
        composeRule.waitForIdle()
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

    @Test
    fun `autoeq paste works while EQ is off and apply imports`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.setEnabled(ctx, false)

        setContentBody(scrollable = true)
        composeRule.onNodeWithTag("equalizer_advanced").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("equalizer_autoeq_field")
            .performScrollTo()
            .assertIsEnabled()
            .performTextInput("Filter 1: ON PK Fc 1000 Hz Gain 4.0 dB Q 1.4")
        composeRule.onNodeWithTag("equalizer_autoeq_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(EqualizerController.enabled)
        assertEquals(
            com.lucasdss.ftpmusic.app.playback.eq.EqualizerAudioProcessor.Mode.PEQ,
            EqualizerController.mode,
        )
    }

    @Test
    fun `advanced PEQ chip switches mode`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.setEnabled(ctx, true)
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.FLAT)

        setContentBody(scrollable = true)
        composeRule.onNodeWithTag("equalizer_advanced").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("equalizer_mode_peq").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(
            com.lucasdss.ftpmusic.app.playback.eq.EqualizerAudioProcessor.Mode.PEQ,
            EqualizerController.mode,
        )
    }
}
