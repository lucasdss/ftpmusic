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
}
