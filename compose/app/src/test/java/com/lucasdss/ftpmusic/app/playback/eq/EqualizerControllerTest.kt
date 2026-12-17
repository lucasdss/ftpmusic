package com.lucasdss.ftpmusic.app.playback.eq

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EqualizerControllerTest {

    @Test
    fun `flat preset zeros bands`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.FLAT)
        assertTrue(EqualizerController.isFlat())
        assertTrue(EqualizerController.enabled)
    }

    @Test
    fun `bass preset raises low bands`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS)
        val bands = EqualizerController.bandsSnapshot()
        assertTrue(bands[0] > 0f)
        assertEquals(0f, bands[5], 0.01f)
        assertFalse(EqualizerController.isFlat())
    }
}
