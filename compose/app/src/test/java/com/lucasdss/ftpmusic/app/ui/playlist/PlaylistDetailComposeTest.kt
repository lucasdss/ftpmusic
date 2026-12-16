package com.lucasdss.ftpmusic.app.ui.playlist

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.lucasdss.ftpmusic.app.data.db.PlaylistEntity
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.ui.ListChromePrefs
import com.lucasdss.ftpmusic.app.ui.LocalListChromePrefs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Compose UI tests for playlist ⋮ / track action sheets (nav-bar safe). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp")
class PlaylistDetailComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val tracks = (1..8).map { i ->
        Track(
            id = "t$i",
            title = "Playlist Track $i",
            artist = "Artist $i",
            albumId = "al$i",
            duration = 100 + i,
        )
    }

    private fun mockViewModel(trackList: List<Track> = tracks): PlaylistDetailViewModel {
        val vm = mockk<PlaylistDetailViewModel>(relaxed = true)
        every { vm.state } returns MutableStateFlow(
            PlaylistDetailState(
                playlist = PlaylistEntity(id = "pl1", name = "Road Trip"),
                tracks = trackList,
                isLoading = false,
            ),
        )
        every { vm.toast } returns MutableStateFlow(null)
        every { vm.availablePlaylists } returns MutableStateFlow(emptyList())
        every { vm.showOverwriteModal } returns MutableStateFlow(false)
        every { vm.isCached(any()) } returns false
        every { vm.isDownloaded(any()) } returns false
        every { vm.isQueued(any()) } returns false
        return vm
    }

    @Test
    fun `playlist title tracks and sticky more rendered`() {
        composeRule.setContent {
            PlaylistDetailScreen(
                playlistId = "pl1",
                onBack = {},
                viewModel = mockViewModel(),
                playbackViewModel = mockk(relaxed = true),
            )
        }
        composeRule.onNodeWithText("Road Trip").assertExists()
        composeRule.onNodeWithText("Playlist Track 1").assertExists()
        composeRule.onNodeWithTag("playlist_detail_sticky_actions").assertIsDisplayed()
        composeRule.onNodeWithTag("playlist_detail_more").assertExists()
    }

    @Test
    fun `overflow sheet shows delete and can open confirm`() {
        composeRule.setContent {
            PlaylistDetailScreen(
                playlistId = "pl1",
                onBack = {},
                viewModel = mockViewModel(),
                playbackViewModel = mockk(relaxed = true),
            )
        }
        composeRule.onNodeWithTag("playlist_detail_more").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playlist_action_delete").performScrollTo().assertExists()
        composeRule.onNodeWithTag("playlist_action_delete").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Delete \"Road Trip\"? This cannot be undone.").assertExists()
    }

    @Test
    fun `track action sheet remove invokes view model`() {
        val vm = mockViewModel()
        composeRule.setContent {
            CompositionLocalProvider(
                LocalListChromePrefs provides ListChromePrefs(showListReactions = false),
            ) {
                PlaylistDetailScreen(
                    playlistId = "pl1",
                    onBack = {},
                    viewModel = vm,
                    playbackViewModel = mockk(relaxed = true),
                )
            }
        }
        composeRule.onAllNodes(hasContentDescription("Track menu"))
            .onFirst()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playlist_track_action_remove").performScrollTo().assertExists()
        composeRule.onNodeWithTag("playlist_track_action_remove").performClick()
        verify { vm.removeFromPlaylist("t1") }
    }

    @Test
    fun `empty playlist still opens overflow sheet`() {
        composeRule.setContent {
            PlaylistDetailScreen(
                playlistId = "pl1",
                onBack = {},
                viewModel = mockViewModel(trackList = emptyList()),
                playbackViewModel = mockk(relaxed = true),
            )
        }
        composeRule.onNodeWithTag("playlist_detail_more").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Rename").assertExists()
        composeRule.onNodeWithTag("playlist_action_delete").performScrollTo().assertExists()
    }
}
