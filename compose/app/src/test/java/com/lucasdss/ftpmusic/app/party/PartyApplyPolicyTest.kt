package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyApplyPolicyTest {
    @Test
    fun heartbeatInterval_shortWhileSeekUnsettled() {
        assertEquals(
            PartyApplyPolicy.HEARTBEAT_AFTER_POSITION_MS,
            PartyApplyPolicy.heartbeatIntervalMs(
                sessionPlaying = true,
                playerPositionMs = 24_665L,
                sessionPositionMs = 128_885L,
                settling = true,
            ),
        )
    }

    @Test
    fun heartbeatReportsSessionPositionOnlyWhileSettling() {
        assertEquals(
            128_885L,
            PartyApplyPolicy.heartbeatReportPositionMs(
                playerPositionMs = 24_665L,
                sessionPositionMs = 128_885L,
                settling = true,
            ),
        )
        assertEquals(
            129_200L,
            PartyApplyPolicy.heartbeatReportPositionMs(
                playerPositionMs = 129_200L,
                sessionPositionMs = 128_885L,
                settling = true,
            ),
        )
        assertEquals(
            24_665L,
            PartyApplyPolicy.heartbeatReportPositionMs(
                playerPositionMs = 24_665L,
                sessionPositionMs = 128_885L,
            ),
        )
    }

    @Test
    fun heartbeatSamplePlayer_prefersLocalExoWhenNotCasting() {
        assertEquals(
            "exo",
            PartyApplyPolicy.heartbeatSamplePlayer(
                isCasting = false,
                primaryPlayer = "stale-primary",
                localExoPlayer = "exo",
            ),
        )
        assertEquals(
            "primary-fallback",
            PartyApplyPolicy.heartbeatSamplePlayer(
                isCasting = false,
                primaryPlayer = "primary-fallback",
                localExoPlayer = null,
            ),
        )
    }

    @Test
    fun heartbeatSamplePlayer_usesPrimaryWhileCasting() {
        assertEquals(
            "cast",
            PartyApplyPolicy.heartbeatSamplePlayer(
                isCasting = true,
                primaryPlayer = "cast",
                localExoPlayer = "exo",
            ),
        )
        assertEquals(
            null,
            PartyApplyPolicy.heartbeatSamplePlayer(
                isCasting = true,
                primaryPlayer = null,
                localExoPlayer = "exo",
            ),
        )
    }

    @Test
    fun heartbeatInterval_playingCadenceAfterSeekLands() {
        assertEquals(
            PartyApplyPolicy.HEARTBEAT_PLAYING_MS,
            PartyApplyPolicy.heartbeatIntervalMs(
                sessionPlaying = true,
                playerPositionMs = 129_200L,
                sessionPositionMs = 128_885L,
            ),
        )
    }

    @Test
    fun heartbeatInterval_stopsFastRetryOutsideSettlingWindow() {
        assertEquals(
            PartyApplyPolicy.HEARTBEAT_PLAYING_MS,
            PartyApplyPolicy.heartbeatIntervalMs(
                sessionPlaying = true,
                playerPositionMs = 24_665L,
                sessionPositionMs = 128_885L,
                settling = false,
            ),
        )
    }

    @Test
    fun heartbeatInterval_pausedWhenSessionPausedAndSettled() {
        assertEquals(
            PartyApplyPolicy.HEARTBEAT_PAUSED_MS,
            PartyApplyPolicy.heartbeatIntervalMs(
                sessionPlaying = false,
                playerPositionMs = 19_722L,
                sessionPositionMs = 19_800L,
            ),
        )
    }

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
        assertFalse(
            PartyApplyPolicy.shouldApplyTransportAfterSkip(
                localIndex = 2,
                intentStartIndex = 2,
                localPlaying = true,
                intentPlaying = true,
                localPositionMs = 45_000L,
                intentPositionMs = 0L,
                considerPosition = false,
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
    fun queueEchoWithDualAlreadyMatching_doesNotRewindFromStaleSessionPos() {
        // Host-immediate queue CAS: Dual already matches, SSE echo still carries
        // near-zero session position while the speaker is mid-track.
        assertFalse(
            PartyApplyPolicy.shouldApplyTransport(
                queueChanged = true,
                transportChanged = false,
                sameTransportEntry = true,
                skipQueueRebuild = true,
                localIndex = 16,
                intentStartIndex = 16,
                localPlaying = true,
                intentPlaying = true,
                localPositionMs = 401_603L,
                intentPositionMs = 230L,
            ),
        )
    }

    @Test
    fun queueEchoWithDualAlreadyMatching_stillAppliesPause() {
        assertTrue(
            PartyApplyPolicy.shouldApplyTransport(
                queueChanged = true,
                transportChanged = false,
                sameTransportEntry = true,
                skipQueueRebuild = true,
                localIndex = 2,
                intentStartIndex = 2,
                localPlaying = true,
                intentPlaying = false,
                localPositionMs = 90_000L,
                intentPositionMs = 230L,
            ),
        )
    }

    @Test
    fun skipRebuild_withRealTransportSeek_stillApplies() {
        assertTrue(
            PartyApplyPolicy.shouldApplyTransport(
                queueChanged = true,
                transportChanged = true,
                sameTransportEntry = true,
                skipQueueRebuild = true,
                localIndex = 2,
                intentStartIndex = 2,
                localPlaying = true,
                intentPlaying = true,
                localPositionMs = 40_000L,
                intentPositionMs = 120_000L,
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

    @Test
    fun dualMatchesSessionTrackIds_requiresExactOrder() {
        assertTrue(
            PartyApplyPolicy.dualMatchesSessionTrackIds(
                dualTrackIds = listOf("a", "b"),
                sessionTrackIds = listOf("a", "b"),
            ),
        )
        assertFalse(
            PartyApplyPolicy.dualMatchesSessionTrackIds(
                dualTrackIds = listOf("a", "b"),
                sessionTrackIds = listOf("a", "b", "c"),
            ),
        )
        assertFalse(
            PartyApplyPolicy.dualMatchesSessionTrackIds(
                dualTrackIds = listOf("b", "a"),
                sessionTrackIds = listOf("a", "b"),
            ),
        )
    }

    @Test
    fun shouldApplyHostCas_sameRevQueueOnly_stillApplies() {
        val prev = PartySessionDocument(
            id = "s1",
            joinCode = "c",
            revision = 5,
            queue = listOf(PartyQueueEntry("e1", "t1")),
            transport = PartyTransport("playing", "t1", "e1", 0),
        )
        val next = prev.copy(
            queue = listOf(
                PartyQueueEntry("e1", "t1"),
                PartyQueueEntry("e2", "t2"),
            ),
        )
        assertTrue(PartyApplyPolicy.shouldApplyHostCasSession(prev, next))
    }

    @Test
    fun shouldApplyHostCas_sameRevIdentical_noops() {
        val doc = PartySessionDocument(
            id = "s1",
            joinCode = "c",
            revision = 5,
            queue = listOf(PartyQueueEntry("e1", "t1")),
            transport = PartyTransport("playing", "t1", "e1", 0),
        )
        assertFalse(PartyApplyPolicy.shouldApplyHostCasSession(doc, doc))
    }

    @Test
    fun purePositionSeek_movesInsideTwoSecondBand_pauseAndVolumeDoNot() {
        val prev = PartyTransport(
            state = "playing",
            trackId = "t1",
            entryId = "e1",
            positionMs = 10_000L,
            volume = 0.8f,
        )
        val seek = prev.copy(positionMs = 11_500L)
        assertTrue(PartyApplyPolicy.isPurePositionSeek(prev, seek))
        assertTrue(
            PartyApplyPolicy.shouldSeekPlayer(
                pureSeek = true,
                playerPositionMs = 10_000L,
                sessionPositionMs = 11_500L,
            ),
        )
        assertFalse(
            PartyApplyPolicy.shouldSeekPlayer(
                pureSeek = true,
                playerPositionMs = 11_500L,
                sessionPositionMs = 11_500L,
            ),
        )

        val pause = prev.copy(state = "paused", positionMs = 11_500L)
        assertFalse(PartyApplyPolicy.isPurePositionSeek(prev, pause))
        assertFalse(
            PartyApplyPolicy.shouldSeekPlayer(
                pureSeek = false,
                playerPositionMs = 10_000L,
                sessionPositionMs = 11_500L,
            ),
        )

        val volume = prev.copy(volume = 0.4f, positionMs = 11_500L)
        assertFalse(PartyApplyPolicy.isPurePositionSeek(prev, volume))
    }

    private fun assertEquals(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}
