package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyAutoAdvanceTest {
    @Test
    fun casWhenAutoAndEntryDiverged() {
        assertTrue(
            PartyAutoAdvance.shouldCasSync(
                partyActive = true,
                nodeApplying = false,
                transitionReason = PartyAutoAdvance.REASON_AUTO,
                sessionEntryId = "e1",
                newEntryId = "e2",
            ),
        )
    }

    @Test
    fun skipWhenNodeApplyingOrAlreadySynced() {
        assertFalse(
            PartyAutoAdvance.shouldCasSync(
                partyActive = true,
                nodeApplying = true,
                transitionReason = PartyAutoAdvance.REASON_AUTO,
                sessionEntryId = "e1",
                newEntryId = "e2",
            ),
        )
        assertFalse(
            PartyAutoAdvance.shouldCasSync(
                partyActive = true,
                nodeApplying = false,
                transitionReason = PartyAutoAdvance.REASON_AUTO,
                sessionEntryId = "e2",
                newEntryId = "e2",
            ),
        )
    }

    @Test
    fun skipSeekAndPlaylistReasons() {
        assertFalse(
            PartyAutoAdvance.shouldCasSync(
                partyActive = true,
                nodeApplying = false,
                transitionReason = 2, // SEEK
                sessionEntryId = "e1",
                newEntryId = "e2",
            ),
        )
        assertFalse(
            PartyAutoAdvance.shouldCasSync(
                partyActive = true,
                nodeApplying = false,
                transitionReason = 3, // PLAYLIST_CHANGED
                sessionEntryId = "e1",
                newEntryId = "e2",
            ),
        )
    }

    @Test
    fun skipWhenPartyInactiveOrMissingEntry() {
        assertFalse(
            PartyAutoAdvance.shouldCasSync(
                partyActive = false,
                nodeApplying = false,
                transitionReason = PartyAutoAdvance.REASON_AUTO,
                sessionEntryId = "e1",
                newEntryId = "e2",
            ),
        )
        assertFalse(
            PartyAutoAdvance.shouldCasSync(
                partyActive = true,
                nodeApplying = false,
                transitionReason = PartyAutoAdvance.REASON_AUTO,
                sessionEntryId = "e1",
                newEntryId = null,
            ),
        )
    }
}
