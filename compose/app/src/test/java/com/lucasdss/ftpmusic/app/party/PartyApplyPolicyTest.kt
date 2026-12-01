package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyApplyPolicyTest {
    @Test
    fun skipRebuild_whenDualMatchesSession() {
        assertTrue(
            PartyApplyPolicy.shouldSkipQueueRebuild(
                queueChanged = true,
                dualTrackIds = listOf("a", "b", "c"),
                sessionTrackIds = listOf("a", "b", "c"),
            ),
        )
    }

    @Test
    fun noSkip_whenOrderDiffers() {
        assertFalse(
            PartyApplyPolicy.shouldSkipQueueRebuild(
                queueChanged = true,
                dualTrackIds = listOf("a", "b"),
                sessionTrackIds = listOf("b", "a"),
            ),
        )
    }

    @Test
    fun noSkip_whenQueueUnchanged() {
        assertFalse(
            PartyApplyPolicy.shouldSkipQueueRebuild(
                queueChanged = false,
                dualTrackIds = listOf("a"),
                sessionTrackIds = listOf("a"),
            ),
        )
    }

    @Test
    fun noSkip_whenEntryOrderChangedEvenIfTrackIdsMatch() {
        // Duplicate songs: trackId list identical, entryIds reordered — must apply.
        assertFalse(
            PartyApplyPolicy.shouldSkipQueueRebuild(
                queueChanged = true,
                dualTrackIds = listOf("A", "A"),
                sessionTrackIds = listOf("A", "A"),
                prevEntryIds = listOf("e1", "e2"),
                sessionEntryIds = listOf("e2", "e1"),
            ),
        )
    }

    @Test
    fun skip_whenEchoSameEntryOrderAndDualMatches() {
        assertTrue(
            PartyApplyPolicy.shouldSkipQueueRebuild(
                queueChanged = true,
                dualTrackIds = listOf("a", "b"),
                sessionTrackIds = listOf("a", "b"),
                prevEntryIds = listOf("e1", "e2"),
                sessionEntryIds = listOf("e1", "e2"),
            ),
        )
    }

    @Test
    fun transportAfterSkip_ignoresSmallSeekSameIndex() {
        assertFalse(
            PartyApplyPolicy.shouldApplyTransportAfterSkip(
                localIndex = 2,
                intentStartIndex = 2,
                localPlaying = true,
                intentPlaying = true,
                localPositionMs = 10_000L,
                intentPositionMs = 10_500L,
            ),
        )
    }

    @Test
    fun transportAfterSkip_appliesLargeSeekOrPause() {
        assertTrue(
            PartyApplyPolicy.shouldApplyTransportAfterSkip(
                localIndex = 2,
                intentStartIndex = 2,
                localPlaying = true,
                intentPlaying = true,
                localPositionMs = 45_000L,
                intentPositionMs = 0L,
            ),
        )
        assertTrue(
            PartyApplyPolicy.shouldApplyTransportAfterSkip(
                localIndex = 2,
                intentStartIndex = 2,
                localPlaying = true,
                intentPlaying = false,
                localPositionMs = 5_000L,
                intentPositionMs = 5_000L,
            ),
        )
    }

    @Test
    fun sameEntryQueueOnly_skipsTransportSeek() {
        assertFalse(
            PartyApplyPolicy.shouldApplyTransport(
                queueChanged = true,
                transportChanged = false,
                sameTransportEntry = true,
                skipQueueRebuild = false,
                localIndex = 2,
                intentStartIndex = 2,
                localPlaying = true,
                intentPlaying = true,
                localPositionMs = 90_000L,
                intentPositionMs = 12_000L,
            ),
        )
    }

    @Test
    fun transportChange_stillAppliesAfterQueue() {
        assertTrue(
            PartyApplyPolicy.shouldApplyTransport(
                queueChanged = true,
                transportChanged = true,
                sameTransportEntry = false,
                skipQueueRebuild = false,
                localIndex = 2,
                intentStartIndex = 3,
                localPlaying = true,
                intentPlaying = true,
                localPositionMs = 0L,
                intentPositionMs = 0L,
            ),
        )
    }

    @Test
    fun rejectEarlierIndex_whenEntryUnchanged() {
        assertTrue(
            PartyApplyPolicy.shouldRejectEarlierIndex(
                localIndex = 3,
                intentStartIndex = 1,
                transportEntryChanged = false,
            ),
        )
        assertEquals(
            3,
            PartyApplyPolicy.effectiveStartIndex(3, 1, transportEntryChanged = false),
        )
    }

    @Test
    fun allowEarlierIndex_whenUserPreviousOrPlayEntry() {
        assertFalse(
            PartyApplyPolicy.shouldRejectEarlierIndex(
                localIndex = 3,
                intentStartIndex = 1,
                transportEntryChanged = true,
            ),
        )
        assertEquals(
            1,
            PartyApplyPolicy.effectiveStartIndex(3, 1, transportEntryChanged = true),
        )
    }

    @Test
    fun allowForwardOrEqualIndex_evenWithoutEntryChange() {
        assertFalse(
            PartyApplyPolicy.shouldRejectEarlierIndex(
                localIndex = 1,
                intentStartIndex = 2,
                transportEntryChanged = false,
            ),
        )
        assertEquals(
            2,
            PartyApplyPolicy.effectiveStartIndex(1, 2, transportEntryChanged = false),
        )
        assertFalse(
            PartyApplyPolicy.shouldRejectEarlierIndex(
                localIndex = 2,
                intentStartIndex = 2,
                transportEntryChanged = false,
            ),
        )
        assertEquals(
            2,
            PartyApplyPolicy.effectiveStartIndex(2, 2, transportEntryChanged = false),
        )
    }

    private fun assertEquals(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}
