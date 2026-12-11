package com.lucasdss.ftpmusic.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DislikeSkipPolicyTest {
    private val current = DislikeSubject(
        trackId = "t1",
        albumId = "al1",
        artistId = "ar1",
        artistName = "Ada",
    )

    @Test
    fun `missing or unreadable pref skips`() {
        assertTrue(DislikeSkipPolicy.enabled(null))
        assertTrue(DislikeSkipPolicy.enabled("true"))
        assertTrue(DislikeSkipPolicy.enabled("garbage"))
        assertFalse(DislikeSkipPolicy.enabled("false"))
    }

    @Test
    fun `track dislike skips only the current id`() {
        assertTrue(
            DislikeSkipPolicy.shouldSkip(true, current, DislikeBan.Track("t1"), null),
        )
        assertFalse(
            DislikeSkipPolicy.shouldSkip(true, current, DislikeBan.Track("other"), null),
        )
        assertFalse(
            DislikeSkipPolicy.shouldSkip(false, current, DislikeBan.Track("t1"), null),
        )
    }

    @Test
    fun `album and artist bans skip only when they cover the current song`() {
        assertTrue(DislikeSkipPolicy.shouldSkip(true, current, DislikeBan.Album("al1"), null))
        assertFalse(DislikeSkipPolicy.shouldSkip(true, current, DislikeBan.Album("al2"), null))
        assertFalse(DislikeSkipPolicy.shouldSkip(false, current, DislikeBan.Album("al1"), null))
        assertTrue(
            DislikeSkipPolicy.shouldSkip(true, current, DislikeBan.Artist("ar1"), "Other"),
        )
        assertFalse(
            DislikeSkipPolicy.shouldSkip(true, current, DislikeBan.Artist("ar2"), "Ada"),
        )
        val nameless = current.copy(artistId = null)
        assertTrue(
            DislikeSkipPolicy.shouldSkip(true, nameless, DislikeBan.Artist("ar9"), "ada"),
        )
        assertFalse(
            DislikeSkipPolicy.shouldSkip(false, nameless, DislikeBan.Artist("ar9"), "Ada"),
        )
    }

    @Test
    fun `tail trim keeps the current row and user-queued rows`() {
        val rows = listOf(
            QueueDislikeRow(0, "t1", "al1", "ar1", "Ada", autoplay = true),
            QueueDislikeRow(1, "keep", "al1", "ar1", "Ada", autoplay = false),
            QueueDislikeRow(2, "t1", "al1", "ar1", "Ada", autoplay = true),
            QueueDislikeRow(3, "other", "zz", "zz", "Zed", autoplay = true),
        )
        assertEquals(
            listOf(2),
            DislikeSkipPolicy.laterAutoplayIndices(rows, currentIndex = 0, DislikeBan.Track("t1"), null),
        )
        assertEquals(
            listOf(2),
            dislikeTrimIndices(partyBlocks = false, rows, 0, DislikeBan.Track("t1"), null),
        )
        assertEquals(
            emptyList<Int>(),
            dislikeTrimIndices(partyBlocks = true, rows, 0, DislikeBan.Track("t1"), null),
        )
    }

    @Test
    fun `pause when skip stays on the item, except a cast skip that still has a next row`() {
        assertTrue(
            shouldPauseAfterDislikeSkip(
                casting = false,
                beforeIndex = 2,
                beforeCount = 3,
                beforeMediaId = "t1",
                afterIndex = 2,
                afterMediaId = "t1",
            ),
        )
        assertFalse(
            shouldPauseAfterDislikeSkip(
                casting = true,
                beforeIndex = 0,
                beforeCount = 3,
                beforeMediaId = "t1",
                afterIndex = 0,
                afterMediaId = "t1",
            ),
        )
        assertTrue(
            shouldPauseAfterDislikeSkip(
                casting = true,
                beforeIndex = 0,
                beforeCount = 1,
                beforeMediaId = "t1",
                afterIndex = 0,
                afterMediaId = "t1",
            ),
        )
        assertFalse(
            shouldPauseAfterDislikeSkip(
                casting = false,
                beforeIndex = 0,
                beforeCount = 2,
                beforeMediaId = "t1",
                afterIndex = 1,
                afterMediaId = "t2",
            ),
        )
    }
}
