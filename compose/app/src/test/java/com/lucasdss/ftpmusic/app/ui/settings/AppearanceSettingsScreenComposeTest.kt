package com.lucasdss.ftpmusic.app.ui.settings

import android.app.Application
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppearanceSettingsScreenComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun mockViewModel(state: SettingsUiState): SettingsViewModel {
        val vm = mockk<SettingsViewModel>(relaxed = true)
        every { vm.state } returns MutableStateFlow(state)
        every { vm.shareDiagnosticsEvents } returns emptyFlow()
        every { vm.appUpdateEvents } returns emptyFlow()
        return vm
    }

    @Test
    fun `hide navigation labels toggle delegates to the view model`() {
        val vm = mockViewModel(SettingsUiState(hideNavLabels = false))
        composeRule.setContent {
            AppearanceSettingsScreen(
                viewModel = vm,
                playbackViewModel = mockk(relaxed = true),
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Hide navigation labels").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_toggle_Hide_navigation_labels").performClick()
        verify { vm.setHideNavLabels(true) }
    }

    @Test
    fun `list reactions toggle delegates to the view model`() {
        val vm = mockViewModel(SettingsUiState())
        composeRule.setContent {
            AppearanceSettingsScreen(
                viewModel = vm,
                playbackViewModel = mockk(relaxed = true),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Like and dislike on track lists").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_toggle_Like_and_dislike_on_track_lists").performClick()
        verify { vm.setShowListReactions(false) }
    }

    @Test
    fun `list duration toggle delegates to the view model`() {
        val vm = mockViewModel(SettingsUiState())
        composeRule.setContent {
            AppearanceSettingsScreen(
                viewModel = vm,
                playbackViewModel = mockk(relaxed = true),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Duration on track lists").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_toggle_Duration_on_track_lists").performClick()
        verify { vm.setShowListDuration(false) }
    }

    @Test
    fun `album track order options delegate to the view model`() {
        val vm = mockViewModel(SettingsUiState())
        composeRule.setContent {
            AppearanceSettingsScreen(
                viewModel = vm,
                playbackViewModel = mockk(relaxed = true),
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Track number").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_album_track_sort_play_count_desc")
            .performScrollTo()
            .performClick()
        verify { vm.setAlbumTrackSort(com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSort.PLAY_COUNT_DESC) }

        composeRule.onNodeWithTag("settings_album_track_sort_play_count_asc")
            .performScrollTo()
            .performClick()
        verify { vm.setAlbumTrackSort(com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSort.PLAY_COUNT_ASC) }
    }

    @Test
    fun `classic theme is selected by default and futuristic delegates`() {
        val packs = listOf(
            "classic" to "Classic",
            "anime" to "Anime",
            "futuristic" to "Futuristic",
            "vintage" to "Vintage",
            "watercolor" to "Watercolor",
            "noir" to "Noir",
        )
        val vm = mockViewModel(
            SettingsUiState(
                coverStylePackId = "classic",
                coverStylePacks = packs,
            ),
        )
        composeRule.setContent {
            AppearanceSettingsScreen(
                viewModel = vm,
                playbackViewModel = mockk(relaxed = true),
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_cover_pack_classic").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Classic (default)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_cover_pack_classic")
            .performScrollTo()
            .assertIsSelected()
        composeRule.onNode(
            hasStateDescription("Selected") and hasTestTag("settings_cover_pack_classic"),
        ).assertExists()
        composeRule.onNodeWithTag("settings_cover_pack_futuristic").performScrollTo().performClick()
        verify { vm.setCoverStylePack("futuristic") }
    }

    @Test
    fun `theme row speaks pack name without separate swatch description`() {
        val packs = listOf(
            "classic" to "Classic",
            "noir" to "Noir",
        )
        val vm = mockViewModel(
            SettingsUiState(
                coverStylePackId = "classic",
                coverStylePacks = packs,
            ),
        )
        composeRule.setContent {
            AppearanceSettingsScreen(
                viewModel = vm,
                playbackViewModel = mockk(relaxed = true),
            )
        }
        composeRule.waitForIdle()
        // Row is the selectable; ThemeSwatch clearsAndSetSemantics so dots stay silent.
        composeRule.onNodeWithTag("settings_cover_pack_classic")
            .performScrollTo()
            .assertIsSelected()
        composeRule.onNodeWithText("Classic (default)").assertIsDisplayed()
        composeRule.onNode(
            hasStateDescription("Selected") and hasTestTag("settings_cover_pack_classic"),
        ).assertExists()
        composeRule.onNodeWithTag("theme_swatch_classic", useUnmergedTree = true)
            .assertExists()
            .assertHasNoClickAction()
        // Swatch must not be its own selectable / spoken control.
        composeRule.onNode(
            hasTestTag("theme_swatch_classic") and hasStateDescription("Selected"),
            useUnmergedTree = true,
        ).assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Classic").assertDoesNotExist()
        composeRule.onNodeWithTag("theme_swatch_noir", useUnmergedTree = true)
            .assertExists()
            .assertHasNoClickAction()
        composeRule.onNodeWithContentDescription("Noir").assertDoesNotExist()
    }

    @Test
    fun `empty coverStylePacks still shows hardcoded six theme rows`() {
        val vm = mockViewModel(
            SettingsUiState(
                coverStylePackId = "classic",
                coverStylePacks = emptyList(),
            ),
        )
        composeRule.setContent {
            AppearanceSettingsScreen(
                viewModel = vm,
                playbackViewModel = mockk(relaxed = true),
            )
        }
        composeRule.waitForIdle()
        for (id in listOf("classic", "anime", "futuristic", "vintage", "watercolor", "noir")) {
            composeRule.onNodeWithTag("settings_cover_pack_$id").performScrollTo().assertIsDisplayed()
        }
        composeRule.onNodeWithTag("settings_cover_pack_noir").performScrollTo().performClick()
        verify { vm.setCoverStylePack("noir") }
    }

    @Test
    fun `all six theme packs are tagged and active shows Active subtitle`() {
        val packs = listOf(
            "classic" to "Classic",
            "anime" to "Anime",
            "futuristic" to "Futuristic",
            "vintage" to "Vintage",
            "watercolor" to "Watercolor",
            "noir" to "Noir",
        )
        val vm = mockViewModel(
            SettingsUiState(
                coverStylePackId = "noir",
                coverStylePacks = packs,
            ),
        )
        composeRule.setContent {
            AppearanceSettingsScreen(
                viewModel = vm,
                playbackViewModel = mockk(relaxed = true),
            )
        }
        composeRule.waitForIdle()

        packs.forEach { (id, _) ->
            composeRule.onNodeWithTag("settings_cover_pack_$id").performScrollTo().assertIsDisplayed()
        }
        composeRule.onNodeWithText("Active").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_cover_pack_watercolor").performScrollTo().performClick()
        verify { vm.setCoverStylePack("watercolor") }
    }
}
