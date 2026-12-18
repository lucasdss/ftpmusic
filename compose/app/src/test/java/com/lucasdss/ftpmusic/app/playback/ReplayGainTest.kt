package com.lucasdss.ftpmusic.app.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.lucasdss.ftpmusic.app.data.model.Track
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReplayGainTest {

    @Before
    fun resetHolder() {
        PlayerHolder.rgMultiplier = 1f
        PlayerHolder.userVolume = 1f
        PlayerHolder.loudnessMode = LoudnessMode.OFF
        PlayerHolder.loudnessCachedOnly = false
        PlayerHolder.loudnessOfflineLufsEnabled = false
        PlayerHolder.loudnessAlbumContext = false
        PlayerHolder.isCasting = false
        PlayerHolder.loudnessTargetLufs = LoudnessReference.RG18.lufs
        com.lucasdss.ftpmusic.app.playback.loudness.LoudnessDsp.resetForTests()
    }

    private fun mediaItem(id: String, extras: Bundle?): MediaItem {
        val meta = MediaMetadata.Builder().setExtras(extras).build()
        return MediaItem.Builder().setMediaId(id).setMediaMetadata(meta).build()
    }

    @Test
    fun `prefers track gain over album gain including zero`() {
        assertEquals(-3f, ReplayGainUtil.selectGain(trackGain = -3f, albumGain = -6f))
        assertEquals(0f, ReplayGainUtil.selectGain(trackGain = 0f, albumGain = -6f))
    }

    @Test
    fun `falls back to album when track null`() {
        assertEquals(-6f, ReplayGainUtil.selectGain(trackGain = null, albumGain = -6f))
    }

    @Test
    fun `returns null when both null`() {
        assertNull(ReplayGainUtil.selectGain(null, null))
    }

    @Test
    fun `zero album alone is valid`() {
        assertEquals(0f, ReplayGainUtil.selectGain(null, 0f))
    }

    @Test
    fun `clamps extreme gains`() {
        assertEquals(-20f, ReplayGainUtil.clampReplayGainDb(-30f, null))
        assertEquals(6f, ReplayGainUtil.clampReplayGainDb(30f, null)) // +6 without peak
    }

    @Test
    fun `clamp treats non-finite gain as zero and ignores bad peak`() {
        assertEquals(0f, ReplayGainUtil.clampReplayGainDb(Float.NaN, null))
        assertEquals(6f, ReplayGainUtil.clampReplayGainDb(30f, Float.NaN)) // no usable peak → +6 cap
    }

    @Test
    fun `album mode prefers album peak then track peak`() {
        val albumPeak = Bundle().apply {
            putFloat(ReplayGainUtil.EXTRA_ALBUM_GAIN, 12f)
            putFloat(ReplayGainUtil.EXTRA_ALBUM_PEAK, 0.5f)
            putFloat(ReplayGainUtil.EXTRA_TRACK_PEAK, 0.99f)
        }
        val albumMult = ReplayGainUtil.multiplierFromExtras(
            albumPeak,
            mode = LoudnessMode.ALBUM,
        )
        val expectedAlbum = ReplayGainUtil.dbToLinear(
            ReplayGainUtil.clampReplayGainDb(12f, peak = 0.5f),
        )
        assertEquals(expectedAlbum, albumMult, 0.001f)

        val trackPeakOnly = Bundle().apply {
            putFloat(ReplayGainUtil.EXTRA_ALBUM_GAIN, 12f)
            putFloat(ReplayGainUtil.EXTRA_TRACK_PEAK, 0.5f)
        }
        val fallbackMult = ReplayGainUtil.multiplierFromExtras(
            trackPeakOnly,
            mode = LoudnessMode.ALBUM,
        )
        assertEquals(expectedAlbum, fallbackMult, 0.001f)
    }

    @Test
    fun `peak limits boost`() {
        // peak 0.5 → max boost ~5.9 dB before 0.99
        val capped = ReplayGainUtil.clampReplayGainDb(12f, peak = 0.5f)
        assertTrue(capped in 5f..6.5f)
    }

    @Test
    fun `dB to multiplier`() {
        assertTrue(ReplayGainUtil.dbToLinear(6f) in 1.9f..2.1f)
        assertEquals(1.0f, ReplayGainUtil.dbToLinear(0f), 0.001f)
        assertTrue(ReplayGainUtil.dbToLinear(-6f) in 0.49f..0.51f)
    }

    @Test
    fun `multiplierFromExtras uses presence not zero sentinel`() {
        val extras = Bundle().apply {
            putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, 0f)
        }
        assertEquals(1.0f, ReplayGainUtil.multiplierFromExtras(extras), 0.001f)
    }

    @Test
    fun `multiplierFromExtras missing returns 1`() {
        assertEquals(1f, ReplayGainUtil.multiplierFromExtras(null), 0.001f)
        assertEquals(1f, ReplayGainUtil.multiplierFromExtras(Bundle()), 0.001f)
    }

    @Test
    fun `withReplayGainExtras round trips queue snapshot keys`() {
        val source = Track(
            id = "t",
            title = "S",
            rgTrackGain = -4.5f,
            rgAlbumGain = 0f,
            rgTrackPeak = 0.9f,
            rgAlbumPeak = 1.1f,
            rgLocalGain = -2f,
            rgLocalPeak = 0.7f,
            hasLocalAudio = true,
        )
        val extras = Bundle()
        with(ReplayGainUtil) { extras.putReplayGainExtras(source) }
        val read = ReplayGainUtil.withReplayGainExtras(Track(id = "t", title = "S"), extras)
        assertEquals(-4.5f, read.rgTrackGain)
        assertEquals(0f, read.rgAlbumGain)
        assertEquals(0.9f, read.rgTrackPeak)
        assertEquals(1.1f, read.rgAlbumPeak)
        assertEquals(-2f, read.rgLocalGain)
        assertEquals(0.7f, read.rgLocalPeak)
        assertTrue(read.hasLocalAudio)
    }

    @Test
    fun `withReplayGainExtras leaves missing keys null`() {
        val read = ReplayGainUtil.withReplayGainExtras(Track(id = "t", title = "S"), Bundle())
        assertNull(read.rgTrackGain)
        assertNull(read.rgAlbumGain)
        assertNull(read.rgLocalGain)
        assertFalse(read.hasLocalAudio)
    }

    @Test
    fun `trackAndUrlFromMediaItem reads replaygain extras`() {
        val mgr = PlaybackManager(
            QueueManager(mockk(relaxed = true)),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            CoroutineScope(Dispatchers.Unconfined),
        )
        val extras = Bundle()
        with(ReplayGainUtil) {
            extras.putReplayGainExtras(
                Track(
                    id = "r",
                    title = "Rich",
                    rgTrackGain = -6f,
                    rgAlbumGain = -3f,
                    rgTrackPeak = 0.8f,
                    rgLocalGain = -1f,
                    hasLocalAudio = true,
                ),
            )
        }
        val item = mediaItem("r", extras)
        val (track, _) = mgr.trackAndUrlFromMediaItem(item)
        assertEquals("r", track.id)
        assertEquals(-6f, track.rgTrackGain)
        assertEquals(-3f, track.rgAlbumGain)
        assertEquals(0.8f, track.rgTrackPeak)
        assertNull(track.rgAlbumPeak)
        assertEquals(-1f, track.rgLocalGain)
        assertTrue(track.hasLocalAudio)
    }

    @Test
    fun `putReplayGainExtras skips nulls`() {
        val b = Bundle()
        with(ReplayGainUtil) {
            b.putReplayGainExtras(-3f, null, 0.8f, null)
        }
        assertTrue(b.containsKey(ReplayGainUtil.EXTRA_TRACK_GAIN))
        assertTrue(!b.containsKey(ReplayGainUtil.EXTRA_ALBUM_GAIN))
        assertTrue(b.containsKey(ReplayGainUtil.EXTRA_TRACK_PEAK))
    }

    @Test
    fun `applyReplayGain with null player does not throw`() {
        ReplayGainUtil.applyReplayGain(null, trackGain = -3f, albumGain = null)
    }

    @Test
    fun `automatic mode prefers album in album context`() {
        assertEquals(
            -6f,
            ReplayGainUtil.selectGainForMode(
                LoudnessMode.AUTOMATIC,
                trackGain = -3f,
                albumGain = -6f,
                albumContext = true,
            ),
        )
        assertEquals(
            -3f,
            ReplayGainUtil.selectGainForMode(
                LoudnessMode.AUTOMATIC,
                trackGain = -3f,
                albumGain = -6f,
                albumContext = false,
            ),
        )
    }

    @Test
    fun `album mode prefers album gain`() {
        assertEquals(
            -6f,
            ReplayGainUtil.selectGainForMode(
                LoudnessMode.ALBUM,
                trackGain = -3f,
                albumGain = -6f,
                albumContext = false,
            ),
        )
    }

    @Test
    fun `legacy true storage maps to automatic`() {
        assertEquals(LoudnessMode.AUTOMATIC, LoudnessMode.fromStorage("true"))
        assertEquals(LoudnessMode.OFF, LoudnessMode.fromStorage("false"))
        assertEquals(LoudnessMode.TRACK, LoudnessMode.fromStorage("track"))
    }

    @Test
    fun `cached only gate via hasLocalAudio extras`() {
        val remote = Bundle()
        assertTrue(!ReplayGainUtil.hasLocalAudio(remote))
        val local = Bundle().apply { putBoolean(ReplayGainUtil.EXTRA_HAS_LOCAL_AUDIO, true) }
        assertTrue(ReplayGainUtil.hasLocalAudio(local))
    }

    @Test
    fun `local fill used when tags missing`() {
        val extras = Bundle().apply {
            putFloat(ReplayGainUtil.EXTRA_LOCAL_GAIN, -3f)
        }
        val mult = ReplayGainUtil.multiplierFromExtras(
            extras,
            mode = LoudnessMode.TRACK,
            allowLocalFill = true,
        )
        assertTrue(mult in 0.69f..0.72f)
    }

    @Test
    fun `local fill ignored when tags present`() {
        val extras = Bundle().apply {
            putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, 0f)
            putFloat(ReplayGainUtil.EXTRA_LOCAL_GAIN, -12f)
        }
        val mult = ReplayGainUtil.multiplierFromExtras(
            extras,
            mode = LoudnessMode.TRACK,
            allowLocalFill = true,
        )
        assertEquals(1.0f, mult, 0.001f)
    }

    @Test
    fun `cached only skip helper`() {
        assertTrue(ReplayGainUtil.shouldSkipCachedOnly(true, Bundle()))
        assertFalse(
            ReplayGainUtil.shouldSkipCachedOnly(
                true,
                Bundle().apply { putBoolean(ReplayGainUtil.EXTRA_HAS_LOCAL_AUDIO, true) },
            ),
        )
        assertFalse(ReplayGainUtil.shouldSkipCachedOnly(false, Bundle()))
    }

    @Test
    fun `off mode multiplier is identity`() {
        val extras = Bundle().apply { putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, -6f) }
        assertEquals(
            1f,
            ReplayGainUtil.multiplierFromExtras(extras, mode = LoudnessMode.OFF),
            0.001f,
        )
    }

    @Test
    fun `refreshLocalGainOnPlayer with null player does not throw`() {
        ReplayGainUtil.refreshLocalGainOnPlayer(null, "t1", -3f, 0.8f)
    }

    @Test
    fun `applyPlaybackVolume casting resets multiplier without touching Exo mute`() {
        val player = mockk<Player>(relaxed = true)
        val extras = Bundle().apply { putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, -6f) }
        ReplayGainUtil.applyPlaybackVolume(
            exo = player,
            userVolume = 0.8f,
            item = mediaItem("t1", extras),
            levelingOn = true,
            casting = true,
            mode = LoudnessMode.TRACK,
        )
        // Cast path must not undo MediaService's local Exo mute.
        verify(exactly = 0) { player.volume = match { true } }
        assertEquals(1f, PlayerHolder.rgMultiplier, 0.001f)
        assertEquals(
            1f,
            com.lucasdss.ftpmusic.app.playback.loudness.LoudnessDsp.currentRgLinear(),
            0.001f,
        )
    }

    @Test
    fun `leaving cast reapply restores multiplier and user volume`() {
        val player = mockk<Player>(relaxed = true)
        val extras = Bundle().apply { putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, -6f) }
        val item = mediaItem("t1", extras)
        ReplayGainUtil.applyPlaybackVolume(
            exo = player,
            userVolume = 0.8f,
            item = item,
            levelingOn = true,
            casting = true,
            mode = LoudnessMode.TRACK,
        )
        assertEquals(1f, PlayerHolder.rgMultiplier, 0.001f)
        ReplayGainUtil.applyPlaybackVolume(
            exo = player,
            userVolume = 0.8f,
            item = item,
            levelingOn = true,
            casting = false,
            mode = LoudnessMode.TRACK,
        )
        verify { player.volume = 0.8f }
        assertTrue(PlayerHolder.rgMultiplier in 0.49f..0.51f)
        assertTrue(
            com.lucasdss.ftpmusic.app.playback.loudness.LoudnessDsp.currentRgLinear()
                in 0.49f..0.51f,
        )
    }

    @Test
    fun `applyPlaybackVolume cached-only without local audio skips leveling`() {
        val player = mockk<Player>(relaxed = true)
        val extras = Bundle().apply { putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, -6f) }
        ReplayGainUtil.applyPlaybackVolume(
            exo = player,
            userVolume = 1f,
            item = mediaItem("t1", extras),
            levelingOn = true,
            casting = false,
            mode = LoudnessMode.TRACK,
            cachedOnly = true,
        )
        verify { player.volume = 1f }
        assertEquals(1f, PlayerHolder.rgMultiplier, 0.001f)
    }

    @Test
    fun `applyPlaybackVolume cached-only with local audio still levels`() {
        val player = mockk<Player>(relaxed = true)
        val extras = Bundle().apply {
            putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, -6f)
            putBoolean(ReplayGainUtil.EXTRA_HAS_LOCAL_AUDIO, true)
        }
        ReplayGainUtil.applyPlaybackVolume(
            exo = player,
            userVolume = 1f,
            item = mediaItem("t1", extras),
            levelingOn = true,
            casting = false,
            mode = LoudnessMode.TRACK,
            cachedOnly = true,
        )
        // Exo volume stays at user intent; RG lives in LoudnessDsp.
        verify { player.volume = 1f }
        assertTrue(PlayerHolder.rgMultiplier in 0.49f..0.51f)
    }

    @Test
    fun `applyPlaybackVolume untagged after tagged resets sticky multiplier`() {
        val player = mockk<Player>(relaxed = true)
        PlayerHolder.rgMultiplier = 0.5f
        ReplayGainUtil.applyPlaybackVolume(
            exo = player,
            userVolume = 1f,
            item = mediaItem("t2", Bundle()),
            levelingOn = true,
            casting = false,
            mode = LoudnessMode.TRACK,
        )
        verify { player.volume = 1f }
        assertEquals(1f, PlayerHolder.rgMultiplier, 0.001f)
    }

    @Test
    fun `allowLocalFill false ignores local extras`() {
        val extras = Bundle().apply {
            putFloat(ReplayGainUtil.EXTRA_LOCAL_GAIN, -6f)
        }
        val mult = ReplayGainUtil.multiplierFromExtras(
            extras,
            mode = LoudnessMode.TRACK,
            allowLocalFill = false,
        )
        assertEquals(1f, mult, 0.001f)
    }

    @Test
    fun `fromPlayer local volume uses userVolume not Exo effective gain`() {
        val player = mockk<Player>(relaxed = true)
        every { player.volume } returns 0.5f
        every { player.playbackParameters } returns androidx.media3.common.PlaybackParameters.DEFAULT
        every { player.currentMediaItem } returns null
        PlayerHolder.isCasting = false
        PlayerHolder.userVolume = 1f
        val state = PlaybackState.fromPlayer(player)
        assertEquals(1f, state.volume, 0.001f)
    }

    @Test
    fun `applyPlaybackVolume applies track gain via DSP not Exo ceiling`() {
        val player = mockk<Player>(relaxed = true)
        val extras = Bundle().apply { putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, -6f) }
        ReplayGainUtil.applyPlaybackVolume(
            exo = player,
            userVolume = 1f,
            item = mediaItem("t1", extras),
            levelingOn = true,
            casting = false,
            mode = LoudnessMode.TRACK,
        )
        verify { player.volume = 1f }
        assertTrue(PlayerHolder.rgMultiplier in 0.49f..0.51f)
        assertTrue(
            com.lucasdss.ftpmusic.app.playback.loudness.LoudnessDsp.currentRgLinear()
                in 0.49f..0.51f,
        )
    }

    @Test
    fun `applyPlaybackVolume keeps DSP chain armed across unity track flips`() {
        val gain = com.lucasdss.ftpmusic.app.playback.loudness.LoudnessGainAudioProcessor()
        val limiter = com.lucasdss.ftpmusic.app.playback.loudness.SoftLimiterAudioProcessor()
        com.lucasdss.ftpmusic.app.playback.loudness.LoudnessDsp.attach(gain, limiter)
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(
            44_100,
            2,
            androidx.media3.common.C.ENCODING_PCM_16BIT,
        )
        gain.configure(format)
        limiter.configure(format)
        gain.flush()
        limiter.flush()
        val player = mockk<Player>(relaxed = true)
        val tagged = Bundle().apply { putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, -6f) }
        ReplayGainUtil.applyPlaybackVolume(
            exo = player,
            userVolume = 1f,
            item = mediaItem("t1", tagged),
            levelingOn = true,
            casting = false,
            mode = LoudnessMode.TRACK,
        )
        assertTrue(gain.isActive)
        ReplayGainUtil.applyPlaybackVolume(
            exo = player,
            userVolume = 1f,
            item = mediaItem("t2", Bundle()),
            levelingOn = true,
            casting = false,
            mode = LoudnessMode.TRACK,
        )
        assertEquals(1f, PlayerHolder.rgMultiplier, 0.001f)
        assertTrue(gain.isActive)
        assertTrue(limiter.isActive)
        ReplayGainUtil.applyPlaybackVolume(
            exo = player,
            userVolume = 1f,
            item = mediaItem("t-cached", tagged),
            levelingOn = true,
            casting = false,
            mode = LoudnessMode.TRACK,
            cachedOnly = true,
        )
        assertEquals(1f, PlayerHolder.rgMultiplier, 0.001f)
        assertTrue(gain.isActive)
        assertTrue(limiter.isActive)
        ReplayGainUtil.applyPlaybackVolume(
            exo = player,
            userVolume = 1f,
            item = mediaItem("t3", tagged),
            levelingOn = false,
            casting = false,
            mode = LoudnessMode.OFF,
        )
        assertFalse(gain.isActive)
    }

    @Test
    fun `positive track gain exceeds unity via multiplier`() {
        val extras = Bundle().apply { putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, 6f) }
        val mult = ReplayGainUtil.multiplierFromExtras(extras, mode = LoudnessMode.TRACK)
        assertTrue(mult in 1.9f..2.1f)
    }

    @Test
    fun `remapGainDb ebu23 subtracts five dB`() {
        assertEquals(-5f, ReplayGainUtil.remapGainDb(0f, -23f), 0.01f)
        assertEquals(0f, ReplayGainUtil.remapGainDb(0f, -18f), 0.01f)
    }

    @Test
    fun `local fill remapped once at apply not double offset`() {
        // Analyzer stores vs −18; apply remaps to −23 → −5 dB from a 0 dB local fill.
        val extras = Bundle().apply {
            putFloat(ReplayGainUtil.EXTRA_LOCAL_GAIN, 0f)
            putFloat(ReplayGainUtil.EXTRA_LOCAL_PEAK, 0.8f)
        }
        val at18 = ReplayGainUtil.multiplierFromExtras(
            extras,
            mode = LoudnessMode.TRACK,
            allowLocalFill = true,
            targetLufs = -18f,
        )
        val at23 = ReplayGainUtil.multiplierFromExtras(
            extras,
            mode = LoudnessMode.TRACK,
            allowLocalFill = true,
            targetLufs = -23f,
        )
        assertEquals(1f, at18, 0.01f)
        assertTrue(at23 in 0.55f..0.58f) // 10^(-5/20) ≈ 0.562
    }

    @Test
    fun `offline LUFS failure sentinel stays unity at ebu23`() {
        val extras = Bundle().apply {
            putFloat(ReplayGainUtil.EXTRA_LOCAL_GAIN, 0f)
        }
        val at18 = ReplayGainUtil.multiplierFromExtras(
            extras,
            mode = LoudnessMode.TRACK,
            allowLocalFill = true,
            targetLufs = -18f,
        )
        val at23 = ReplayGainUtil.multiplierFromExtras(
            extras,
            mode = LoudnessMode.TRACK,
            allowLocalFill = true,
            targetLufs = -23f,
        )
        assertEquals(1f, at18, 0.01f)
        assertEquals(1f, at23, 0.01f)
    }

    @Test
    fun `refreshLocalGainOnPlayer blank id does not throw`() {
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns 1
        ReplayGainUtil.refreshLocalGainOnPlayer(player, "  ", -3f, 0.8f)
        verify(exactly = 0) { player.replaceMediaItem(any(), any()) }
    }

    @Test
    fun `refreshLocalGainOnPlayer patches matching mediaId and reapplies`() {
        val player = mockk<Player>(relaxed = true)
        val extras = Bundle().apply {
            putFloat(ReplayGainUtil.EXTRA_TRACK_GAIN, -6f)
        }
        val item = mediaItem("t1", extras)
        every { player.mediaItemCount } returns 1
        every { player.getMediaItemAt(0) } returns item
        every { player.currentMediaItemIndex } returns 0
        every { player.currentMediaItem } returns item
        PlayerHolder.loudnessMode = LoudnessMode.TRACK
        PlayerHolder.userVolume = 1f

        ReplayGainUtil.refreshLocalGainOnPlayer(player, "t1", -3f, 0.8f)

        verify { player.replaceMediaItem(0, any()) }
    }

    @Test
    fun `refreshLocalGainOnPlayer swallows getMediaItemAt throws`() {
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns 1
        every { player.getMediaItemAt(0) } throws IllegalStateException("gone")
        ReplayGainUtil.refreshLocalGainOnPlayer(player, "t1", -3f, null)
        verify(exactly = 0) { player.replaceMediaItem(any(), any()) }
    }
}
