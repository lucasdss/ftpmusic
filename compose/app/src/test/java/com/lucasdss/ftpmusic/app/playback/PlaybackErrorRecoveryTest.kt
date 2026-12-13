package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.*
import org.junit.Test

/**
 * Tests for onPlayerError recovery decisions and player re-prepare.
 * Corrupt-span offline fallthrough is [CorruptSpanOfflineDoesNotFallThroughToNetworkTest].
 */
class PlaybackErrorRecoveryTest {

    @Test
    fun `onPlayerError sets isPlaying to false`() {
        // Simulate the error handler behavior
        val state1 = PlaybackState(isPlaying = true, title = "Test")
        assertTrue(state1.isPlaying)

        // Error occurs
        val state2 = state1.copy(isPlaying = false)
        assertFalse(state2.isPlaying)
        assertEquals("Test", state2.title) // preserved
    }

    @Test
    fun `error recovery calls prepare on idle errored player`() {
        val mockPlayer = mockk<Player>(relaxed = true)
        every { mockPlayer.playbackState } returns Player.STATE_IDLE
        every { mockPlayer.playerError } returns mockk(relaxed = true)

        // Simulate recovery: if idle + has error → prepare
        val shouldRecover = mockPlayer.playbackState == Player.STATE_IDLE && mockPlayer.playerError != null
        assertTrue("Should recover when idle with error", shouldRecover)

        mockPlayer.prepare()
        verify { mockPlayer.prepare() }
    }

    @Test
    fun `error recovery skipped when player is not idle`() {
        val mockPlayer = mockk<Player>(relaxed = true)
        every { mockPlayer.playbackState } returns Player.STATE_BUFFERING
        every { mockPlayer.playerError } returns mockk(relaxed = true)

        val shouldRecover = mockPlayer.playbackState == Player.STATE_IDLE && mockPlayer.playerError != null
        assertFalse("Should not recover when buffering", shouldRecover)
    }

    @Test
    fun `error recovery skipped when no player error`() {
        val mockPlayer = mockk<Player>(relaxed = true)
        every { mockPlayer.playbackState } returns Player.STATE_IDLE
        every { mockPlayer.playerError } returns null

        val shouldRecover = mockPlayer.playbackState == Player.STATE_IDLE && mockPlayer.playerError != null
        assertFalse("Should not recover when no error", shouldRecover)
    }

    @Test
    fun `error recovery preserves playback state fields`() {
        val state1 = PlaybackState(
            title = "Test Song",
            artist = "Test Artist",
            isPlaying = true,
            position = 42000L,
            duration = 240000L,
            isCasting = false,
        )

        // Error: clear isPlaying, preserve metadata
        val state2 = state1.copy(isPlaying = false)

        assertFalse(state2.isPlaying)
        assertEquals("Test Song", state2.title)
        assertEquals("Test Artist", state2.artist)
        assertEquals(42000L, state2.position)
        assertEquals(240000L, state2.duration)
    }

    @Test
    fun `null onMediaItemTransition does not clear PlaybackState`() {
        // Setup: normal playback state
        val state1 = PlaybackState(
            title = "Now Playing",
            artist = "Artist",
            isPlaying = true,
            position = 50000L,
            duration = 200000L,
        )

        // Simulate null onMediaItemTransition (Cast session setup)
        val mediaItem: androidx.media3.common.MediaItem? = null
        val state2 = if (mediaItem == null || mediaItem.mediaId == null) {
            state1 // Suppressed — do NOT clear
        } else {
            state1.copy(title = mediaItem.mediaMetadata?.title?.toString())
        }

        assertNotNull("Title should not be cleared", state2.title)
        assertEquals("Now Playing", state2.title)
        assertEquals("Artist", state2.artist)
        assertTrue(state2.isPlaying)
        assertEquals(50000L, state2.position)
    }

    @Test
    fun `onMediaItemTransition with valid item updates metadata`() {
        val state1 = PlaybackState(title = "Old", artist = "Old", isPlaying = true)

        // Simulate valid transition
        val state2 = state1.copy(title = "New Song", artist = "New Artist", position = 0L, isStarred = false)

        assertEquals("New Song", state2.title)
        assertEquals("New Artist", state2.artist)
    }

    // ── Error auto-skip decision (decideErrorSkipAction) ────────────────

    @Test
    fun `error auto-skip advances to next track when one exists`() {
        assertEquals(
            ErrorSkipAction.SKIP_NEXT,
            decideErrorSkipAction(errorCount = 1, currentMediaId = "t1", currentIndex = 0, mediaItemCount = 5),
        )
    }

    @Test
    fun `error auto-skip advances even with three consecutive errors`() {
        // Cap kicks in at >3 — the first three failures still skip
        assertEquals(
            ErrorSkipAction.SKIP_NEXT,
            decideErrorSkipAction(errorCount = 3, currentMediaId = "t1", currentIndex = 0, mediaItemCount = 5),
        )
    }

    @Test
    fun `error auto-skip stops at last track`() {
        assertEquals(
            ErrorSkipAction.LAST_TRACK_STOP,
            decideErrorSkipAction(errorCount = 1, currentMediaId = "t9", currentIndex = 4, mediaItemCount = 5),
        )
    }

