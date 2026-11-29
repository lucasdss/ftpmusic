package com.lucasdss.ftpmusic.app.data.playlistimport

import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class ExternalPlaylistMatcherTest {

    private lateinit var trackDao: TrackDao
    private lateinit var matcher: ExternalPlaylistMatcher

    @Before
    fun setUp() {
        trackDao = mockk(relaxed = true)
        matcher = ExternalPlaylistMatcher(trackDao)
    }

    private fun track(
        id: String,
        title: String = "Song",
        artist: String = "Band",
        durationSeconds: Int? = 200,
        mbid: String? = null,
    ) = TrackEntity(
        id = id,
        title = title,
        artist = artist,
        durationSeconds = durationSeconds,
        musicbrainzId = mbid,
    )

    @Test
    fun `mbid match wins without title lookup`() = runTest {
        coEvery { trackDao.getTrackByMbid("mb-1") } returns track("t1", mbid = "mb-1")
        val hit = matcher.match(ImportTrackRef(0, "Other", "X", mbid = "mb-1"))
        assertEquals("t1", hit?.id)
        coVerify(exactly = 0) { trackDao.getTracksByExactTitleArtist(any(), any()) }
    }

    @Test
    fun `exact title artist single hit`() = runTest {
        coEvery { trackDao.getTrackByMbid(any()) } returns null
        coEvery { trackDao.getTracksByExactTitleArtist("Song", "Band") } returns listOf(track("t1"))
        val hit = matcher.match(ImportTrackRef(0, "Song", "Band"))
        assertEquals("t1", hit?.id)
    }

    @Test
    fun `exact hit rejected when duration far apart`() = runTest {
        coEvery { trackDao.getTracksByExactTitleArtist("Song", "Band") } returns
            listOf(track("t1", durationSeconds = 300))
        val hit = matcher.match(
            ImportTrackRef(0, "Song", "Band", durationMs = 180_000L),
        )
        assertNull(hit)
    }

    @Test
    fun `multiple candidates unique duration winner`() = runTest {
        coEvery { trackDao.getTracksByExactTitleArtist("Song", "Band") } returns listOf(
            track("short", durationSeconds = 180),
            track("long", durationSeconds = 300),
        )
        val hit = matcher.match(
            ImportTrackRef(0, "Song", "Band", durationMs = 181_000L),
        )
        assertEquals("short", hit?.id)
    }

    @Test
    fun `multiple candidates without unique duration stay pending`() = runTest {
        coEvery { trackDao.getTracksByExactTitleArtist("Song", "Band") } returns listOf(
            track("a", durationSeconds = 200),
            track("b", durationSeconds = 201),
        )
        val hit = matcher.match(
            ImportTrackRef(0, "Song", "Band", durationMs = 200_500L),
        )
        assertNull(hit)
    }

    @Test
    fun `blank artist without mbid is pending`() = runTest {
        val hit = matcher.match(ImportTrackRef(0, "Song", artist = null))
        assertNull(hit)
        coVerify(exactly = 0) { trackDao.getTracksByExactTitleArtist(any(), any()) }
    }
}
