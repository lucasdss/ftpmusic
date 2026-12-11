package com.lucasdss.ftpmusic.app.ui.player

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.playback.PlaybackState
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import com.lucasdss.ftpmusic.app.playback.UpcomingTrack
import io.mockk.every
import io.mockk.mockk
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Compose UI tests for PlayerBar in full Now-Playing mode (expanded = true). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp")
class NowPlayingComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun fullState(
        isPlaying: Boolean = false,
        isCasting: Boolean = false,
        castDeviceName: String? = null,
        isStarred: Boolean = false,
        repeatMode: Int = 0,
        shuffleModeEnabled: Boolean = false,
    ) = PlayerBarState(
        title = "Now Playing Song",
        artist = "Test Artist",
        album = "Test Album",
        isPlaying = isPlaying,
        isCasting = isCasting,
        castDeviceName = castDeviceName,
        isStarred = isStarred,
        repeatMode = repeatMode,
        shuffleModeEnabled = shuffleModeEnabled,
        expanded = true,
        nextTracks = emptyList(),
    )

    /** Local PNG — Coil file decode, no network → avoids AppNotIdle flakes. */
    private fun localCoverUrl(): String {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val file = File(context.cacheDir, "np-cover-test.png")
        if (!file.exists()) {
            Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply {
                compress(Bitmap.CompressFormat.PNG, 100, file.outputStream())
                recycle()
            }
        }
        return "file://${file.absolutePath}"
    }

    /** 3-track queue, current = middle, every track with art. */
    private fun fullStateWithQueue(art: Boolean = true) = fullState().copy(
        coverArtUrl = if (art) localCoverUrl() else null,
        queueSize = 3,
        nextTracks = List(3) { i ->
            UpcomingTrack(
                title = "Track $i",
                artist = "Artist $i",
                coverArtUrl = if (art) localCoverUrl() else null,
                isCurrent = i == 1,
                queueIndex = i,
                entryId = i + 1,
            )
        },
    )

    /** Same 3-track queue with [currentIndex] marked current (pager sync host update). */
    private fun fullStateWithQueueAt(currentIndex: Int, art: Boolean = true): PlayerBarState {
        val cover = if (art) localCoverUrl() else null
        return fullState().copy(
            coverArtUrl = cover,
            queueSize = 3,
            nextTracks = List(3) { i ->
                UpcomingTrack(
                    title = "Track $i",
                    artist = "Artist $i",
                    coverArtUrl = cover,
                    isCurrent = i == currentIndex,
                    queueIndex = i,
                    entryId = i + 1,
                )
            },
        )
    }

    /** Let pager settle / sync after an external isCurrent move. */
    private fun advancePagerSettle() {
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()
    }

    @Test
    fun `title and artist rendered on art`() {
        composeRule.setContent {
            PlayerBar(state = fullState())
        }
        composeRule.onNodeWithText("Now Playing Song").assertExists()
        composeRule.onAllNodesWithText("Test Artist").onFirst().assertExists()
        // Overlay center is generic Now Playing; source lives under queue peek.
        composeRule.onNodeWithTag("now_playing_playing_from").assertExists()
        composeRule.onNodeWithText("Now Playing").assertExists()
    }

    @Test
    fun `play button when paused`() {
        composeRule.setContent {
            PlayerBar(state = fullState(isPlaying = false))
        }
        composeRule.onNodeWithContentDescription("Play").assertExists()
    }

    @Test
    fun `pause button when playing`() {
        composeRule.setContent {
            PlayerBar(state = fullState(isPlaying = true))
        }
        composeRule.onNodeWithContentDescription("Pause").assertExists()
    }

    @Test
    fun `click play invokes onPlayPause`() {
        var invoked = false
        composeRule.setContent {
            PlayerBar(state = fullState(), onPlayPause = { invoked = true })
        }
        composeRule.onNodeWithContentDescription("Play").performClick()
        assertTrue(invoked)
    }

    @Test
    fun `skip next invokes onSkipNext`() {
        var invoked = false
        composeRule.setContent {
            PlayerBar(state = fullState(), onSkipNext = { invoked = true })
        }
        composeRule.onNodeWithContentDescription("Next").performClick()
        assertTrue(invoked)
    }

    @Test
    fun `skip prev invokes onSkipPrev`() {
        var invoked = false
        composeRule.setContent {
            PlayerBar(state = fullState(), onSkipPrev = { invoked = true })
        }
        composeRule.onNodeWithContentDescription("Previous").performClick()
        assertTrue(invoked)
    }

    @Test
    fun `repeat toggle invokes onRepeatToggle`() {
        var invoked = false
        composeRule.setContent {
            PlayerBar(state = fullState(), onRepeatToggle = { invoked = true })
        }
        composeRule.onNodeWithContentDescription("Repeat").performClick()
        assertTrue(invoked)
    }

    @Test
    fun `shuffle toggle invokes onShuffleToggle`() {
        var invoked = false
        composeRule.setContent {
            PlayerBar(state = fullState(), onShuffleToggle = { invoked = true })
        }
        composeRule.onNodeWithContentDescription("Shuffle").performClick()
        assertTrue(invoked)
    }

    @Test
    fun `like toggle invokes onToggleLike`() {
        var invoked = false
        composeRule.setContent {
            PlayerBar(state = fullState(), onToggleLike = { invoked = true })
        }
        composeRule.onNodeWithTag("now_playing_like").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Like").performClick()
        assertTrue(invoked)
    }

    @Test
    fun `dislike toggle invokes onToggleDislike`() {
        var invoked = false
        composeRule.setContent {
            PlayerBar(state = fullState(), onToggleDislike = { invoked = true })
        }
        composeRule.onNodeWithTag("now_playing_dislike").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Dislike").performClick()
        assertTrue(invoked)
    }

    @Test
    fun `dislike long press bans the artist and does not toggle the track`() {
        var toggled = false
        var artist = false
        composeRule.setContent {
            PlayerBar(
                state = fullState(),
                onToggleDislike = { toggled = true },
                onDislikeArtist = { artist = true },
            )
        }
        composeRule.onNodeWithTag("now_playing_dislike").performTouchInput { longClick() }
        assertTrue(artist)
        assertFalse(toggled)
    }

    @Test
    fun `radio now playing hides dislike`() {
        composeRule.setContent {
            PlayerBar(state = fullState().copy(mediaType = "radio", trackId = "radio:1"))
        }
        composeRule.onNodeWithTag("now_playing_dislike").assertDoesNotExist()
    }

    @Test
    fun `rating tap invokes onRate`() {
        var rated = -1
        composeRule.setContent {
            PlayerBar(state = fullState(), onRate = { rated = it })
        }
        composeRule.onNodeWithContentDescription("Rate 3").performClick()
        assertEquals(3, rated)
    }

    @Test
    fun `filled like when liked`() {
        composeRule.setContent {
            PlayerBar(state = fullState(isStarred = true))
        }
        composeRule.onNodeWithContentDescription("Unlike").assertExists()
        composeRule.onNodeWithTag("now_playing_like").assertIsDisplayed()
    }

    @Test
    fun `filled dislike when disliked`() {
        composeRule.setContent {
            PlayerBar(state = fullState().copy(isDisliked = true))
        }
        composeRule.onNodeWithContentDescription("Remove dislike").assertExists()
        composeRule.onNodeWithTag("now_playing_dislike").assertIsDisplayed()
    }

    @Test
    fun `download tap invokes onDownload when not pinned`() {
        var invoked = false
        composeRule.setContent {
            PlayerBar(state = fullState(), onDownload = { invoked = true })
        }
        composeRule.onNodeWithTag("now_playing_download").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Download").performClick()
        assertTrue(invoked)
    }

    @Test
    fun `downloaded check does not invoke onDownload`() {
        var invoked = false
        composeRule.setContent {
            PlayerBar(
                state = fullState().copy(isCurrentTrackDownloaded = true),
                onDownload = { invoked = true },
            )
        }
        composeRule.onNodeWithContentDescription("Downloaded").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_download").performClick()
        assertFalse(invoked)
    }

    @Test
    fun `like sits before dislike`() {
        composeRule.setContent {
            PlayerBar(state = fullState())
        }
        val like = composeRule.onNodeWithTag("now_playing_like").fetchSemanticsNode().boundsInRoot
        val dislike = composeRule.onNodeWithTag("now_playing_dislike").fetchSemanticsNode().boundsInRoot
        assertTrue(like.right <= dislike.left)
    }

    @Test
    fun `party action lines up with like`() {
        composeRule.setContent {
            PlayerBar(
                state = fullState(),
                partyAvailable = true,
                partyActive = true,
                partySuggestionCount = 3,
            )
        }
        val like = composeRule.onNodeWithTag("now_playing_like").fetchSemanticsNode().boundsInRoot
        val party = composeRule.onNodeWithTag("party_np_invite").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "party top ${party.top} vs like top ${like.top}",
            party.top - like.top in -1f..1f,
        )
        assertTrue(
            "party bottom ${party.bottom} vs like bottom ${like.bottom}",
            party.bottom - like.bottom in -1f..1f,
        )
    }

    @Test
    fun `party row starts a party`() {
        var started = false
        composeRule.setContent {
            PlayerBar(
                state = fullState(),
                partyAvailable = true,
                onStartParty = { started = true },
            )
        }
        composeRule.onNodeWithTag("party_np_start").performClick()
        assertTrue(started)
    }

    @Test
    fun `live party row opens invite and suggestions`() {
        var invited = false
        var suggestions = false
        composeRule.setContent {
            PlayerBar(
                state = fullState(),
                partyAvailable = true,
                partyActive = true,
                onOpenPartyInvite = { invited = true },
                onOpenPartySuggestions = { suggestions = true },
            )
        }
        composeRule.onNodeWithTag("party_np_invite").performClick()
        assertTrue(invited)
        composeRule.onNodeWithTag("party_np_invite").performTouchInput { longClick() }
        assertTrue(suggestions)
    }

    @Test
    fun `party starting ignores taps`() {
        var started = false
        composeRule.setContent {
            PlayerBar(
                state = fullState(),
                partyAvailable = true,
                partyStarting = true,
                onStartParty = { started = true },
            )
        }
        composeRule.onNodeWithTag("party_np_start").assertIsNotEnabled()
        assertFalse(started)
    }

    @Test
    fun `party slot is absent when party is unavailable`() {
        composeRule.setContent {
            PlayerBar(state = fullState())
        }
        composeRule.onNodeWithTag("party_np_start").assertDoesNotExist()
        composeRule.onNodeWithTag("party_np_invite").assertDoesNotExist()
    }

    @Test
    fun `below art wash is shown under seek transport`() {
        composeRule.setContent {
            PlayerBar(state = fullState())
        }
        composeRule.onNodeWithTag("now_playing_below_art_wash").assertIsDisplayed()
    }

    @Test
    fun `volume slider visible when casting`() {
        composeRule.setContent {
            PlayerBar(state = fullState(isCasting = true, castDeviceName = "TV"))
        }
        // Volume control row only present when isCasting=true
        composeRule.onNodeWithContentDescription("Volume").assertExists()
    }

    @Test
    fun `volume slider hidden when not casting`() {
        composeRule.setContent {
            PlayerBar(state = fullState(isCasting = false))
        }
        composeRule.onAllNodesWithContentDescription("Volume").assertCountEquals(0)
    }

    @Test
    fun `cast banner shows device name`() {
        composeRule.setContent {
            PlayerBar(state = fullState(isCasting = true, castDeviceName = "Living Room TV"))
        }
        composeRule.onNodeWithText("Casting to Living Room TV").assertExists()
    }

    @Test
    fun `artist name click invokes onArtistClick`() {
        var invoked = false
        composeRule.setContent {
            PlayerBar(state = fullState(), onArtistClick = { invoked = true })
        }
        composeRule.onNodeWithTag("now_playing_artist").performClick()
        assertTrue(invoked)
    }

    @Test
    fun `peek shows playing from source under queue bar`() {
        composeRule.setContent {
            PlayerBar(state = fullState().copy(contextSource = "Test Album"))
        }
        // Parent strip clickable merges descendants — read unmerged tags/text.
        composeRule.onNodeWithTag("queue_peek_source", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Playing from Test Album", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Now Playing").assertExists()
    }

    @Test
    fun `minimize button invokes onBack`() {
        var invoked = false
        composeRule.setContent {
            PlayerBar(state = fullState(), onBack = { invoked = true })
        }
        composeRule.onNodeWithContentDescription("Minimize").performClick()
        assertTrue(invoked)
    }

    @Test
    fun `swipe down on now playing minimizes`() {
        var closed = false
        composeRule.setContent {
            PlayerBar(state = fullState(), onBack = { closed = true })
        }
        // Swipe down anywhere on the screen — the drag-to-dismiss wrapper fires
        composeRule.onRoot().performTouchInput { swipeDown() }
        composeRule.waitForIdle()
        assertTrue("Swipe down must minimize", closed)
    }

    @Test
    fun `system back with queue open closes sheet not now playing`() {
        var minimized = false
        lateinit var dispatcher: OnBackPressedDispatcher
        composeRule.setContent {
            BackDispatcherHost { d ->
                dispatcher = d
                PlayerBar(state = fullState(), onBack = { minimized = true })
            }
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertExists()

        composeRule.runOnIdle { dispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertDoesNotExist()
        assertFalse("System back must close queue before minimizing NP", minimized)
    }

    @Test
    fun `lyrics down chrome and handle share dismiss path`() {
        composeRule.setContent {
            PlayerBar(
                state = fullState().copy(
                    lyricsText = "Line one\nLine two",
                    lyricLines = emptyList(),
                ),
            )
        }
        composeRule.onNodeWithTag("now_playing_lyrics").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_overlay").assertExists()

        composeRule.onNodeWithTag("lyrics_dismiss_down").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_overlay").assertDoesNotExist()

        composeRule.onNodeWithTag("now_playing_lyrics").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_sheet_handle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_overlay").assertDoesNotExist()
    }

    @Test
    fun `system back with lyrics open closes lyrics not now playing`() {
        var minimized = false
        lateinit var dispatcher: OnBackPressedDispatcher
        composeRule.setContent {
            BackDispatcherHost { d ->
                dispatcher = d
                PlayerBar(
                    state = fullState().copy(lyricsText = "Hello"),
                    onBack = { minimized = true },
                )
            }
        }
        composeRule.onNodeWithTag("now_playing_lyrics").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_overlay").assertExists()

        composeRule.runOnIdle { dispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_overlay").assertDoesNotExist()
        assertFalse("System back must close lyrics before minimizing NP", minimized)
    }

    @Test
    fun `queue down chrome closes sheet`() {
        composeRule.setContent {
            PlayerBar(state = fullState())
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertExists()
        composeRule.onNodeWithTag("queue_dismiss_down").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertDoesNotExist()
    }

    @Test
    fun `lyrics hide the up next peek`() {
        composeRule.setContent {
            PlayerBar(
                state = fullState().copy(
                    lyricsText = "Hello",
                    nextTrackTitle = "Next Song",
                    nextTrackArtist = "Next Artist",
                ),
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").assertIsDisplayed()
        composeRule.onNodeWithText("Up Next").assertIsDisplayed()
        composeRule.onNodeWithText("Next Song", substring = true).assertIsDisplayed()

        composeRule.onNodeWithTag("now_playing_lyrics").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_overlay").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_peek_strip").assertDoesNotExist()
        composeRule.onNodeWithText("Up Next").assertDoesNotExist()
        composeRule.onNodeWithText("Next Song", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("queue_sheet").assertDoesNotExist()

        composeRule.onNodeWithTag("lyrics_dismiss_down").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_overlay").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_peek_strip").assertIsDisplayed()
        composeRule.onNodeWithText("Up Next").assertIsDisplayed()
        composeRule.onNodeWithText("Next Song", substring = true).assertIsDisplayed()
    }

    @Test
    fun `system back in queue selection exits selection not sheet`() {
        var minimized = false
        lateinit var dispatcher: OnBackPressedDispatcher
        composeRule.setContent {
            BackDispatcherHost { d ->
                dispatcher = d
                PlayerBar(
                    state = fullStateWithQueue(),
                    onBack = { minimized = true },
                )
            }
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_select_enter").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_select_cancel").assertExists()

        composeRule.runOnIdle { dispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_select_cancel").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_sheet").assertExists()
        assertFalse(minimized)
    }

    @Test
    fun `share sheet opens from NP chrome`() {
        composeRule.setContent {
            PlayerBar(state = fullState().copy(trackId = "t1"))
        }
        composeRule.onNodeWithTag("now_playing_overflow").performClick()
        composeRule.onNodeWithTag("now_playing_overflow_share").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("share_track_sheet").assertExists()
    }

    @Test
    fun `overflow about opens the artist sheet from cached bio`() {
        composeRule.setContent {
            PlayerBar(
                state = fullState().copy(
                    artist = "Band",
                    artistId = "a1",
                    artistBiography = "Formed in 1990.",
                ),
            )
        }
        composeRule.onNodeWithTag("now_playing_overflow").performClick()
        composeRule.onNodeWithTag("now_playing_overflow_about").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("artist_biography_sheet").assertExists()
    }

    @Test
    fun `overflow hides about when the artist cache has no bio or rating`() {
        composeRule.setContent {
            PlayerBar(state = fullState().copy(artistId = "a1", artist = "Band"))
        }
        composeRule.onNodeWithTag("now_playing_overflow").performClick()
        composeRule.onNodeWithTag("now_playing_overflow_about").assertDoesNotExist()
    }

    @Test
    fun `sleep countdown strip still opens the timer`() {
        var opened = false
        composeRule.setContent {
            PlayerBar(
                state = fullState().copy(sleepTimerEndMs = System.currentTimeMillis() + 120_000L),
                onSleepTimer = { opened = true },
            )
        }
        composeRule.onNodeWithText("Sleep timer", substring = true).performClick()
        assertTrue(opened)
    }

    @Test
    fun `overflow playlist artist and album call their actions`() {
        var playlist = false
        var artist = false
        var album = false
        composeRule.setContent {
            PlayerBar(
                state = fullState().copy(trackId = "t1", artistId = "a1", albumId = "al1"),
                onSaveTrackToPlaylist = { playlist = true },
                onArtistClick = { artist = true },
                onAlbumClick = { album = true },
            )
        }
        composeRule.onNodeWithTag("now_playing_overflow").performClick()
        composeRule.onNodeWithTag("now_playing_overflow_playlist").performClick()
        assertTrue(playlist)
        composeRule.onNodeWithTag("now_playing_overflow").performClick()
        composeRule.onNodeWithTag("now_playing_overflow_artist").performClick()
        assertTrue(artist)
        composeRule.onNodeWithTag("now_playing_overflow").performClick()
        composeRule.onNodeWithTag("now_playing_overflow_album").performClick()
        assertTrue(album)
    }

    @Test
    fun `overflow hides rows that have no id`() {
        composeRule.setContent {
            PlayerBar(state = fullState())
        }
        composeRule.onNodeWithTag("now_playing_overflow").performClick()
        composeRule.onNodeWithTag("now_playing_overflow_playlist").assertDoesNotExist()
        composeRule.onNodeWithTag("now_playing_overflow_share").assertDoesNotExist()
        composeRule.onNodeWithTag("now_playing_overflow_artist").assertDoesNotExist()
        composeRule.onNodeWithTag("now_playing_overflow_album").assertDoesNotExist()
        composeRule.onNodeWithTag("now_playing_overflow_about").assertDoesNotExist()
        composeRule.onNodeWithTag("now_playing_overflow_sleep").assertExists()
    }

    @Test
    fun `about opens from a cached rating with no biography`() {
        composeRule.setContent {
            PlayerBar(
                state = fullState().copy(
                    artist = "Band",
                    artistId = "a1",
                    artistPublicRating = 4.5,
                ),
            )
        }
        composeRule.onNodeWithTag("now_playing_overflow").performClick()
        composeRule.onNodeWithTag("now_playing_overflow_about").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("artist_biography_sheet").assertExists()
        composeRule.onNodeWithTag("artist_about_sheet_rating").assertExists()
    }

    @Test
    fun `track change closes the overflow`() {
        var state by mutableStateOf(fullState().copy(trackId = "t1"))
        composeRule.setContent {
            PlayerBar(state = state)
        }
        composeRule.onNodeWithTag("now_playing_overflow").performClick()
        composeRule.onNodeWithTag("now_playing_overflow_share").assertExists()
        state = state.copy(title = "Next song")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("now_playing_overflow_share").assertDoesNotExist()
    }

    @Test
    fun `opening lyrics closes the overflow`() {
        composeRule.setContent {
            PlayerBar(state = fullState().copy(trackId = "t1"))
        }
        composeRule.onNodeWithTag("now_playing_overflow").performClick()
        composeRule.onNodeWithTag("now_playing_overflow_share").assertExists()
        composeRule.onNodeWithTag("now_playing_lyrics").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_overlay").assertExists()
        composeRule.onNodeWithTag("now_playing_overflow_share").assertDoesNotExist()
    }

    @Test
    fun `swipe up on peek strip opens the queue sheet`() {
        composeRule.setContent {
            PlayerBar(state = fullState())
        }
        // Start inside the strip and travel past the 0.35 settle on an 800px screen.
        composeRule.onNodeWithTag("queue_peek_strip").performTouchInput {
            swipe(
                start = androidx.compose.ui.geometry.Offset(centerX, bottom - 10f),
                end = androidx.compose.ui.geometry.Offset(centerX, top - 400f),
                durationMillis = 400,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertExists()
    }

    @Test
    fun `peek swipe still opens the queue after the song changes`() {
        val title = mutableStateOf("Now Playing Song")
        composeRule.setContent {
            PlayerBar(state = fullState().copy(title = title.value))
        }
        fun swipePeekOpen() {
            composeRule.onNodeWithTag("queue_peek_strip").performTouchInput {
                swipe(
                    start = androidx.compose.ui.geometry.Offset(centerX, bottom - 10f),
                    end = androidx.compose.ui.geometry.Offset(centerX, top - 400f),
                    durationMillis = 400,
                )
            }
            composeRule.waitForIdle()
        }
        swipePeekOpen()
        composeRule.onNodeWithTag("queue_sheet").assertExists()
        composeRule.onNodeWithTag("queue_dismiss_down").performClick()
        composeRule.waitForIdle()
        title.value = "Next Song"
        composeRule.waitForIdle()
        swipePeekOpen()
        composeRule.onNodeWithTag("queue_sheet").assertExists()
    }

    @Test
    fun `swipe down on sheet handle closes the queue sheet`() {
        composeRule.setContent {
            PlayerBar(state = fullState())
        }
        // Open the sheet via the peek strip tap, then swipe down on the handle
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertExists()

        composeRule.onNodeWithTag("queue_sheet_handle").performTouchInput {
            // Explicit long swipe down, past the sheet's halfway point and
            // beyond the screen bottom — matches a real user's swipe-to-close
            // motion on the handle (sheet closes once dragged > 50% down).
            swipe(
                start = androidx.compose.ui.geometry.Offset(centerX, top),
                end = androidx.compose.ui.geometry.Offset(centerX, bottom + 500f),
                durationMillis = 300,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertDoesNotExist()
    }

    @Test
    fun `small swipe up on peek strip does not open the queue sheet`() {
        composeRule.setContent {
            PlayerBar(state = fullState())
        }
        // 30px inside the strip on an 800px screen stays under the 0.35 settle.
        composeRule.onNodeWithTag("queue_peek_strip").performTouchInput {
            swipe(
                start = androidx.compose.ui.geometry.Offset(centerX, centerY + 15f),
                end = androidx.compose.ui.geometry.Offset(centerX, centerY - 15f),
                durationMillis = 100,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertDoesNotExist()
    }

    @Test
    fun `pull down at the top of the queue closes the sheet`() {
        composeRule.setContent {
            PlayerBar(state = fullState())
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertExists()
        composeRule.onNodeWithTag("queue_scroll").performTouchInput { swipeDown() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertDoesNotExist()
    }

    @Test
    fun `small swipe down on sheet handle does not close the queue sheet`() {
        composeRule.setContent {
            PlayerBar(state = fullState())
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertExists()

        // 20px down = 2.5% of the sheet — must spring back open
        composeRule.onNodeWithTag("queue_sheet_handle").performTouchInput {
            swipe(
                start = androidx.compose.ui.geometry.Offset(centerX, top),
                end = androidx.compose.ui.geometry.Offset(centerX, top + 20f),
                durationMillis = 100,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertExists()
    }

    @Test
    fun `queue content is scrollable with a long queue`() {
        composeRule.setContent {
            PlayerBar(
                state = fullState().copy(
                    queueSize = 40,
                    nextTracks = List(40) { i ->
                        UpcomingTrack(
                            title = "Track $i",
                            artist = "Artist $i",
                            coverArtUrl = "https://example.com/art-$i.jpg",
                            isCurrent = i == 5,
                            queueIndex = i,
                        )
                    },
                ),
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertExists()
        // The track list must expose vertical scroll semantics (regression: the
        // sheet content was a non-scrollable Column overflowing the screen).
        composeRule.onNodeWithTag("queue_scroll").assert(
            androidx.compose.ui.test.SemanticsMatcher("has vertical scroll range") {
                it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)
            },
        )
    }

    @Test
    fun `peek strip shows combined track and artist on one line`() {
        composeRule.setContent {
            PlayerBar(
                state = fullState().copy(
                    nextTrackTitle = "My Next",
                    nextTrackArtist = "Next Artist",
                ),
            )
        }
        composeRule.onNodeWithText("My Next (Next Artist)").assertExists()
    }

    @Test
    fun `peek strip shows title only when artist is null`() {
        composeRule.setContent {
            PlayerBar(state = fullState().copy(nextTrackTitle = "Solo"))
        }
        composeRule.onNodeWithText("Solo").assertExists()
    }

    // ── Art pager (Spotify-style; no resting edge peeks) ────────────────────

    @Test
    fun `art pager and overlay header are shown`() {
        composeRule.setContent {
            PlayerBar(state = fullStateWithQueue().copy(contextSource = "Focus Mix"))
        }
        composeRule.onNodeWithTag("now_playing_art_pager").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_art_hero").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_overlay_header").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_playing_from").assertIsDisplayed()
        composeRule.onNodeWithText("Now Playing").assertExists()
        composeRule.onNodeWithTag("queue_peek_source", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Playing from Focus Mix", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag("now_playing_prev_peek").assertDoesNotExist()
        composeRule.onNodeWithTag("now_playing_next_peek").assertDoesNotExist()
    }

    @Test
    fun `queue peek source hidden when contextSource blank`() {
        composeRule.setContent {
            PlayerBar(state = fullStateWithQueue().copy(contextSource = null))
        }
        composeRule.onNodeWithTag("queue_peek_source", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("queue_peek_strip").assertExists()
    }

    @Test
    fun `art bottom sits flush above below-art wash`() {
        composeRule.setContent {
            PlayerBar(
                state = fullState(isPlaying = true),
                duration = 180_000L,
                position = 30_000L,
            )
        }
        composeRule.waitForIdle()
        val density = composeRule.density.density
        val art = composeRule.onNodeWithTag("now_playing_art_hero").fetchSemanticsNode().boundsInRoot
        val wash = composeRule.onNodeWithTag("now_playing_below_art_wash").fetchSemanticsNode().boundsInRoot
        val peek = composeRule.onNodeWithTag("queue_peek_strip").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "art→wash gap was ${wash.top - art.bottom}px, expected ≤8dp",
            wash.top - art.bottom <= 8f * density + 0.5f,
        )
        assertTrue(
            "empty band above art was ${art.top}px from root top, expected ≤48dp",
            art.top <= 48f * density + 0.5f,
        )
        // Peek overlays with nav-bar pad + clearance; wash fills the padded column.
        assertTrue(
            "wash should reach toward peek (gap ${peek.top - wash.bottom}px)",
            wash.bottom + 0.5f >= peek.top - 120f * density,
        )
    }

    @Test
    fun `party active NP has invite not overlay end`() {
        composeRule.setContent {
            PlayerBar(
                state = fullStateWithQueue(),
                partyAvailable = true,
                partyActive = true,
            )
        }
        composeRule.onNodeWithTag("party_np_invite").assertIsDisplayed()
        composeRule.onNodeWithTag("party_np_end").assertDoesNotExist()
        composeRule.onNodeWithTag("party_live_banner").assertDoesNotExist()
    }

    @Test
    fun `party suggestion badge shows when party active with suggestions`() {
        composeRule.setContent {
            PlayerBar(
                state = fullStateWithQueue(),
                partyAvailable = true,
                partyActive = true,
                partySuggestionCount = 3,
            )
        }
        composeRule.onNodeWithTag("party_np_invite").assertIsDisplayed()
        composeRule.onNodeWithTag("party_np_suggestion_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("party_live_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("party_starting_banner").assertDoesNotExist()
    }

    @Test
    fun `art pager does not skip while queue sheet is open`() {
        var next = false
        composeRule.setContent {
            PlayerBar(state = fullStateWithQueue(), onSkipNext = { next = true })
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertExists()
        composeRule.onNodeWithTag("now_playing_art_pager").performTouchInput { swipeLeft() }
        advancePagerSettle()
        assertFalse(next)
    }

    @Test
    fun `swipe left on art pager invokes onSkipNext`() {
        var next = false
        composeRule.setContent {
            PlayerBar(state = fullStateWithQueue(), onSkipNext = { next = true })
        }
        composeRule.onNodeWithTag("now_playing_art_pager").performTouchInput { swipeLeft() }
        composeRule.waitUntil(3_000) { next }
        assertTrue("Swipe left on art must advance", next)
    }

    @Test
    fun `swipe right on art pager invokes onSkipPrev`() {
        var prev = false
        composeRule.setContent {
            PlayerBar(state = fullStateWithQueue(), onSkipPrev = { prev = true })
        }
        composeRule.onNodeWithTag("now_playing_art_pager").performTouchInput { swipeRight() }
        composeRule.waitUntil(3_000) { prev }
        assertTrue("Swipe right on art must go back", prev)
    }

    // ── Pager sync must not invent opposing skips (diagnostics ping-pong) ──

    @Test
    fun `button next fires exactly once`() {
        var skipNext = 0
        composeRule.setContent {
            PlayerBar(state = fullStateWithQueue(), onSkipNext = { skipNext++ })
        }
        composeRule.onNodeWithContentDescription("Next").performClick()
        composeRule.waitForIdle()
        assertEquals(1, skipNext)
    }

    @Test
    fun `button next then playbackPage sync does not re-fire skip`() {
        var skipNext = 0
        var skipPrev = 0
        var state by mutableStateOf(fullStateWithQueueAt(1))
        composeRule.setContent {
            PlayerBar(
                state = state,
                onSkipNext = { skipNext++ },
                onSkipPrev = { skipPrev++ },
            )
        }
        composeRule.onNodeWithContentDescription("Next").performClick()
        assertEquals(1, skipNext)
        state = fullStateWithQueueAt(2)
        advancePagerSettle()
        assertEquals("pager sync must not re-invoke skip", 1, skipNext)
        assertEquals(0, skipPrev)
    }

    @Test
    fun `button prev then playbackPage sync does not invert with next`() {
        var skipNext = 0
        var skipPrev = 0
        var state by mutableStateOf(fullStateWithQueueAt(1))
        composeRule.setContent {
            PlayerBar(
                state = state,
                onSkipNext = { skipNext++ },
                onSkipPrev = { skipPrev++ },
            )
        }
        composeRule.onNodeWithContentDescription("Previous").performClick()
        assertEquals(1, skipPrev)
        // Host advances isCurrent backward — same race that logged sticky then control.
        state = fullStateWithQueueAt(0)
        advancePagerSettle()
        assertEquals("prev must not invert via pager onNext", 0, skipNext)
        assertEquals(1, skipPrev)
    }

    @Test
    fun `swipe next then isCurrent catch-up does not re-fire`() {
        var skipNext = 0
        var skipPrev = 0
        var state by mutableStateOf(fullStateWithQueueAt(1))
        composeRule.setContent {
            PlayerBar(
                state = state,
                onSkipNext = { skipNext++ },
                onSkipPrev = { skipPrev++ },
            )
        }
        composeRule.onNodeWithTag("now_playing_art_pager").performTouchInput { swipeLeft() }
        composeRule.waitUntil(3_000) { skipNext >= 1 }
        assertEquals(1, skipNext)
        state = fullStateWithQueueAt(2)
        advancePagerSettle()
        assertEquals("sync after swipe must not re-fire next", 1, skipNext)
        assertEquals(0, skipPrev)
    }

    @Test
    fun `swipe next then button next has no phantom prev`() {
        var skipNext = 0
        var skipPrev = 0
        composeRule.setContent {
            PlayerBar(
                state = fullStateWithQueueAt(1),
                onSkipNext = { skipNext++ },
                onSkipPrev = { skipPrev++ },
            )
        }
        composeRule.onNodeWithTag("now_playing_art_pager").performTouchInput { swipeLeft() }
        composeRule.waitUntil(3_000) { skipNext >= 1 }
        composeRule.onNodeWithContentDescription("Next").performClick()
        composeRule.waitForIdle()
        assertEquals(2, skipNext)
        assertEquals(0, skipPrev)
    }

    // ── Volume slider drag-fight prevention ────────────────────────────────

    @Test
    fun `fromPlayer prefers pendingCastVolume over castVolume during Cast`() {
        // The real volume-fight fix: fromPlayer() returns pendingCastVolume
        // until the device confirms it, so stale ramp values (2+ seconds)
        // never overwrite what the user just set.
        PlayerHolder.isCasting = true
        PlayerHolder.pendingCastVolume = 0.73f
        PlayerHolder.castVolume = 0.02f
        try {
            val mockPlayer = mockk<Player>(relaxed = true)
            every { mockPlayer.currentMediaItem } returns null
            every { mockPlayer.mediaItemCount } returns 0
            every { mockPlayer.currentMediaItemIndex } returns 0
            every { mockPlayer.playbackParameters } returns PlaybackParameters.DEFAULT
            val state = PlaybackState.fromPlayer(mockPlayer)
            assertEquals(0.73f, state.volume, 0.01f)
        } finally {
            PlayerHolder.pendingCastVolume = null
            PlayerHolder.isCasting = false
        }
    }

    @Test
    fun `volume change sends value through onVolumeChange`() {
        var sentVolume = -1f
        composeRule.setContent {
            PlayerBar(
                state = fullState(isCasting = true, castDeviceName = "TV")
                    // This test owns volume behavior, not the unsynced Cast
                    // spinner's intentional infinite transition.
                    .copy(volume = 0.5f, isQueueSynced = true),
                onVolumeChange = { sentVolume = it },
            )
        }
        val slider = composeRule.onNode(
            androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(
                androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo,
            ),
        )
        slider.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) {
            it(1.0f)
        }
        composeRule.waitUntil(3_000) { sentVolume >= 0f }
        // displayToVolume(1.0) = 1.0 — full volume passes through the cube curve
        assertEquals(1.0f, sentVolume, 0.01f)
    }
}

/** Provides [LocalOnBackPressedDispatcherOwner] so nested BackHandlers register in tests. */
@Composable
private fun BackDispatcherHost(content: @Composable (OnBackPressedDispatcher) -> Unit) {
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
