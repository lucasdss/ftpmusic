package com.lucasdss.ftpmusic.app.ui.settings

import android.app.Application
import android.view.View
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.lucasdss.ftpmusic.app.data.db.CachedArtistEntity
import com.lucasdss.ftpmusic.app.data.db.CachedGenreEntity
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.repository.CustomMix
import com.lucasdss.ftpmusic.app.data.repository.DailyMixRepository
import com.lucasdss.ftpmusic.app.data.repository.MixFilters
import com.lucasdss.ftpmusic.app.ui.LocalMiniPlayerBottomContentPadding
import io.mockk.coEvery
import io.mockk.mockk
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Compose tests for the Custom Daily Mixes list + composite editor (v48). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h1200dp")
class CustomDailyMixesScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val repository: DailyMixRepository = mockk(relaxed = true)
    private val metadataDao: CachedMetadataDao = mockk(relaxed = true)

    private fun mix(
        id: Long = 1L,
        name: String = "Rock Mix",
        filters: MixFilters = MixFilters(genres = listOf("Rock")),
    ) = CustomMix(id = id, name = name, filters = filters, autoCache = false, isDefault = true)

    private fun stubDefaults() {
        coEvery { repository.allGenres() } returns emptyList()
        coEvery { metadataDao.getAllStarredArtists() } returns emptyList()
        coEvery { metadataDao.searchArtistsPaged(any(), any(), any()) } returns emptyList()
        coEvery { repository.missingSourceGenres() } returns emptyMap()
    }

    private fun render() {
        composeRule.setContent {
            CustomDailyMixesScreen(
                onBack = {},
                viewModel = CustomDailyMixesViewModel(
                    repository,
                    metadataDao,
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                ),
            )
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `list renders composite mixes and badges`() {
        stubDefaults()
        coEvery { repository.getAll() } returns listOf(
            mix(1L, "Rock Mix"),
            mix(
                2L,
                "Mixed",
                MixFilters(genres = listOf("Rock"), decades = listOf("90s"), artistIds = listOf("ar1")),
            ),
        )

        render()

        composeRule.onNodeWithText("Custom Daily Mixes").assertIsDisplayed()
        composeRule.onNodeWithText("2 / 20 configured").assertIsDisplayed()
        composeRule.onNodeWithText("Rock Mix").assertIsDisplayed()
        composeRule.onNodeWithText("Mixed").assertIsDisplayed()
    }

    @Test
    fun `empty state prompts the user to add a mix`() {
        stubDefaults()
        coEvery { repository.getAll() } returns emptyList()

        render()

        composeRule.onNodeWithText("No mixes yet").assertIsDisplayed()
    }

    @Test
    fun `capacity notice shown at twenty mixes`() {
        stubDefaults()
        coEvery { repository.getAll() } returns (1..20).map { mix(id = it.toLong(), name = "Mix $it") }

        render()

        composeRule.onNodeWithText("Limit reached (20). Delete a mix to add another.").assertIsDisplayed()
    }

    @Test
    fun `add opens the editor and tabs accumulate selections`() {
        stubDefaults()
        coEvery { repository.getAll() } returns emptyList()
        coEvery { repository.allGenres() } returns listOf(CachedGenreEntity(name = "Rock", songCount = 10))

        render()
        composeRule.onNodeWithTag("custom_mixes_add").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("New Mix").assertIsDisplayed()
        composeRule.onNodeWithText("SOURCE (combine freely)").assertIsDisplayed()
        composeRule.onNodeWithTag("genre_chip_Rock").performClick()
        composeRule.onNodeWithTag("source_tab_decades").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("decade_chip_90s").performClick()
        composeRule.waitForIdle()

        // Cumulative: both dimensions kept, tab labels show counts.
        // Cover section adds height — scroll source tabs back into view.
        composeRule.onNodeWithText("Genre (1)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Decade (1)").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `genre load more reveals the next page`() {
        stubDefaults()
        coEvery { repository.getAll() } returns emptyList()
        coEvery { repository.allGenres() } returns (1..30).map { CachedGenreEntity(name = "G$it", songCount = 30 - it) }

        render()
        composeRule.onNodeWithTag("custom_mixes_add").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("genre_chip_G20").performScrollTo().assertExists()
        composeRule.onNodeWithTag("genre_chip_G21").assertDoesNotExist()
        composeRule.onNodeWithTag("genre_load_more").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("genre_chip_G21").performScrollTo().assertExists()
    }

    @Test
    fun `artist tab offers search and the favorites toggle`() {
        stubDefaults()
        coEvery { repository.getAll() } returns emptyList()

        render()
        composeRule.onNodeWithTag("custom_mixes_add").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("source_tab_favoriteArtists").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("artist_search").assertExists()
        composeRule.onNodeWithTag("artist_favorites_toggle").assertExists()
    }

    @Test
    fun `artist search results can be added`() {
        stubDefaults()
        coEvery { repository.getAll() } returns emptyList()
        coEvery { metadataDao.searchArtistsPaged(any(), any(), any()) } returns listOf(
            CachedArtistEntity(id = "ar1", name = "Artist One"),
        )

        render()
        composeRule.onNodeWithTag("custom_mixes_add").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("source_tab_favoriteArtists").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("artist_search").performClick()
        composeRule.onNodeWithTag("artist_search").performTextInput("art")
        // Flush the 250ms debounce on the main looper, then let Compose recompose.
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(400))
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Artist One").assertExists()
    }

    @Test
    fun `editor shows fill-from-other-mixes switch`() {
        stubDefaults()
        coEvery { repository.getAll() } returns emptyList()

        render()
        composeRule.onNodeWithTag("custom_mixes_add").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mix_editor_cross_mix_fill").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Fill from other mixes").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("mix_editor_cross_mix_fill").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Fill remaining slots from your other mix pools")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `list shows drag handles for Home order`() {
        stubDefaults()
        coEvery { repository.getAll() } returns listOf(
            mix(1L, "Rock Mix"),
            mix(2L, "Jazz Mix", MixFilters(genres = listOf("Jazz"))),
        )

        render()

        composeRule.onNodeWithText("Drag to set Home shelf order").assertIsDisplayed()
        composeRule.onNodeWithTag("custom_mix_drag_1").assertIsDisplayed()
        composeRule.onNodeWithTag("custom_mix_drag_2").assertIsDisplayed()
        composeRule.onNodeWithTag("mix_cover_art").assertDoesNotExist()
    }

    @Test
    fun `editor shows expanded cover hero`() {
        stubDefaults()
        coEvery { repository.getAll() } returns emptyList()

        render()
        composeRule.onNodeWithTag("custom_mixes_add").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mix_cover_art").assertIsDisplayed()
        composeRule.onNodeWithTag("mix_cover_section").assertIsDisplayed()
    }

    @Test
    fun `missing source genres surface as a row warning`() {
        stubDefaults()
        coEvery { repository.getAll() } returns listOf(mix(1L, "Rock Mix"))
        coEvery { repository.missingSourceGenres() } returns mapOf(1L to listOf("Gone"))

        render()

        composeRule.onNodeWithText("Missing: Gone").assertExists()
    }

    @Test
    fun `missing selected genre renders a removable chip`() {
        stubDefaults()
        coEvery { repository.getAll() } returns listOf(mix(1L, "Rock Mix", MixFilters(genres = listOf("Gone"))))
        coEvery { repository.allGenres() } returns listOf(CachedGenreEntity(name = "Rock", songCount = 10))

        render()
        composeRule.onNodeWithTag("custom_mix_edit_1").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("genre_chip_Gone").performScrollTo().assertExists()
        composeRule.onNodeWithTag("genre_chip_Gone").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("genre_chip_Gone").assertDoesNotExist()
    }

    @Test
    fun `list and editor do not repeat shell system bar insets`() {
        stubDefaults()
        coEvery { repository.getAll() } returns listOf(mix(1L, "Rock Mix"))
        coEvery { repository.allGenres() } returns listOf(CachedGenreEntity(name = "Rock", songCount = 10))
        coEvery { repository.addMix(any(), any(), any(), any()) } returns 1L

        val barPx = 200
        val observed = intArrayOf(0, 0)
        val miniPad = mutableStateOf(0.dp)
        var composeView: View? = null
        try {
            composeRule.setContent {
                val viewModel = remember {
                    CustomDailyMixesViewModel(
                        repository,
                        metadataDao,
                        mockk(relaxed = true),
                        mockk(relaxed = true),
                    )
                }
                CompositionLocalProvider(LocalMiniPlayerBottomContentPadding provides miniPad.value) {
                    SystemBarProbe(observed) { composeView = it }
                    CustomDailyMixesScreen(onBack = {}, viewModel = viewModel)
                }
            }
            composeRule.waitForIdle()
            composeRule.runOnIdle {
                ViewCompat.dispatchApplyWindowInsets(
                    composeView!!,
                    systemBars(statusTop = barPx, navBottom = barPx),
                )
            }
            composeRule.waitForIdle()

            val statusDp = with(composeRule.density) { observed[0].toDp() }
            val navDp = with(composeRule.density) { observed[1].toDp() }
            assertTrue("status inset was not applied (top=${observed[0]})", statusDp > 48.dp)
            assertTrue("navigation inset was not applied (bottom=${observed[1]})", navDp > 48.dp)

            val titleTop = composeRule.onNodeWithText("Custom Daily Mixes").getUnclippedBoundsInRoot().top
            assertTrue(
                "list title top $titleTop includes the status bar inset $statusDp",
                titleTop < 48.dp,
            )

            composeRule.onNodeWithTag("custom_mixes_add").performClick()
            composeRule.waitForIdle()
            assertTrue(
                "save gap ${saveGap()} repeats the navigation inset $navDp",
                abs(saveGap().value - 16f) < 1f,
            )

            composeRule.runOnIdle { miniPad.value = 64.dp }
            composeRule.waitForIdle()
            assertTrue(
                "save gap ${saveGap()} is not 16dp plus the 64dp mini clearance (nav=$navDp)",
                abs(saveGap().value - 80f) < 1f,
            )

            composeRule.onNodeWithTag("mix_editor_name").performScrollTo().performTextInput("Night")
            composeRule.onNodeWithTag("genre_chip_Rock").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("mix_editor_save").performClick()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(400))
            composeRule.mainClock.advanceTimeBy(500)
            composeRule.waitForIdle()

            val root = composeRule.onRoot().getUnclippedBoundsInRoot()
            val toast = composeRule.onNodeWithText("\"Night\" added").getUnclippedBoundsInRoot()
            val toastGap = root.bottom - toast.bottom
            assertTrue("toast gap $toastGap sits under the mini player", toastGap >= 64.dp)
            assertTrue(
                "toast gap $toastGap repeats the navigation inset $navDp",
                toastGap < 64.dp + 48.dp,
            )
        } finally {
            composeView?.let { view ->
                composeRule.runOnIdle {
                    ViewCompat.dispatchApplyWindowInsets(view, systemBars(statusTop = 0, navBottom = 0))
                }
            }
        }
    }

    @Test
    fun `dirty editor back asks to save stay or ignore`() {
        stubDefaults()
        coEvery { repository.getAll() } returns emptyList()
        val model = CustomDailyMixesViewModel(
            repository,
            metadataDao,
            mockk(relaxed = true),
            mockk(relaxed = true),
        )
        composeRule.setContent {
            CustomDailyMixesScreen(onBack = {}, viewModel = model)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("custom_mixes_add").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mix_editor_name").performScrollTo().performTextInput("Night")
        composeRule.onNodeWithTag("detail_back_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Save this mix?").assertIsDisplayed()
        composeRule.onNodeWithTag("mix_leave_save").assertIsNotEnabled()
        composeRule.onNodeWithTag("mix_leave_stay").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        org.junit.Assert.assertNull(
            "pendingLeave still ${model.state.value.pendingLeave}",
            model.state.value.pendingLeave,
        )
        composeRule.onNodeWithText("New Mix").assertIsDisplayed()

        composeRule.onNodeWithTag("detail_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mix_leave_ignore").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("No mixes yet").assertIsDisplayed()
    }

    private fun saveGap() =
        composeRule.onRoot().getUnclippedBoundsInRoot().bottom -
            composeRule.onNodeWithTag("mix_editor_save").getUnclippedBoundsInRoot().bottom
}

/** Reads system bars so the compose view installs its insets listener. */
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
