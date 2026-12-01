package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** C1: host-immediate CAS must drop stale revisions after a newer SSE apply. */
class PartyPlaybackNodeStaleCasTest {
    private fun session(rev: Long, entryId: String) = PartySessionDocument(
        id = "s1",
        joinCode = "c",
        revision = rev,
        queue = listOf(
            PartyQueueEntry("e1", "t1"),
            PartyQueueEntry("e2", "t2"),
        ),
        transport = PartyTransport(
            "playing",
            if (entryId == "e2") "t2" else "t1",
            entryId,
            0,
        ),
    )

    @Test
    fun shouldApplyHostCasSession_dropsStaleRevision() {
        val newer = session(2, "e2")
        val stale = session(1, "e1")
        assertFalse(PartyApplyPolicy.shouldApplyHostCasSession(newer, stale))
    }

    @Test
    fun shouldApplyHostCasSession_appliesNewerRevision() {
        val older = session(1, "e1")
        val newer = session(2, "e2")
        assertTrue(PartyApplyPolicy.shouldApplyHostCasSession(older, newer))
    }

    @Test
    fun shouldApplyHostCasSession_noOpsIdenticalSameRevision() {
        val a = session(3, "e1")
        val b = session(3, "e1")
        assertFalse(PartyApplyPolicy.shouldApplyHostCasSession(a, b))
    }
}
