package com.lucasdss.ftpmusic.app.ui.player

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import com.lucasdss.ftpmusic.app.playback.PlaybackState
import com.lucasdss.ftpmusic.app.playback.UpcomingTrack
import androidx.compose.runtime.CompositionLocalProvider
import com.lucasdss.ftpmusic.app.ui.DestructiveRed
import com.lucasdss.ftpmusic.app.ui.LocalPlayerChromePrefs
import com.lucasdss.ftpmusic.app.ui.PlayerChromePrefs
import com.lucasdss.ftpmusic.app.ui.PlayerSeekStyle
import com.lucasdss.ftpmusic.app.ui.SurfaceElevated
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** ADR-0070 / ADR-0073: Now Playing · mini · queue sheet UX contracts. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp")
class PlayerSurfacesUxTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `queueRowKey prefers entryId then trackId then index-title`() {
        assertEquals(42, queueRowKey(UpcomingTrack(title = "A", queueIndex = 3, entryId = 42)))
        assertEquals(
            "id-t9",
            queueRowKey(UpcomingTrack(title = "B", trackId = "t9", queueIndex = 3, entryId = 0)),
        )
        assertEquals(
            "qi-3-B",
            queueRowKey(UpcomingTrack(title = "B", queueIndex = 3, entryId = 0)),
        )
    }

    @Test
    fun `idle queue row fill is elevated surface not swipe red`() {
        assertEquals(SurfaceElevated, QueueTrackRowIdleBackground)
        assertNotEquals(Color.Red, QueueTrackRowIdleBackground)
        assertNotEquals(DestructiveRed, QueueTrackRowIdleBackground)
        assertTrue(QueueTrackRowIdleBackground.alpha >= 1f)
    }

    @Test
    fun `mini visibility policy matches PlaybackState isVisible`() {
        assertTrue(PlaybackState(title = "Song").isVisible)
        assertFalse(PlaybackState(title = null).isVisible)
        assertFalse(PlaybackState().isVisible)
    }

    @Test
    fun `default isBuffering is false`() {
        assertFalse(PlaybackState().isBuffering)
        assertTrue(PlaybackState(isBuffering = true).isBuffering)
    }

    @Test
    fun `full player shows sleep timer entry`() {
        var opened = false
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(title = "Song", artist = "Artist", expanded = true),
                onSleepTimer = { opened = true },
            )
        }
        composeRule.onNodeWithTag("now_playing_overflow").performClick()
        composeRule.onNodeWithTag("now_playing_overflow_sleep").performClick()
        assertTrue(opened)
    }

    @Test
    fun `sleep timer entry hidden when chrome pref off`() {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalPlayerChromePrefs provides PlayerChromePrefs(showSleepTimer = false),
            ) {
                PlayerBar(
                    state = PlayerBarState(
                        title = "Song",
                        artist = "Artist",
                        expanded = true,
                        sleepTimerEndMs = System.currentTimeMillis() + 60_000L,
                    ),
                )
            }
        }
        composeRule.onNodeWithTag("now_playing_overflow").performClick()
        composeRule.onNodeWithTag("now_playing_overflow_sleep").assertDoesNotExist()
        composeRule.onNodeWithTag("sleep_timer_entry").assertDoesNotExist()
    }

    @Test
    fun `lyrics and reactions hidden when chrome prefs off`() {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalPlayerChromePrefs provides PlayerChromePrefs(
                    showLyricsChip = false,
                    showReactionsAndRating = false,
                ),
            ) {
                PlayerBar(
                    state = PlayerBarState(
                        title = "Song",
                        artist = "Artist",
                        expanded = true,
                    ),
                )
            }
        }
        composeRule.onNodeWithTag("now_playing_lyrics").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Like").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Dislike").assertDoesNotExist()
        composeRule.onNodeWithTag("now_playing_download").assertIsDisplayed()
    }

    @Test
    fun `gradient seek style shows gradient tag without waveform bars`() {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalPlayerChromePrefs provides PlayerChromePrefs(
                    seekStyle = PlayerSeekStyle.GradientLinear,
                ),
            ) {
                PlayerBar(
                    state = PlayerBarState(
                        title = "Song",
                        artist = "Artist",
                        expanded = true,
                        waveformBars = emptyList(),
                    ),
                    position = 30_000L,
                    duration = 120_000L,
                )
            }
        }
        composeRule.onNodeWithTag("player_seek_gradient").assertExists()
        composeRule.onNodeWithTag("player_seek_waveform").assertDoesNotExist()
    }

    @Test
    fun `waveform style with empty peaks falls back to gradient tag`() {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalPlayerChromePrefs provides PlayerChromePrefs(
                    seekStyle = PlayerSeekStyle.Waveform,
                ),
            ) {
                PlayerBar(
                    state = PlayerBarState(
                        title = "Song",
                        artist = "Artist",
                        expanded = true,
                        waveformBars = emptyList(),
                    ),
                    position = 10_000L,
                    duration = 100_000L,
                )
            }
        }
        composeRule.onNodeWithTag("player_seek_gradient").assertExists()
    }

    @Test
    fun `buffering shows transport indicator not play icon`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Song",
                    artist = "Artist",
                    expanded = true,
                    isBuffering = true,
                    isPlaying = false,
                ),
            )
        }
        composeRule.onNodeWithTag("transport_buffering").assertExists()
        composeRule.onNodeWithContentDescription("Play").assertDoesNotExist()
    }

    @Test
    fun `queue sheet shuffle is playback shuffle not fake queue shuffle`() {
        var shuffled = false
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(title = "Song", artist = "Artist", expanded = true),
                onShuffleToggle = { shuffled = true },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertExists()
        composeRule.onNodeWithTag("queue_sheet_shuffle").assertExists().performClick()
        assertTrue(shuffled)
    }

    @Test
    fun `queue sheet uses Next from lexicon for context section`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    contextSource = "Album X",
                    queueSize = 3,
                    nextTracks = listOf(
                        UpcomingTrack(
                            title = "Current",
                            isCurrent = true,
                            queueIndex = 0,
                            entryId = 1,
                        ),
                        UpcomingTrack(
                            title = "Next Ctx",
                            artist = "A",
                            isCurrent = false,
                            isPriority = false,
                            isAutoplay = false,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                ),
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertExists()
        composeRule.onNodeWithText("Next from · Album X · 1").assertExists()
    }

    @Test
    fun `queue sheet remove invokes onRemoveFromQueue`() {
        var removed: Int? = null
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                    priorityQueueSize = 1,
                ),
                onRemoveFromQueue = { removed = it },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertExists()
        composeRule.onNodeWithText("Queued").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_track_menu_remove").performClick()
        assertEquals(1, removed)
    }

    @Test
    fun `idle queue track row does not paint swipe red`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                    priorityQueueSize = 1,
                ),
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet").assertExists()
        composeRule.onNodeWithTag("queue_remove").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_track_play").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_track_row", useUnmergedTree = true).assertExists()
        // Token contract: idle fill must stay opaque elevated (ADR-0073).
        assertEquals(SurfaceElevated, QueueTrackRowIdleBackground)
        assertTrue(QueueTrackRowIdleBackground.alpha >= 1f)
        assertNotEquals(DestructiveRed, QueueTrackRowIdleBackground)
    }

    @Test
    fun `queue sheet uses Spotify Next in Queue lexicon for priority section`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    priorityQueueSize = 1,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                ),
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_section_priority").assertExists()
        composeRule.onNodeWithText("Next in Queue · 1").assertExists()
        composeRule.onNodeWithText("Clear Next in Queue").assertExists()
    }

    @Test
    fun `queue sheet Clear queue invokes onClearQueue only`() {
        var cleared = false
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    priorityQueueSize = 1,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                ),
                onClearQueue = { cleared = true },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_clear_priority").assertExists().performClick()
        assertTrue(cleared)
    }

    @Test
    fun `queue sheet Autoplay toggle and clear-autoplay wired`() {
        var continuous: Boolean? = null
        var clearedAutoplay = false
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    continuousPlayEnabled = true,
                    queueSize = 2,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Radio",
                            isCurrent = false,
                            isPriority = false,
                            isAutoplay = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                ),
                onContinuousPlayChange = { continuous = it },
                onClearAutoplayQueue = { clearedAutoplay = true },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_section_autoplay").assertExists()
        composeRule.onNodeWithTag("queue_continuous_play_switch").assertExists().performClick()
        assertEquals(false, continuous)
        composeRule.onNodeWithTag("queue_clear_autoplay").assertExists().performClick()
        assertTrue(clearedAutoplay)
        composeRule.onNodeWithTag("queue_autoplay_cast_unavailable").assertDoesNotExist()
    }

    @Test
    fun `queue sheet Autoplay switch enabled while casting`() {
        // ADR-0093: Cast CP Step 2 — switch interactive; flatten notice still shown
        var continuous: Boolean? = null
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    isCasting = true,
                    castDeviceName = "Living Room",
                    continuousPlayEnabled = true,
                    queueSize = 2,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Radio",
                            isCurrent = false,
                            isPriority = false,
                            isAutoplay = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                ),
                onContinuousPlayChange = { continuous = it },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_autoplay_cast_unavailable").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_cast_flatten_notice").assertExists()
        composeRule.onNodeWithTag("queue_clear_autoplay").assertExists()
        composeRule.onNodeWithTag("queue_continuous_play_switch").assertIsOn()
        composeRule.onNodeWithTag("queue_continuous_play_switch").performClick()
        assertEquals(false, continuous)
    }

    @Test
    fun `queue sheet keeps save and hides repeat share and start party`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                ),
                partyAvailable = true,
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet_save").assertExists()
        composeRule.onNodeWithTag("queue_sheet_repeat").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_sheet_share").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_sheet_party_start").assertDoesNotExist()
        composeRule.onNodeWithText("Add to Queue", substring = true).assertDoesNotExist()
    }

    @Test
    fun `queue sheet shows Recently Played when history fed`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueHistory = listOf(
                        com.lucasdss.ftpmusic.app.playback.QueueHistoryTrack(
                            id = "h1",
                            title = "Old Song",
                            artist = "Past Artist",
                        ),
                    ),
                ),
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_section_history").assertExists()
        composeRule.onNodeWithTag("queue_history_row").assertExists()
    }

    @Test
    fun `queue sheet selection enter and remove batch`() {
        var removed: Set<Int>? = null
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    priorityQueueSize = 1,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                ),
                onRemoveFromQueueBatch = { removed = it },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_select_enter").assertExists().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_select_checkbox").assertExists().performClick()
        composeRule.onNodeWithTag("queue_select_remove").assertExists().performClick()
        assertEquals(setOf(1), removed)
    }

    @Test
    fun `queue sheet sleep stays and repeat does not`() {
        var sleep = false
        var repeat = false
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    repeatMode = 1,
                ),
                onSleepTimer = { sleep = true },
                onRepeatToggle = { repeat = true },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet_sleep").assertExists().performClick()
        assertTrue(sleep)
        composeRule.onNodeWithTag("queue_sheet_repeat").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Repeat").assertExists()
        assertFalse(repeat)
    }

    @Test
    fun `queue sheet keeps the action bar and hides repeat share and start party`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    trackId = "t1",
                ),
                partyAvailable = true,
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet_share").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_actions_bar").assertExists()
        composeRule.onNodeWithTag("queue_sheet_save").assertExists()
        composeRule.onNodeWithTag("queue_sheet_party_start").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_sheet_repeat").assertDoesNotExist()
        composeRule.onNodeWithTag("party_np_start").assertExists()
    }

    @Test
    fun `queue sheet selection hides Clear and sleep strip`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 3,
                    priorityQueueSize = 1,
                    continuousPlayEnabled = true,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                        UpcomingTrack(
                            title = "Radio",
                            isCurrent = false,
                            isPriority = false,
                            isAutoplay = true,
                            queueIndex = 2,
                            entryId = 3,
                        ),
                    ),
                ),
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_clear_priority").assertExists()
        composeRule.onNodeWithTag("queue_clear_autoplay").assertExists()
        composeRule.onNodeWithTag("queue_actions_bar").assertExists()
        composeRule.onNodeWithTag("queue_sheet_sleep").assertExists()
        composeRule.onNodeWithTag("queue_select_enter").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_clear_priority").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_clear_autoplay").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_actions_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_sheet_sleep").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_sheet_repeat").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_select_cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_clear_priority").assertExists()
        composeRule.onNodeWithTag("queue_actions_bar").assertExists()
        composeRule.onNodeWithTag("queue_sheet_sleep").assertExists()
    }

    @Test
    fun `queue sheet shows cast flatten notice when casting`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    isCasting = true,
                    queueSize = 1,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                    ),
                ),
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_cast_flatten_notice").assertExists()
    }

    // Ports from deleted QueueScreenComposeTest (sheet is SoT after QueueScreen removal).

    @Test
    fun `queue sheet renders items from nextTracks`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    priorityQueueSize = 1,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued Song",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                ),
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Queued Song").assertIsDisplayed()
    }

    @Test
    fun `queue sheet play item invokes onPlayQueueItem`() {
        var played: Int? = null
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    priorityQueueSize = 1,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued Song",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                ),
                onPlayQueueItem = { played = it },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Queued Song").performClick()
        assertEquals(null, played)
        composeRule.onNodeWithText("Queued Song").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_select_checkbox").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_track_menu_play").performClick()
        assertEquals(1, played)
    }

    @Test
    fun `queue sheet clear priority invokes onClearQueue`() {
        var cleared = false
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    priorityQueueSize = 1,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                ),
                onClearQueue = { cleared = true },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_clear_priority").performClick()
        assertTrue(cleared)
    }

    @Test
    fun `queue sheet empty priority shows placeholder`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 1,
                    priorityQueueSize = 0,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                    ),
                ),
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Next in Queue is empty").assertExists()
    }

    @Test
    fun `queue actions stay under the list with one shuffle`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    trackId = "t1",
                    shuffleModeEnabled = true,
                ),
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_actions_bar").assertExists()
        composeRule.onAllNodesWithTag("queue_sheet_shuffle").assertCountEquals(1)
        composeRule.onNodeWithTag("queue_sheet_shuffle").assertExists()
        composeRule.onNodeWithText("Shuffle").assertExists()
        composeRule.onNodeWithText("Sleep timer").assertExists()
        composeRule.onNodeWithText("Save as playlist").assertExists()
    }

    @Test
    fun `queue save opens the playlist dialog and is disabled with nothing to save`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(title = "Current", artist = "Artist", expanded = true),
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet_save").assertIsNotEnabled()
    }

    @Test
    fun `queue save dialog opens when the queue has a track`() {
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    trackId = "t1",
                ),
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet_save").performClick()
        composeRule.onNodeWithTag("queue_save_name_field").assertExists()
    }

    @Test
    fun `queue sleep action hidden when chrome pref off`() {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalPlayerChromePrefs provides PlayerChromePrefs(showSleepTimer = false),
            ) {
                PlayerBar(
                    state = PlayerBarState(title = "Current", artist = "Artist", expanded = true),
                )
            }
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_sheet_shuffle").assertExists()
        composeRule.onNodeWithTag("queue_sheet_sleep").assertDoesNotExist()
    }

    @Test
    fun `short queue swipe does not remove and a long swipe does`() {
        var removed: Int? = null
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                    priorityQueueSize = 1,
                ),
                onRemoveFromQueue = { removed = it },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_track_row").performTouchInput {
            swipe(
                start = Offset(width * 0.55f, centerY),
                end = Offset(width * 0.35f, centerY),
                durationMillis = 300,
            )
        }
        composeRule.waitForIdle()
        assertEquals(null, removed)
        composeRule.onNodeWithTag("queue_track_row").performTouchInput {
            swipe(
                start = Offset(width * 0.7f, centerY),
                end = Offset(width * 0.08f, centerY),
                durationMillis = 600,
            )
        }
        composeRule.waitForIdle()
        assertEquals(1, removed)
    }

    @Test
    fun `short right swipe does not play and a long right swipe does`() {
        var played: Int? = null
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                            trackId = "q1",
                        ),
                    ),
                    priorityQueueSize = 1,
                ),
                onPlayQueueItem = { played = it },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_track_row").performTouchInput {
            swipe(
                start = Offset(width * 0.35f, centerY),
                end = Offset(width * 0.55f, centerY),
                durationMillis = 300,
            )
        }
        composeRule.waitForIdle()
        assertEquals(null, played)
        composeRule.onNodeWithTag("queue_track_row").performTouchInput {
            swipe(
                start = Offset(width * 0.05f, centerY),
                end = Offset(width * 0.78f, centerY),
                durationMillis = 600,
            )
        }
        composeRule.waitForIdle()
        assertEquals(1, played)
    }

    @Test
    fun `queue track menu shows download share artist and album for that row`() {
        var downloaded: String? = null
        var playlist: String? = null
        var artist: String? = null
        var album: String? = null
        var shared: String? = null
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued Song",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                            trackId = "q1",
                            artistId = "ar1",
                            albumId = "al1",
                        ),
                    ),
                    priorityQueueSize = 1,
                    pinnedTrackIds = setOf("q1"),
                ),
                onDownloadTrack = { downloaded = it },
                onSaveTrackIdToPlaylist = { playlist = it },
                onOpenArtist = { artist = it },
                onOpenAlbum = { album = it },
                onShareTrack = { id, _, _, _, _ -> shared = id },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Queued Song").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_track_menu_download").assertExists()
        composeRule.onNodeWithText("Downloaded").performClick()
        assertEquals(null, downloaded)
        composeRule.onNodeWithText("Queued Song").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_track_menu_playlist").performClick()
        assertEquals("q1", playlist)
        composeRule.onNodeWithText("Queued Song").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_track_menu_artist").performClick()
        assertEquals("ar1", artist)
        composeRule.onNodeWithText("Queued Song").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_track_menu_album").performClick()
        assertEquals("al1", album)
        composeRule.onNodeWithText("Queued Song").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_track_menu_share").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Share link").assertExists()
        assertEquals(null, shared)
    }

    @Test
    fun `a quick drag on the handle does not start a reorder`() {
        var began = false
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    priorityQueueSize = 1,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                ),
                onBeginQueueReorder = { _, _ -> began = true },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        val rowBounds = composeRule.onNodeWithTag("queue_track_row").fetchSemanticsNode().boundsInRoot
        val handleBounds = composeRule.onNodeWithTag("queue_drag_handle").fetchSemanticsNode().boundsInRoot
        assertTrue(handleBounds.left > rowBounds.center.x)
        composeRule.onNodeWithTag("queue_drag_handle").performTouchInput {
            swipe(
                start = Offset(centerX, centerY),
                end = Offset(centerX, centerY - 120f),
                durationMillis = 80,
            )
        }
        composeRule.waitForIdle()
        assertFalse(began)
    }

    @Test
    fun `a hold on the handle starts a reorder and does not select`() {
        var began = false
        composeRule.setContent {
            PlayerBar(
                state = PlayerBarState(
                    title = "Current",
                    artist = "Artist",
                    expanded = true,
                    queueSize = 2,
                    priorityQueueSize = 1,
                    nextTracks = listOf(
                        UpcomingTrack(title = "Current", isCurrent = true, queueIndex = 0, entryId = 1),
                        UpcomingTrack(
                            title = "Queued",
                            isCurrent = false,
                            isPriority = true,
                            queueIndex = 1,
                            entryId = 2,
                        ),
                    ),
                ),
                onBeginQueueReorder = { _, _ -> began = true },
            )
        }
        composeRule.onNodeWithTag("queue_peek_strip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_drag_handle").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(Offset(0f, -160f))
            up()
        }
        composeRule.waitForIdle()
        assertTrue(began)
        composeRule.onNodeWithTag("queue_select_checkbox").assertDoesNotExist()
    }
}