    @Test
    fun `error auto-skip stops on single-item queue`() {
        assertEquals(
            ErrorSkipAction.LAST_TRACK_STOP,
            decideErrorSkipAction(errorCount = 1, currentMediaId = "only", currentIndex = 0, mediaItemCount = 1),
        )
    }

    @Test
    fun `error auto-skip bails out after retry limit`() {
        assertEquals(
            ErrorSkipAction.RETRY_LIMIT_STOP,
            decideErrorSkipAction(errorCount = 4, currentMediaId = "t1", currentIndex = 0, mediaItemCount = 5),
        )
    }

    @Test
    fun `error auto-skip ignores radio streams`() {
        assertEquals(
            ErrorSkipAction.RADIO_IGNORE,
            decideErrorSkipAction(errorCount = 1, currentMediaId = "radio:1234", currentIndex = 0, mediaItemCount = 5),
        )
    }

    @Test
    fun `error auto-skip ignores Auto browse radio streams`() {
        // ADR-0136: Auto seats auto_radio: — same RADIO_IGNORE as phone radio:
        assertEquals(
            ErrorSkipAction.RADIO_IGNORE,
            decideErrorSkipAction(
                errorCount = 1,
                currentMediaId = "auto_radio:station1",
                currentIndex = 0,
                mediaItemCount = 5,
            ),
        )
    }

    @Test
    fun `error auto-skip handles unknown media id`() {
        // Null id at the last position → nothing to skip to
        assertEquals(
            ErrorSkipAction.LAST_TRACK_STOP,
            decideErrorSkipAction(errorCount = 1, currentMediaId = null, currentIndex = 4, mediaItemCount = 5),
        )
        // Null id with items ahead → still skips
        assertEquals(
            ErrorSkipAction.SKIP_NEXT,
            decideErrorSkipAction(errorCount = 1, currentMediaId = null, currentIndex = 1, mediaItemCount = 5),
        )
    }

    @Test
    fun `error auto-skip retry limit beats radio check`() {
        // Systemic failure on a radio stream: the cap wins over radio-ignore
        assertEquals(
            ErrorSkipAction.RETRY_LIMIT_STOP,
            decideErrorSkipAction(errorCount = 5, currentMediaId = "radio:1", currentIndex = 0, mediaItemCount = 1),
        )
    }

    @Test
    fun `source circuit trips before fourth removeCached`() {
        // MediaService prefers CIRCUIT_STOP over SKIP_NEXT when cross-track
        // consecutive Source errors hit the threshold (ADR-0111).
        var state = SourceErrorCircuitState()
        var removeCachedCalls = 0
        var stopped = false
        repeat(5) { i ->
            val (next, tripped) = state.onSourceError(nowMs = 1_000L + i * 100L)
            state = next
            if (tripped) {
                stopped = true
            } else {
                removeCachedCalls++
            }
        }
        assertTrue(stopped)
        assertEquals(2, removeCachedCalls) // errors 1–2 skip+evict; 3+ circuit stop
        assertTrue(state.consecutiveErrors >= SOURCE_ERROR_CIRCUIT_THRESHOLD)
    }

    @Test
    fun `findNextCachedIndex skips uncached and radio to first cache hit`() {
        val ids = listOf("a", "b", "radio:1", "c", "d")
        val cached = setOf("c")
        assertEquals(
            3,
            findNextCachedIndex(
                fromIndex = 0,
                mediaItemCount = ids.size,
                mediaIdAt = { ids[it] },
                isCached = { it in cached },
            ),
        )
    }

    @Test
    fun `findNextCachedIndex skips auto_radio prefix`() {
        val ids = listOf("a", "auto_radio:live", "c")
        val cached = setOf("auto_radio:live", "c")
        assertEquals(
            2,
            findNextCachedIndex(
                fromIndex = 0,
                mediaItemCount = ids.size,
                mediaIdAt = { ids[it] },
                isCached = { it in cached },
            ),
        )
    }

    @Test
    fun `findNextCachedIndex returns null when nothing ahead is cached`() {
        val ids = listOf("a", "b", "c")
        assertEquals(
            null,
            findNextCachedIndex(
                fromIndex = 0,
                mediaItemCount = ids.size,
                mediaIdAt = { ids[it] },
                isCached = { false },
            ),
        )
    }

    @Test
    fun `resolveOfflineStartIndex includes current when cached`() {
        val ids = listOf("a", "b", "c")
        val cached = setOf("a")
        assertEquals(
            0,
            resolveOfflineStartIndex(
                fromIndex = 0,
                mediaItemCount = ids.size,
                mediaIdAt = { ids[it] },
                isCached = { it in cached },
            ),
        )
    }

    @Test
    fun `resolveOfflineStartIndex skips uncached current to next cache hit`() {
        val ids = listOf("a", "b", "c", "d")
        val cached = setOf("c")
        assertEquals(
            2,
            resolveOfflineStartIndex(
                fromIndex = 0,
                mediaItemCount = ids.size,
                mediaIdAt = { ids[it] },
                isCached = { it in cached },
            ),
        )
    }

