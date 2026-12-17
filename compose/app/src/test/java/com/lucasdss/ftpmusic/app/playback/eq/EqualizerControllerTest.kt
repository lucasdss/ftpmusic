package com.lucasdss.ftpmusic.app.playback.eq

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EqualizerControllerTest {

    @Before
    fun resetEq() {
        EqualizerController.resetForTests(RuntimeEnvironment.getApplication())
    }

    @Test
    fun `setEnabled off to on requests pipeline flush`() {
        val ctx = RuntimeEnvironment.getApplication()
        var flushes = 0
        EqualizerController.requestPipelineFlush = { flushes++ }
        EqualizerController.setEnabled(ctx, false)
        assertEquals(0, flushes)
        EqualizerController.setEnabled(ctx, true)
        assertEquals(1, flushes)
        EqualizerController.setEnabled(ctx, true)
        assertEquals(1, flushes)
    }

    @Test
    fun `applyPreset from disabled requests pipeline flush`() {
        val ctx = RuntimeEnvironment.getApplication()
        var flushes = 0
        EqualizerController.requestPipelineFlush = { flushes++ }
        EqualizerController.setEnabled(ctx, false)
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.FLAT)
        assertEquals(1, flushes)
        assertTrue(EqualizerController.enabled)
    }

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
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS_BOOST)
        val bands = EqualizerController.bandsSnapshot()
        assertTrue(bands[0] > 0f)
        assertEquals(0f, bands[5], 0.01f)
        assertFalse(EqualizerController.isFlat())
    }

    @Test
    fun `every builtin preset applies and matches`() {
        val ctx = RuntimeEnvironment.getApplication()
        assertEquals(12, EqualizerController.Preset.entries.size)
        EqualizerController.Preset.entries.forEach { preset ->
            EqualizerController.applyPreset(ctx, preset)
            assertTrue(
                "expected match for ${preset.name}",
                EqualizerController.matchesPreset(preset),
            )
            assertTrue(EqualizerController.enabled)
            assertEquals(
                EqualizerAudioProcessor.BAND_COUNT,
                EqualizerController.bandsSnapshot().size,
            )
        }
    }

    @Test
    fun `named preset save load delete`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS_BOOST)
        EqualizerController.saveNamedPreset(ctx, "Car")
        assertTrue(EqualizerController.namedPresetNames().contains("Car"))
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.FLAT)
        EqualizerController.loadNamedPreset(ctx, "Car")
        assertTrue(EqualizerController.bandsSnapshot()[0] > 0f)
        EqualizerController.deleteNamedPreset(ctx, "Car")
        assertFalse(EqualizerController.namedPresetNames().contains("Car"))
    }

    @Test
    fun `output switch loads saved profile or global`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.onOutputChanged(ctx, EqualizerController.OUTPUT_SPEAKER)
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS_BOOST)
        EqualizerController.onOutputChanged(ctx, "bt:test")
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.TREBLE_BOOST)
        EqualizerController.onOutputChanged(ctx, EqualizerController.OUTPUT_SPEAKER)
        assertTrue(EqualizerController.bandsSnapshot()[0] > 0f)
        EqualizerController.onOutputChanged(ctx, "bt:test")
        assertTrue(EqualizerController.bandsSnapshot()[9] > 0f)
    }

    @Test
    fun `unknown output falls back to global not previous curve`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.onOutputChanged(ctx, EqualizerController.OUTPUT_SPEAKER)
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.FLAT)
        // Force global flat as baseline.
        EqualizerController.onOutputChanged(ctx, "bt:car")
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS_BOOST)
        // New output with no saved profile → global (flat), not sticky bass from car.
        EqualizerController.onOutputChanged(ctx, EqualizerController.OUTPUT_SPEAKER)
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.FLAT)
        EqualizerController.onOutputChanged(ctx, "usb:new-dac")
        assertTrue(EqualizerController.isFlat())
    }

    @Test
    fun `same output id preserves unsaved in-flight edits`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.onOutputChanged(ctx, "bt:unsaved")
        EqualizerController.setBand(ctx, 0, 6f)
        // Second callback for same output must not reload global / wipe edit.
        EqualizerController.onOutputChanged(ctx, "bt:unsaved")
        assertEquals(6f, EqualizerController.bandsSnapshot()[0], 0.01f)
    }

    @Test
    fun `same output id is noop`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.onOutputChanged(ctx, "bt:one")
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS_BOOST)
        val before = EqualizerController.bandsSnapshot().copyOf()
        EqualizerController.onOutputChanged(ctx, "bt:one")
        assertTrue(before.contentEquals(EqualizerController.bandsSnapshot()))
    }

    @Test
    fun `matchesPreset tracks live curve`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS_BOOST)
        assertTrue(EqualizerController.matchesPreset(EqualizerController.Preset.BASS_BOOST))
        assertFalse(EqualizerController.matchesPreset(EqualizerController.Preset.FLAT))
        EqualizerController.setBand(ctx, 0, 0f)
        assertFalse(EqualizerController.matchesPreset(EqualizerController.Preset.BASS_BOOST))
    }

    @Test
    fun `matchesNamedPreset after save`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.TREBLE_BOOST)
        EqualizerController.saveNamedPreset(ctx, "Desk")
        assertTrue(EqualizerController.matchesNamedPreset("Desk"))
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.FLAT)
        assertFalse(EqualizerController.matchesNamedPreset("Desk"))
        EqualizerController.deleteNamedPreset(ctx, "Desk")
    }

    @Test
    fun `outputDisplayName humanizes known keys`() {
        val ctx = RuntimeEnvironment.getApplication()
        assertEquals("Default", EqualizerController.outputDisplayName(ctx, "global"))
        assertEquals("Phone speaker", EqualizerController.outputDisplayName(ctx, "phone_speaker"))
        assertEquals("Wired headphones", EqualizerController.outputDisplayName(ctx, "wired"))
        assertEquals("Bluetooth", EqualizerController.outputDisplayName(ctx, "bt:AA:BB:CC:DD:EE:FF"))
        assertEquals("Sony WH-1000XM5", EqualizerController.outputDisplayName(ctx, "bt:Sony WH-1000XM5"))
        assertEquals("USB audio", EqualizerController.outputDisplayName(ctx, "usb:12"))
        assertEquals("Other output", EqualizerController.outputDisplayName(ctx, "out:7:3"))
    }

    @Test
    fun `outputRouteKind maps persistence keys`() {
        assertEquals(
            EqualizerController.OutputRouteKind.Default,
            EqualizerController.outputRouteKind("global"),
        )
        assertEquals(
            EqualizerController.OutputRouteKind.Speaker,
            EqualizerController.outputRouteKind("phone_speaker"),
        )
        assertEquals(
            EqualizerController.OutputRouteKind.Wired,
            EqualizerController.outputRouteKind("wired"),
        )
        assertEquals(
            EqualizerController.OutputRouteKind.Bluetooth,
            EqualizerController.outputRouteKind("bt:Sony WH-1000XM5"),
        )
        assertEquals(
            EqualizerController.OutputRouteKind.Usb,
            EqualizerController.outputRouteKind("usb:12"),
        )
        assertEquals(
            EqualizerController.OutputRouteKind.Other,
            EqualizerController.outputRouteKind("out:7:3"),
        )
        assertEquals(
            EqualizerController.OutputRouteKind.Default,
            EqualizerController.outputRouteKind(""),
        )
    }

    @Test
    fun `isActiveCurve requires enabled non-flat`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.FLAT)
        assertFalse(EqualizerController.isActiveCurve())
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS_BOOST)
        assertTrue(EqualizerController.isActiveCurve())
        EqualizerController.setEnabled(ctx, false)
        assertFalse(EqualizerController.isActiveCurve())
    }
}

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EqualizerProfileTest {
    @Test
    fun `json round trip`() {
        val p = EqualizerProfile(
            enabled = true,
            preampDb = -1.5f,
            bandsDb = floatArrayOf(1f, 2f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, -2f),
            name = "Desk",
        )
        val again = EqualizerProfile.fromJson(p.toJson().toString())!!
        assertEquals(p, again)
    }
}
