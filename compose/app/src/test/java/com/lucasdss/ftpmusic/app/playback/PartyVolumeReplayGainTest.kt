package com.lucasdss.ftpmusic.app.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.QueueJournalDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.model.ReplayGainParse
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PartyVolumeReplayGainTest {

    private val mockAppContext: android.app.Application = mockk(relaxed = true)
    private val mockPlayer: Player = mockk(relaxed = true)

    @Before
    fun setup() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns Uri.EMPTY
        PlayerHolder.player = mockPlayer
        PlayerHolder.exoPlayer = mockPlayer
        PlayerHolder.isCasting = false
        PlayerHolder.loudnessMode = LoudnessMode.TRACK
        PlayerHolder.loudnessCachedOnly = false
        PlayerHolder.loudnessOfflineLufsEnabled = false
        PlayerHolder.userVolume = 1f
        PlayerHolder.rgMultiplier = 1f
        every { mockPlayer.mediaItemCount } returns 1
        every { mockPlayer.currentMediaItemIndex } returns 0
    }

    @After
    fun teardown() {
        unmockkStatic(Uri::class)
        PlayerHolder.player = null
        PlayerHolder.exoPlayer = null
        PlayerHolder.isCasting = false
        PlayerHolder.loudnessMode = LoudnessMode.OFF
        PlayerHolder.userVolume = 1f
        PlayerHolder.rgMultiplier = 1f
    }

    private fun mgr() = PlaybackManager(
        QueueManager(mockk()),
        mockk<QueuePersistenceManager>(relaxed = true),
        mockk<OfflineModeManager>(relaxed = true),
        mockk<DownloadManager>(relaxed = true),
        mockk<CastPreferences>(relaxed = true),
        mockAppContext,
        mockk<QueueJournalDao>(relaxed = true),
        DualQueueManager(),
        OptimisticQueueDelegate(DualQueueManager()),
        storage = null,
        partyFence = com.lucasdss.ftpmusic.app.party.PartyActiveFence(),
    )

    @Test
    fun `setPartyVolume applies RG instead of wiping Exo to absolute user level`() {
        val extras = Bundle().apply { putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, -6f) }
        val item = MediaItem.Builder()
            .setMediaId("t1")
            .setUri("http://s/t1")
            .setMediaMetadata(MediaMetadata.Builder().setExtras(extras).build())
            .build()
        every { mockPlayer.currentMediaItem } returns item

        mgr().setPartyVolume(1f)

        assertEquals(1f, PlayerHolder.userVolume, 0.001f)
        assertTrue(PlayerHolder.rgMultiplier in 0.49f..0.51f)
        // Exo volume stays at user intent; RG applies in LoudnessDsp.
        verify { mockPlayer.volume = 1f }
    }

    @Test
    fun `Auto search3 synthesize TrackEntity keeps OpenSubsonic replayGain`() {
        val song = mapOf(
            "id" to "remote-1",
            "title" to "Remote",
            "replayGain" to mapOf(
                "trackGain" to -6.5,
                "albumGain" to -4.0,
                "trackPeak" to 0.9,
                "albumPeak" to 0.95,
            ),
        )
        val rg = ReplayGainParse.fromSongMap(song)
        val entity = TrackEntity(
            id = "remote-1",
            title = "Remote",
            rgTrackGain = rg.trackGain,
            rgAlbumGain = rg.albumGain,
            rgTrackPeak = rg.trackPeak,
            rgAlbumPeak = rg.albumPeak,
        )
        val track = entity.toPlaybackTrack()
        assertEquals(-6.5f, track.rgTrackGain)
        assertEquals(-4.0f, track.rgAlbumGain)
        val out = Bundle()
        with(ReplayGainUtil) { out.putReplayGainExtras(track) }
        assertEquals(-6.5f, out.getFloat(ReplayGainUtil.EXTRA_TRACK_GAIN))
        assertEquals(-4.0f, out.getFloat(ReplayGainUtil.EXTRA_ALBUM_GAIN))
    }
}
