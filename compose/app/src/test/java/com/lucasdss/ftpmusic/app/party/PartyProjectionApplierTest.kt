package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PartyProjectionApplierTest {
    private fun session(positionMs: Long = 42L) = PartySessionDocument(
        id = "s1",
        joinCode = "c",
        revision = 7,
        queue = listOf(
            PartyQueueEntry("e1", "t1"),
            PartyQueueEntry("e2", "t2"),
        ),
        transport = PartyTransport(
            state = "playing",
            trackId = "t1",
            entryId = "e1",
            positionMs = positionMs,
            updatedAt = "2026-12-04T20:19:45Z",
        ),
    )

    @Test
    fun apply_returnsNullWithoutSession() {
        assertNull(
            PartyProjectionApplier.apply(
                session = null,
                projection = PartyProjectionEvent(positionMs = 123L),
            ),
        )
    }

    @Test
    fun apply_updatesTransportPositionWithoutBumpingRevision() {
        val current = session(positionMs = 42L)
        val next = PartyProjectionApplier.apply(
            session = current,
            projection = PartyProjectionEvent(
                positionMs = 96_064L,
                state = "playing",
                trackId = "t1",
                entryId = "e1",
                updatedAt = "2026-12-04T20:20:24Z",
            ),
        )

        assertEquals(7L, next?.revision)
        assertEquals(96_064L, next?.transport?.positionMs)
        assertEquals("playing", next?.transport?.state)
        assertEquals("t1", next?.transport?.trackId)
        assertEquals("e1", next?.transport?.entryId)
        assertEquals("2026-12-04T20:20:24Z", next?.transport?.updatedAt)
    }

    @Test
    fun apply_reusesSessionWhenProjectionDoesNotChangeTransport() {
        val current = session(positionMs = 42L)
        val next = PartyProjectionApplier.apply(
            session = current,
            projection = PartyProjectionEvent(
                positionMs = 42L,
                state = "playing",
                trackId = "t1",
                entryId = "e1",
            ),
        )

        assertSame(current, next)
    }
}
