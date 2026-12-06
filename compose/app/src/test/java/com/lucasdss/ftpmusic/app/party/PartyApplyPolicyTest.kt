package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun shouldSeekPlayer_allowCommandSeekFalse_neverSeeks() {
        assertFalse(
            PartyApplyPolicy.shouldSeekPlayer(
                pureSeek = true,
                playerPositionMs = 45_000L,
                sessionPositionMs = 0L,
                allowCommandSeek = false,
            ),
        )
        assertFalse(
            PartyApplyPolicy.shouldSeekPlayer(
                pureSeek = false,
                playerPositionMs = 45_000L,
                sessionPositionMs = 0L,
                allowCommandSeek = false,
            ),
        )
    }

    @Test
    fun shouldSeekPlayer_negativeSessionPosition_neverSeeks() {
        assertFalse(
            PartyApplyPolicy.shouldSeekPlayer(
                pureSeek = true,
                playerPositionMs = 10_000L,
                sessionPositionMs = -1L,
                allowCommandSeek = true,
            ),
        )
    }

    @Test
    fun shouldSeekPlayer_nonPure_deadbandBoundary() {
        // Exactly HEARTBEAT_SEEK_GAP_MS → no seek; one ms past → seek.
        assertFalse(
            PartyApplyPolicy.shouldSeekPlayer(
                pureSeek = false,
                playerPositionMs = 10_000L,
                sessionPositionMs = 10_000L + PartyApplyPolicy.HEARTBEAT_SEEK_GAP_MS,
                allowCommandSeek = true,
            ),
        )
        assertTrue(
            PartyApplyPolicy.shouldSeekPlayer(
                pureSeek = false,
                playerPositionMs = 10_000L,
                sessionPositionMs = 10_000L + PartyApplyPolicy.HEARTBEAT_SEEK_GAP_MS + 1,
                allowCommandSeek = true,
            ),
        )
    }

    @Test
    fun shouldSeekPlayer_hostCasPauseWiring_allowEqualsPureSeek() {
        // Production: allowCommandSeek = isPurePositionSeek(...). Pause → false → no seek
        // even when the CAS round-trip leaves a >2s playhead gap.
        val playing = PartyTransport("playing", "t1", "e1", 40_000L)
        val paused = playing.copy(state = "paused", positionMs = 0L)
        val pure = PartyApplyPolicy.isPurePositionSeek(playing, paused)
        assertFalse(pure)
        assertFalse(
            PartyApplyPolicy.shouldSeekPlayer(
                pureSeek = pure,
                playerPositionMs = 40_000L,
                sessionPositionMs = 0L,
                allowCommandSeek = pure,
            ),
        )
        val scrubbed = playing.copy(positionMs = 12_000L)
        val scrubPure = PartyApplyPolicy.isPurePositionSeek(playing, scrubbed)
        assertTrue(scrubPure)
        assertTrue(
            PartyApplyPolicy.shouldSeekPlayer(
                pureSeek = scrubPure,
                playerPositionMs = 40_000L,
                sessionPositionMs = 12_000L,
                allowCommandSeek = scrubPure,
            ),
        )
    }

    @Test
    fun allowSseCompactDeltaCommandSeek_revPlusPureSeekOnly() {
        val prev = PartySessionDocument(
            id = "s1",
            joinCode = "c",
            revision = 10,
            queue = listOf(PartyQueueEntry("e1", "t1")),
            transport = PartyTransport("playing", "t1", "e1", 40_000L, volume = 0.8f),
        )
        // Same rev, position drifted (welcome / heartbeat) — not a command.
        assertFalse(
            PartyApplyPolicy.allowSseCompactDeltaCommandSeek(
                prev,
                prev.copy(transport = prev.transport.copy(positionMs = 230L)),
            ),
        )
        // Lower / equal rev must never command-seek (stale / echo).
        assertFalse(
            PartyApplyPolicy.allowSseCompactDeltaCommandSeek(
                prev,
                prev.copy(
                    revision = 9,
                    transport = prev.transport.copy(positionMs = 12_000L),
                ),
            ),
        )
        assertFalse(
            PartyApplyPolicy.allowSseCompactDeltaCommandSeek(
                prev,
                prev.copy(revision = 10, transport = prev.transport.copy(positionMs = 12_000L)),
            ),
        )
        // Higher rev but pause (not pureSeek).
        assertFalse(
            PartyApplyPolicy.allowSseCompactDeltaCommandSeek(
                prev,
                prev.copy(
                    revision = 11,
                    transport = prev.transport.copy(state = "paused", positionMs = 230L),
                ),
            ),
        )
        // Higher rev + volume change (not pureSeek — volume in identity).
        assertFalse(
            PartyApplyPolicy.allowSseCompactDeltaCommandSeek(
                prev,
                prev.copy(
                    revision = 11,
                    transport = prev.transport.copy(positionMs = 12_000L, volume = 0.2f),
                ),
            ),
        )
        // Higher rev + entry change (skip/playEntry) — not pure position.
        assertFalse(
            PartyApplyPolicy.allowSseCompactDeltaCommandSeek(
                prev,
                prev.copy(
                    revision = 11,
                    transport = prev.transport.copy(entryId = "e2", trackId = "t2", positionMs = 0L),
                ),
            ),
        )
        // Higher rev + pure position — guest SPA scrub command.
        assertTrue(
            PartyApplyPolicy.allowSseCompactDeltaCommandSeek(
                prev,
                prev.copy(
                    revision = 11,
                    transport = prev.transport.copy(positionMs = 12_000L),
                ),
            ),
        )
        // Welcome first snapshot (prev null).
        assertFalse(
            PartyApplyPolicy.allowSseCompactDeltaCommandSeek(
                null,
                prev.copy(revision = 1, transport = prev.transport.copy(positionMs = 0L)),
            ),
        )
        // Helper alone would allow higher-rev stale pureSeek (gap POST during SSE
        // outage). Welcome/snapshot call sites must pass allowCommandSeek=false —
        // locked in applyPartyTransport_welcomeSync_staleZero_doesNotSeek.
        assertTrue(
            PartyApplyPolicy.allowSseCompactDeltaCommandSeek(
                prev,
                prev.copy(
                    revision = 12,
                    transport = prev.transport.copy(positionMs = 500L),
                ),
            ),
        )
    }

    @Test
    fun hostCas_pureSeekOnly_isPurePositionSeek() {
        val playing = PartyTransport("playing", "t1", "e1", 40_000L, volume = 0.8f)
        assertTrue(PartyApplyPolicy.isPurePositionSeek(playing, playing.copy(positionMs = 12_000L)))
        assertFalse(PartyApplyPolicy.isPurePositionSeek(playing, playing.copy(state = "paused")))
        assertFalse(
            PartyApplyPolicy.isPurePositionSeek(
                playing,
                playing.copy(state = "paused", positionMs = 0L),
            ),
        )
        assertFalse(PartyApplyPolicy.isPurePositionSeek(null, playing))
        assertFalse(
            PartyApplyPolicy.isPurePositionSeek(
                playing,
                playing.copy(volume = 0.2f, positionMs = 12_000L),
            ),
        )
    }

    @Test
    fun playResume_largeGap_allowEqualsPure_doesNotSeek() {
        val paused = PartyTransport("paused", "t1", "e1", 40_000L)
        val resume = paused.copy(state = "playing", positionMs = 0L)
        val pure = PartyApplyPolicy.isPurePositionSeek(paused, resume)
        assertFalse(pure)
        assertFalse(
            PartyApplyPolicy.shouldSeekPlayer(
                pureSeek = pure,
                playerPositionMs = 40_000L,
                sessionPositionMs = 0L,
                allowCommandSeek = pure,
            ),
        )
    }

    @Test
    fun volumeAndLargeGap_allowEqualsPure_doesNotSeek() {
        val playing = PartyTransport("playing", "t1", "e1", 40_000L, volume = 0.8f)
        val vol = playing.copy(volume = 0.2f, positionMs = 0L)
        val pure = PartyApplyPolicy.isPurePositionSeek(playing, vol)
        assertFalse(pure)
        assertFalse(
            PartyApplyPolicy.shouldSeekPlayer(
                pureSeek = pure,
                playerPositionMs = 40_000L,
                sessionPositionMs = 0L,
                allowCommandSeek = pure,
            ),
        )
    }

    @Test
    fun hostCas_queueGrowthPositionRestamp_isNotDistinguishedFromScrub() {
        // Today isPurePositionSeek ignores queue; a same-entry queue CAS that
        // restamps positionMs looks like a scrub. Pin so a future predicate
        // change is intentional.
        val before = PartyTransport("playing", "t1", "e1", 40_000L, volume = 0.8f)
        val restamp = before.copy(positionMs = 40_800L)
        assertTrue(PartyApplyPolicy.isPurePositionSeek(before, restamp))
    }

    @Test
    fun allowSse_queueOnlyRevision_false() {
        val prev = PartySessionDocument(
            id = "s1",
            joinCode = "c",
            revision = 10,
            queue = listOf(PartyQueueEntry("e1", "t1")),
            transport = PartyTransport("playing", "t1", "e1", 40_000L),
        )
        val next = prev.copy(
            revision = 11,
            queue = listOf(PartyQueueEntry("e1", "t1"), PartyQueueEntry("e2", "t2")),
        )
        assertFalse(PartyApplyPolicy.allowSseCompactDeltaCommandSeek(prev, next))
    }

    @Test
    fun allowSse_matchesCompactParserGap_helperWouldAllowButParserNulls() {
        val prev = PartySessionDocument(
            id = "s1",
            joinCode = "c",
            revision = 10,
            queue = listOf(PartyQueueEntry("e1", "t1")),
            transport = PartyTransport("playing", "t1", "e1", 40_000L),
        )
        val gapDoc = prev.copy(
            revision = 12,
            transport = prev.transport.copy(positionMs = 12_000L),
        )
        // Helper alone would allow; production never reaches it — parser nulls
        // on rev gap and snapshot uses allowCommandSeek=false.
        assertTrue(PartyApplyPolicy.allowSseCompactDeltaCommandSeek(prev, gapDoc))
        val data = """
            {"revision":12,"changes":[
              {"type":"transport","data":{"state":"playing","entryId":"e1","trackId":"t1","positionMs":12000}}
            ]}
        """.trimIndent()
        assertNull(PartyJson.applyCompactDelta(prev, data))
    }

    private fun assertEquals(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}
