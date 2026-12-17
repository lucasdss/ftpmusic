package com.lucasdss.ftpmusic.app.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayGainParseTest {
    @Test
    fun `fromSongMap reads OpenSubsonic replayGain`() {
        val song = mapOf(
            "id" to "t1",
            "replayGain" to mapOf(
                "trackGain" to -3.5,
                "albumGain" to -6.0,
                "trackPeak" to 0.8,
                "albumPeak" to 0.9,
            ),
        )
        val g = ReplayGainParse.fromSongMap(song)
        assertEquals(-3.5f, g.trackGain)
        assertEquals(-6.0f, g.albumGain)
        assertEquals(0.8f, g.trackPeak)
        assertEquals(0.9f, g.albumPeak)
        assertTrue(g.hasAny)
    }

    @Test
    fun `fromSongMap ignores non-positive peaks and missing map`() {
        assertFalse(ReplayGainParse.fromSongMap(null).hasAny)
        assertFalse(ReplayGainParse.fromSongMap(mapOf("id" to "t")).hasAny)
        val g = ReplayGainParse.fromSongMap(
            mapOf("replayGain" to mapOf("trackGain" to 0.0, "trackPeak" to 0.0)),
        )
        assertEquals(0f, g.trackGain)
        assertNull(g.trackPeak)
    }

    @Test
    fun `fromSongMap drops non-finite gains and peaks`() {
        val g = ReplayGainParse.fromSongMap(
            mapOf(
                "replayGain" to mapOf(
                    "trackGain" to Float.NaN,
                    "albumGain" to Float.POSITIVE_INFINITY,
                    "trackPeak" to Float.NaN,
                    "albumPeak" to -1.0,
                ),
            ),
        )
        assertNull(g.trackGain)
        assertNull(g.albumGain)
        assertNull(g.trackPeak)
        assertNull(g.albumPeak)
        assertFalse(g.hasAny)
    }

    @Test
    fun `withReplayGain and withRoomLoudness prefer existing track fields`() {
        val base = Track(id = "t", title = "S", rgTrackGain = -1f)
        val withApi = with(ReplayGainParse) {
            base.withReplayGain(ReplayGainParse.Gains(trackGain = -9f, albumGain = -4f))
        }
        assertEquals(-9f, withApi.rgTrackGain)
        assertEquals(-4f, withApi.rgAlbumGain)

        val enriched = with(ReplayGainParse) {
            withApi.withRoomLoudness(
                rgTrackGain = -99f,
                rgLocalGain = -5f,
                hasLocalAudio = true,
            )
        }
        assertEquals(-9f, enriched.rgTrackGain) // API already set — keep
        assertEquals(-5f, enriched.rgLocalGain)
        assertTrue(enriched.hasLocalAudio)
    }
}
