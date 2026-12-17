package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.model.Track
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessTrackEnricherTest {

    @Test
    fun `enrich overlays Room rg and local audio onto thin tracks`() = runTest {
        val dao = mockk<TrackDao>()
        coEvery { dao.getTracksByIds(any()) } returns listOf(
            TrackEntity(
                id = "t1",
                title = "Tagged",
                rgTrackGain = -6f,
                rgAlbumGain = -4f,
                rgTrackPeak = 0.9f,
                rgAlbumPeak = 0.95f,
                isDownloaded = true,
            ),
            TrackEntity(
                id = "t2",
                title = "LocalOnly",
                rgLocalGain = -3f,
                rgLocalPeak = 0.8f,
                cachedFilePath = "/cache/t2",
            ),
        )
        val thin = listOf(
            Track(id = "t1", title = "Tagged"),
            Track(id = "t2", title = "LocalOnly"),
            Track(id = "missing", title = "Gone"),
        )
        val out = LoudnessTrackEnricher.enrich(dao, thin)
        assertEquals(-6f, out[0].rgTrackGain)
        assertEquals(-4f, out[0].rgAlbumGain)
        assertEquals(0.9f, out[0].rgTrackPeak)
        assertTrue(out[0].hasLocalAudio)
        assertEquals(-3f, out[1].rgLocalGain)
        assertEquals(0.8f, out[1].rgLocalPeak)
        assertTrue(out[1].hasLocalAudio)
        assertNull(out[2].rgTrackGain)
        assertFalse(out[2].hasLocalAudio)
    }

    @Test
    fun `enrich keeps existing API gains over Room`() = runTest {
        val dao = mockk<TrackDao>()
        coEvery { dao.getTracksByIds(listOf("t1")) } returns listOf(
            TrackEntity(id = "t1", title = "T", rgTrackGain = -99f, rgLocalGain = -5f),
        )
        val out = LoudnessTrackEnricher.enrich(
            dao,
            listOf(Track(id = "t1", title = "T", rgTrackGain = -1f)),
        )
        assertEquals(-1f, out.single().rgTrackGain)
        assertEquals(-5f, out.single().rgLocalGain)
    }

    @Test
    fun `enrich empty list is identity`() = runTest {
        val dao = mockk<TrackDao>(relaxed = true)
        assertTrue(LoudnessTrackEnricher.enrich(dao, emptyList()).isEmpty())
    }
}
