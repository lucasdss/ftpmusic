package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
