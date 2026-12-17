package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackEntityPlaybackMapperTest {

    @Test
    fun `toPlaybackTrack copies replaygain and local audio`() {
        val entity = TrackEntity(
            id = "t1",
            title = "Song",
            artist = "A",
            album = "Alb",
            albumId = "al",
            artistId = "ar",
            durationSeconds = 120,
            rgTrackGain = -6.5f,
            rgAlbumGain = -4f,
            rgTrackPeak = 0.9f,
            rgAlbumPeak = 0.95f,
            rgLocalGain = -2f,
            rgLocalPeak = 0.8f,
            isDownloaded = true,
        )
        val track = entity.toPlaybackTrack()
        assertEquals("t1", track.id)
        assertEquals("Alb", track.album)
        assertEquals(120, track.duration)
        assertEquals(-6.5f, track.rgTrackGain)
        assertEquals(-4f, track.rgAlbumGain)
        assertEquals(0.9f, track.rgTrackPeak)
        assertEquals(0.95f, track.rgAlbumPeak)
        assertEquals(-2f, track.rgLocalGain)
        assertEquals(0.8f, track.rgLocalPeak)
        assertTrue(track.hasLocalAudio)
    }

    @Test
    fun `toPlaybackTrack local audio follows download or cache path`() {
        assertTrue(
            TrackEntity(id = "c", title = "C", cachedFilePath = "/x").toPlaybackTrack().hasLocalAudio,
        )
        val meta = TrackEntity(id = "m", title = "M").toPlaybackTrack()
        assertFalse(meta.hasLocalAudio)
        assertNull(meta.rgTrackGain)
        assertNull(meta.rgLocalGain)
    }

    @Test
    fun `toPlaybackTrack is search offline Room to Track loudness path`() {
        // SearchViewModel.toTrack delegates here so FTS/offline play keeps Room rg_*.
        val track = TrackEntity(
            id = "s1",
            title = "Search Hit",
            rgTrackGain = 0f,
            rgAlbumGain = -2f,
            rgLocalGain = -8f,
            isDownloaded = false,
            cachedFilePath = null,
        ).toPlaybackTrack()
        assertEquals(0f, track.rgTrackGain)
        assertEquals(-2f, track.rgAlbumGain)
        assertEquals(-8f, track.rgLocalGain)
        assertFalse(track.hasLocalAudio)
    }
}
