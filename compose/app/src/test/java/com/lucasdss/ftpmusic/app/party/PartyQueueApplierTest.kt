package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyQueueApplierTest {
    private fun session(
        revision: Long = 1,
        entryId: String = "e2",
        state: String = "playing",
        positionMs: Long = 1000,
    ) = PartySessionDocument(
        id = "s1",
        joinCode = "code",
        revision = revision,
        queue = listOf(
            PartyQueueEntry("e1", "t1", "One", "A"),
            PartyQueueEntry("e2", "t2", "Two", "B"),
            PartyQueueEntry("e3", "t3", "Three", "C"),
        ),
        transport = PartyTransport(state = state, trackId = "t2", entryId = entryId, positionMs = positionMs),
    )

    @Test
    fun toIntent_mapsStartIndexAndPlaying() {
        val intent = PartyQueueApplier.toIntent(session())
        assertEquals(listOf("t1", "t2", "t3"), intent.trackIds)
        assertEquals(1, intent.startIndex)
        assertTrue(intent.playing)
        assertEquals(1000L, intent.positionMs)
    }

    @Test
    fun queueChanged_detectsReorder() {
        val a = session(revision = 1)
        val b = session(revision = 2).copy(
            queue = listOf(
                PartyQueueEntry("e2", "t2"),
                PartyQueueEntry("e1", "t1"),
                PartyQueueEntry("e3", "t3"),
            ),
        )
        assertTrue(PartyQueueApplier.queueChanged(a, b))
    }

    @Test
    fun queueChanged_falseWhenSameQueueIdentity() {
        val a = session(revision = 5)
        assertFalse(PartyQueueApplier.queueChanged(a, a.copy()))
    }

    @Test
    fun queueChanged_falseOnSkipOnly() {
        val a = session(revision = 1, entryId = "e2")
        val b = session(revision = 2, entryId = "e3", state = "playing", positionMs = 0)
        assertFalse(PartyQueueApplier.queueChanged(a, b))
        assertTrue(PartyQueueApplier.transportChanged(a, b))
        assertEquals(2, PartyQueueApplier.toIntent(b).startIndex)
    }

    @Test
    fun transportChanged_detectsPause() {
        val a = session(state = "playing")
        val b = session(revision = 2, state = "paused")
        assertTrue(PartyQueueApplier.transportChanged(a, b))
    }
}
