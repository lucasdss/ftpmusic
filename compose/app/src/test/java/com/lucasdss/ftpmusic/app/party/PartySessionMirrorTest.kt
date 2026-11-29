package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PartySessionMirrorTest {
    @Test
    fun entryIdAtDualIndex_whenTrackIdsMatch() {
        val mirror = PartySessionMirror()
        mirror.updateSession(
            PartySessionDocument(
                id = "s1",
                joinCode = "code",
                revision = 2,
                queue = listOf(
                    PartyQueueEntry("e1", "a"),
                    PartyQueueEntry("e2", "b"),
                    PartyQueueEntry("e3", "c"),
                ),
                transport = PartyTransport("playing", "b", "e2", 100),
            ),
        )
        assertEquals("e2", mirror.entryIdAtDualIndex(listOf("a", "b", "c"), 1))
        assertNull(mirror.entryIdAtDualIndex(listOf("a", "c", "b"), 1))
    }

    @Test
    fun entryIdForTrackId_prefersTransport() {
        val mirror = PartySessionMirror()
        mirror.updateSession(
            PartySessionDocument(
                id = "s1",
                joinCode = "code",
                revision = 1,
                queue = listOf(
                    PartyQueueEntry("e1", "dup"),
                    PartyQueueEntry("e2", "dup"),
                ),
                transport = PartyTransport("playing", "dup", "e2", 0),
            ),
        )
        assertEquals("e2", mirror.entryIdForTrackId("dup"))
    }
}
