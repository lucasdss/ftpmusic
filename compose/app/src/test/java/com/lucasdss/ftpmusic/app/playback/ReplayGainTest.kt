package com.lucasdss.ftpmusic.app.playback

import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReplayGainTest {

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
}