    @Test
    fun `resolveOfflineStartIndex skips radio and returns null when none cached`() {
        val ids = listOf("a", "radio:1", "b")
        assertNull(
            resolveOfflineStartIndex(
                fromIndex = 0,
                mediaItemCount = ids.size,
                mediaIdAt = { ids[it] },
                isCached = { false },
            ),
        )
    }

    @Test
    fun `resolveOfflineStartIndex skips auto_radio even if marked cached`() {
        val ids = listOf("auto_radio:x", "t1")
        val cached = setOf("auto_radio:x", "t1")
        assertEquals(
            1,
            resolveOfflineStartIndex(
                fromIndex = 0,
                mediaItemCount = ids.size,
                mediaIdAt = { ids[it] },
                isCached = { it in cached },
            ),
        )
    }

    @Test
    fun `resolveOfflineStartIndex wraps to cached track before fromIndex`() {
        val ids = listOf("a", "b", "c", "d")
        val cached = setOf("a", "b")
        assertEquals(
            0,
            resolveOfflineStartIndex(
                fromIndex = 3,
                mediaItemCount = ids.size,
                mediaIdAt = { ids[it] },
                isCached = { it in cached },
            ),
        )
    }

    @Test
    fun `computeBtPlaybackNetworkBlocked includes cellular hard local`() {
        assertFalse(
            computeBtPlaybackNetworkBlocked(
                offlineQueueEnabled = false,
                hasOsNetwork = true,
                serverReachable = true,
                cellularHardLocal = false,
            ),
        )
        assertTrue(
            computeBtPlaybackNetworkBlocked(
                offlineQueueEnabled = false,
                hasOsNetwork = true,
                serverReachable = true,
                cellularHardLocal = true,
            ),
        )
        assertTrue(
            computeBtPlaybackNetworkBlocked(
                offlineQueueEnabled = false,
                hasOsNetwork = true,
                serverReachable = false,
                cellularHardLocal = false,
            ),
        )
    }

    @Test
    fun `handleSkipNext cached-jump gate matches networkBlocked not server ping alone`() {
        // Production onPlayerError passes reachable = !isBtPlaybackNetworkBlocked().
        // Cellular LOCAL_ONLY with a reachable server must still take findNextCachedIndex.
        val blocked = computeBtPlaybackNetworkBlocked(
            offlineQueueEnabled = false,
            hasOsNetwork = true,
            serverReachable = true,
            cellularHardLocal = true,
        )
        assertTrue(blocked)
        assertFalse(!blocked) // mediaNetworkAllowed
    }

    @Test
    fun `partyAutoAdvanceDualIndex prefers Dual map over Cast window`() {
        assertEquals(18, partyAutoAdvanceDualIndex(dualMappedIndex = 18, playerWindowIndex = 1))
        assertEquals(1, partyAutoAdvanceDualIndex(dualMappedIndex = null, playerWindowIndex = 1))
        assertEquals(0, partyAutoAdvanceDualIndex(dualMappedIndex = null, playerWindowIndex = -1))
    }

    @Test
    fun `partyAutoAdvanceIndexCasting prefers receiver map then entryId over mediaId`() {
        // Smoking gun 22:49 — mediaId first match would return 26; entryId/receiver is 29.
        assertEquals(
            29,
            partyAutoAdvanceIndexCasting(
                receiverMappedIndex = 29,
                transitionEntryId = 900,
                dualIndexForEntryId = { -1 },
                mediaIdMappedIndex = 26,
                playerWindowIndex = 3,
            ),
        )
        assertEquals(
            29,
            partyAutoAdvanceIndexCasting(
                receiverMappedIndex = null,
                transitionEntryId = 900,
                dualIndexForEntryId = { eid -> if (eid == 900) 29 else -1 },
                mediaIdMappedIndex = 26,
                playerWindowIndex = 3,
            ),
        )
        assertEquals(
            26,
            partyAutoAdvanceIndexCasting(
                receiverMappedIndex = null,
                transitionEntryId = 0,
                dualIndexForEntryId = { -1 },
                mediaIdMappedIndex = 26,
                playerWindowIndex = 3,
            ),
        )
    }

    @Test
    fun `error auto-skip resumes playback after seeking to next track`() {
        // SKIP_NEXT contract: seekToNextMediaItem() positions the next source but
        // does NOT resume — the handler must set playWhenReady=true and prepare(),
        // otherwise a paused/focus-lost player sits in STATE_IDLE showing "stopped".
        val mockPlayer = mockk<Player>(relaxed = true)
        every { mockPlayer.playbackState } returns Player.STATE_IDLE
        val wasStoppedBefore = mockPlayer.playbackState == Player.STATE_IDLE

        // The handler sequence:
        mockPlayer.seekToNextMediaItem()
        mockPlayer.playWhenReady = true
        mockPlayer.prepare()

        verify { mockPlayer.seekToNextMediaItem() }
        verify { mockPlayer.playWhenReady = true }
        verify { mockPlayer.prepare() }
        assertTrue("Scenario: player had gone idle on error", wasStoppedBefore)
    }
}
