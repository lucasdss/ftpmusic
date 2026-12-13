package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyQueueDiffTest {
    @Test
    fun singleInsert_append() {
        assertEquals(
            3,
            PartyQueueDiff.singleInsertIndex(listOf("a", "b", "c"), listOf("a", "b", "c", "d")),
        )
    }

    @Test
    fun singleInsert_playNextAfterCurrent() {
        assertEquals(
            1,
            PartyQueueDiff.singleInsertIndex(listOf("a", "b", "c"), listOf("a", "x", "b", "c")),
        )
    }

    @Test
    fun bandsPreserveFlatOrder_playNextFifo() {
        assertTrue(
            PartyQueueDiff.bandsPreserveFlatOrder(
                listOf("a", "b", "p1", "p2", "c"),
                listOf("CONTEXT", "CONTEXT", "PRIORITY", "PRIORITY", "CONTEXT"),
            ),
        )
    }

    @Test
    fun bandsPreserveFlatOrder_rejectsSplitOrLeadingPriority() {
        assertFalse(
            PartyQueueDiff.bandsPreserveFlatOrder(
                listOf("p", "a"),
                listOf("PRIORITY", "CONTEXT"),
            ),
        )
        assertFalse(
            PartyQueueDiff.bandsPreserveFlatOrder(
                listOf("a", "p1", "b", "p2"),
                listOf("CONTEXT", "PRIORITY", "CONTEXT", "PRIORITY"),
            ),
        )
    }

    @Test
    fun singleInsert_nullOnReorderOrMulti() {
        assertNull(PartyQueueDiff.singleInsertIndex(listOf("a", "b", "c"), listOf("a", "c", "b")))
        assertNull(PartyQueueDiff.singleInsertIndex(listOf("a", "b"), listOf("a", "x", "y", "b")))
        assertNull(PartyQueueDiff.singleInsertIndex(listOf("a", "b", "c"), listOf("a", "b")))
    }

    @Test
    fun singleMove_forward() {
        assertEquals(
            1 to 2,
            PartyQueueDiff.singleMove(listOf("a", "b", "c", "d"), listOf("a", "c", "b", "d")),
        )
    }

    @Test
    fun singleMove_backward() {
        assertEquals(
            3 to 1,
            PartyQueueDiff.singleMove(listOf("a", "b", "c", "d"), listOf("a", "d", "b", "c")),
        )
    }

    @Test
    fun singleMove_nullOnInsertOrMulti() {
        assertNull(PartyQueueDiff.singleMove(listOf("a", "b"), listOf("a", "b", "c")))
        assertNull(PartyQueueDiff.singleMove(listOf("a", "b", "c"), listOf("c", "b", "a")))
        assertNull(PartyQueueDiff.singleMove(listOf("a", "b", "c"), listOf("a", "b", "c")))
    }

    @Test
    fun decomposeMoves_identical_empty() {
        assertEquals(
            emptyList<Pair<Int, Int>>(),
            PartyQueueDiff.decomposeMoves(listOf("a", "b"), listOf("a", "b")),
        )
    }

    @Test
    fun decomposeMoves_adjacentSwap_matchesSingleMove() {
        val old = listOf("a", "b", "c", "d")
        val new = listOf("a", "c", "b", "d")
        val one = PartyQueueDiff.singleMove(old, new)
        assertEquals(listOf(one), PartyQueueDiff.decomposeMoves(old, new))
    }

    @Test
    fun decomposeMoves_reverse3_withinCap() {
        val moves = PartyQueueDiff.decomposeMoves(listOf("a", "b", "c"), listOf("c", "b", "a"))
        assertEquals(listOf(2 to 0, 2 to 1), moves)
        val cur = mutableListOf("a", "b", "c")
        for ((from, to) in moves!!) {
            val id = cur.removeAt(from)
            cur.add(to, id)
        }
        assertEquals(listOf("c", "b", "a"), cur)
    }

    @Test
    fun decomposeMoves_overCap_null() {
        // Reverse 5 needs more than MAX_DECOMPOSE_MOVES=3 greedy moves.
        assertNull(
            PartyQueueDiff.decomposeMoves(
                listOf("a", "b", "c", "d", "e"),
                listOf("e", "d", "c", "b", "a"),
            ),
        )
    }

    @Test
    fun decomposeMoves_duplicates_null() {
        assertNull(PartyQueueDiff.decomposeMoves(listOf("A", "A", "B"), listOf("A", "B", "A")))
    }

    @Test
    fun singleMove_nullOnDuplicateIds() {
        assertNull(PartyQueueDiff.singleMove(listOf("A", "A"), listOf("A", "A")))
        assertNull(PartyQueueDiff.singleMove(listOf("A", "B", "A"), listOf("A", "A", "B")))
    }

    @Test
    fun singleMove_worksOnDistinctEntryIdsWithSameTrackPayload() {
        assertEquals(
            0 to 1,
            PartyQueueDiff.singleMove(listOf("e1", "e2"), listOf("e2", "e1")),
        )
    }

    @Test
    fun seatPosition_prefersLiveWhenSameTrack() {
        assertEquals(
            90_000L,
            PartyQueueDiff.seatPositionMs(
                currentMediaId = "t1",
                seatTrackId = "t1",
                livePositionMs = 90_000L,
                sessionPositionMs = 12_000L,
            ),
        )
    }

    @Test
    fun seatPosition_usesSessionWhenTrackChanged() {
        assertEquals(
            0L,
            PartyQueueDiff.seatPositionMs(
                currentMediaId = "t1",
                seatTrackId = "t2",
                livePositionMs = 90_000L,
                sessionPositionMs = 0L,
            ),
        )
    }
}
