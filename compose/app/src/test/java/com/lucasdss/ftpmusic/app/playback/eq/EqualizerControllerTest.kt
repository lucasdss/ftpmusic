package com.lucasdss.ftpmusic.app.playback.eq

import androidx.media3.common.util.UnstableApi
import com.lucasdss.ftpmusic.app.playback.loudness.LoudnessDsp
import com.lucasdss.ftpmusic.app.playback.loudness.LoudnessGainAudioProcessor
import com.lucasdss.ftpmusic.app.playback.loudness.SoftLimiterAudioProcessor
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
        LoudnessDsp.resetForTests()
    }

    @Test
    fun `setEnabled off to on and on to off do not flush`() {
        val ctx = RuntimeEnvironment.getApplication()
        var flushes = 0
        EqualizerController.requestPipelineFlush = { flushes++ }
        EqualizerController.setEnabled(ctx, false)
        assertEquals(0, flushes)
        EqualizerController.setEnabled(ctx, true)
        assertEquals(0, flushes)
        EqualizerController.setEnabled(ctx, false)
        assertEquals(0, flushes)
        EqualizerController.setEnabled(ctx, true)
        assertEquals(0, flushes)
    }

    @Test
    fun `setEnabled toggle does not flush even when RG boost already enabled limiter`() {
        val ctx = RuntimeEnvironment.getApplication()
        val gain = LoudnessGainAudioProcessor()
        val limiter = SoftLimiterAudioProcessor()
        LoudnessDsp.attach(gain, limiter)
        LoudnessDsp.setRgLinear(2f)
        assertTrue(limiter.isEnabled())
        var eqFlushes = 0
        var dspFlushes = 0
        EqualizerController.requestPipelineFlush = { eqFlushes++ }
        LoudnessDsp.requestPipelineFlush = { dspFlushes++ }
        EqualizerController.setEnabled(ctx, false)
        EqualizerController.setEnabled(ctx, true)
        EqualizerController.setEnabled(ctx, false)
        assertEquals(0, eqFlushes)
        assertEquals(0, dspFlushes)
    }

    @Test
    fun `limiter stays armed across EQ off when local chain is attached`() {
        val ctx = RuntimeEnvironment.getApplication()
        val gain = LoudnessGainAudioProcessor()
        val limiter = SoftLimiterAudioProcessor()
        LoudnessDsp.attach(gain, limiter)
        LoudnessDsp.setRgLinear(1f)
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(
            44_100,
            2,
            androidx.media3.common.C.ENCODING_PCM_16BIT,
        )
        limiter.configure(format)
        limiter.flush()
        EqualizerController.setEnabled(ctx, true)
        assertTrue(limiter.isEnabled())
        EqualizerController.setEnabled(ctx, false)
        assertFalse(limiter.isEnabled())
        assertTrue(limiter.isActive)
    }

    @Test
    fun `toggle logs enabled and flush false`() {
        val ctx = RuntimeEnvironment.getApplication()
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
        EqualizerController.setEnabled(ctx, true)
        val snap = com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.snapshot(
            ctx,
            offline = false,
            reachable = true,
        )
        assertTrue(snap.contains("ftpmusic-eq"))
        assertTrue(snap.contains("enabled=true flush=false action=toggle"))
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
    }

    @Test
    fun `applyPreset arms limiter when EQ was off`() {
        val ctx = RuntimeEnvironment.getApplication()
        val gain = LoudnessGainAudioProcessor()
        val limiter = SoftLimiterAudioProcessor()
        LoudnessDsp.attach(gain, limiter)
        assertFalse(limiter.isEnabled())
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS_BOOST)
        assertTrue(EqualizerController.enabled)
        assertTrue(limiter.isEnabled())
    }

    @Test
    fun `importAutoEq arms limiter when EQ was off`() {
        val ctx = RuntimeEnvironment.getApplication()
        val gain = LoudnessGainAudioProcessor()
        val limiter = SoftLimiterAudioProcessor()
        LoudnessDsp.attach(gain, limiter)
        val ok = EqualizerController.importAutoEq(
            ctx,
            "Filter: ON PK Fc 1000 Hz Gain 4.0 dB Q 1.4",
        )
        assertTrue(ok)
        assertTrue(limiter.isEnabled())
    }

    @Test
    fun `loadNamedPreset arms limiter when EQ was off`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS_BOOST)
        EqualizerController.saveNamedPreset(ctx, "BassSave")
        EqualizerController.setEnabled(ctx, false)
        val gain = LoudnessGainAudioProcessor()
        val limiter = SoftLimiterAudioProcessor()
        LoudnessDsp.attach(gain, limiter)
        LoudnessDsp.setRgLinear(1f)
        assertFalse(limiter.isEnabled())
        EqualizerController.loadNamedPreset(ctx, "BassSave")
        assertTrue(EqualizerController.enabled)
        assertTrue(limiter.isEnabled())
        EqualizerController.deleteNamedPreset(ctx, "BassSave")
    }

    @Test
    fun `output switch that enables EQ arms limiter`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.onOutputChanged(ctx, EqualizerController.OUTPUT_SPEAKER)
        EqualizerController.setEnabled(ctx, false)
        EqualizerController.onOutputChanged(ctx, "bt:eq-on")
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS_BOOST)
        EqualizerController.onOutputChanged(ctx, EqualizerController.OUTPUT_SPEAKER)
        EqualizerController.setEnabled(ctx, false)
        val gain = LoudnessGainAudioProcessor()
        val limiter = SoftLimiterAudioProcessor()
        LoudnessDsp.attach(gain, limiter)
        LoudnessDsp.setRgLinear(1f)
        assertFalse(limiter.isEnabled())
        EqualizerController.onOutputChanged(ctx, "bt:eq-on")
        assertTrue(EqualizerController.enabled)
        assertTrue(limiter.isEnabled())
    }

    @Test
    fun `preset load import and mode from disabled do not flush`() {
        val ctx = RuntimeEnvironment.getApplication()
        var flushes = 0
        EqualizerController.requestPipelineFlush = { flushes++ }
        EqualizerController.setEnabled(ctx, false)
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.FLAT)
        assertEquals(0, flushes)
        assertTrue(EqualizerController.enabled)
        EqualizerController.setEnabled(ctx, false)
        EqualizerController.saveNamedPreset(ctx, "FlatSave")
        EqualizerController.loadNamedPreset(ctx, "FlatSave")
        assertEquals(0, flushes)
        EqualizerController.setEnabled(ctx, false)
        assertTrue(
            EqualizerController.importAutoEq(
                ctx,
                "Filter: ON PK Fc 1000 Hz Gain 4.0 dB Q 1.4",
            ),
        )
        assertEquals(0, flushes)
        EqualizerController.setMode(ctx, EqualizerAudioProcessor.Mode.GEQ)
        assertEquals(0, flushes)
        EqualizerController.onOutputChanged(ctx, EqualizerController.OUTPUT_SPEAKER)
        assertEquals(0, flushes)
        EqualizerController.deleteNamedPreset(ctx, "FlatSave")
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

    @Test
    fun `PEQ import is active even when GEQ bands are flat`() {
        val ctx = RuntimeEnvironment.getApplication()
        val ok = EqualizerController.importAutoEq(
            ctx,
            "Preamp: -2.0 dB\nFilter: ON PK Fc 1000 Hz Gain 4.0 dB Q 1.4",
        )
        assertTrue(ok)
        assertEquals(EqualizerAudioProcessor.Mode.PEQ, EqualizerController.mode)
        assertTrue(EqualizerController.isActiveCurve())
        assertFalse(EqualizerController.isFlat())
    }

    @Test
    fun `loadNamedPreset forces GEQ profile over live PEQ filters`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS_BOOST)
        EqualizerController.saveNamedPreset(ctx, "BassSave")
        EqualizerController.importAutoEq(
            ctx,
            "Filter: ON PK Fc 80 Hz Gain 6.0 dB Q 1.2",
        )
        assertEquals(EqualizerAudioProcessor.Mode.PEQ, EqualizerController.mode)
        EqualizerController.loadNamedPreset(ctx, "BassSave")
        assertEquals(EqualizerAudioProcessor.Mode.GEQ, EqualizerController.mode)
        assertTrue(EqualizerController.bandsSnapshot()[0] > 0f)
        EqualizerController.deleteNamedPreset(ctx, "BassSave")
    }

    @Test
    fun `saveNamedPreset in PEQ persists mode and peq bands`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.importAutoEq(
            ctx,
            "Filter: ON PK Fc 500 Hz Gain 3.0 dB Q 1.0",
        )
        EqualizerController.saveNamedPreset(ctx, "PeqSave")
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.FLAT)
        EqualizerController.loadNamedPreset(ctx, "PeqSave")
        assertEquals(EqualizerAudioProcessor.Mode.PEQ, EqualizerController.mode)
        assertTrue(EqualizerController.peqSnapshot().any { it.gainDb > 0f })
        EqualizerController.deleteNamedPreset(ctx, "PeqSave")
    }

    @Test
    fun `flat preset clears stale PEQ bands`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.importAutoEq(
            ctx,
            "Filter: ON PK Fc 80 Hz Gain 6.0 dB Q 1.2",
        )
        assertTrue(EqualizerController.peqSnapshot().any { it.gainDb > 1f })
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.FLAT)
        assertEquals(EqualizerAudioProcessor.Mode.GEQ, EqualizerController.mode)
        assertTrue(EqualizerController.peqSnapshot().all { kotlin.math.abs(it.gainDb) < 0.01f })
        EqualizerController.setMode(ctx, EqualizerAudioProcessor.Mode.PEQ)
        assertTrue(EqualizerController.isFlat())
    }

    @Test
    fun `builtin preset does not match while in PEQ mode`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.applyPreset(ctx, EqualizerController.Preset.BASS_BOOST)
        assertTrue(EqualizerController.matchesPreset(EqualizerController.Preset.BASS_BOOST))
        EqualizerController.importAutoEq(
            ctx,
            "Filter: ON PK Fc 1000 Hz Gain 4.0 dB Q 1.4",
        )
        assertEquals(EqualizerAudioProcessor.Mode.PEQ, EqualizerController.mode)
        assertFalse(EqualizerController.matchesPreset(EqualizerController.Preset.BASS_BOOST))
    }

    @Test
    fun `graphicEQ import clears stale PEQ bands`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.importAutoEq(
            ctx,
            "Filter: ON PK Fc 80 Hz Gain 6.0 dB Q 1.2",
        )
        assertTrue(EqualizerController.peqSnapshot().any { it.gainDb > 1f })
        val ok = EqualizerController.importAutoEq(
            ctx,
            "GraphicEQ: 31 2.0; 62 1.0; 125 0.0; 250 -1.0; 500 0; 1000 1; 2000 2; 4000 1; 8000 0; 16000 -1",
        )
        assertTrue(ok)
        assertEquals(EqualizerAudioProcessor.Mode.GEQ, EqualizerController.mode)
        EqualizerController.setMode(ctx, EqualizerAudioProcessor.Mode.PEQ)
        assertTrue(EqualizerController.peqSnapshot().all { kotlin.math.abs(it.gainDb) < 0.01f })
    }

    @Test
    fun `attach loads legacy flat prefs onto processor`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.resetForTests(ctx)
        ctx.getSharedPreferences("ftpmusic_equalizer", android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean("enabled", true)
            .putFloat("preamp", -2f)
            .putString("bands", "3,0,0,0,0,0,0,0,0,-1")
            .commit()
        val processor = EqualizerAudioProcessor()
        val limiter = com.lucasdss.ftpmusic.app.playback.loudness.SoftLimiterAudioProcessor()
        LoudnessDsp.attach(
            com.lucasdss.ftpmusic.app.playback.loudness.LoudnessGainAudioProcessor(),
            limiter,
        )
        EqualizerController.attach(processor, ctx)
        assertTrue(EqualizerController.enabled)
        assertTrue(limiter.isEnabled())
        assertEquals(-2f, EqualizerController.preampDb, 0.01f)
        assertEquals(3f, EqualizerController.bandsSnapshot()[0], 0.01f)
        assertEquals(-1f, EqualizerController.bandsSnapshot()[9], 0.01f)
        processor.configure(
            androidx.media3.common.audio.AudioProcessor.AudioFormat(
                44_100,
                2,
                androidx.media3.common.C.ENCODING_PCM_16BIT,
            ),
        )
        processor.flush()
        assertTrue(processor.isActive)
    }

    @Test
    fun `attach then DSP attach arms limiter for prefs-enabled EQ`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.resetForTests(ctx)
        LoudnessDsp.resetForTests()
        ctx.getSharedPreferences("ftpmusic_equalizer", android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean("enabled", true)
            .commit()
        EqualizerController.attach(EqualizerAudioProcessor(), ctx)
        val limiter = SoftLimiterAudioProcessor()
        LoudnessDsp.attach(LoudnessGainAudioProcessor(), limiter)
        assertTrue(EqualizerController.enabled)
        assertTrue(limiter.isEnabled())
    }

    @Test
    fun `load caps output-map PEQ bands at ten`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.resetForTests(ctx)
        val peq = org.json.JSONArray()
        for (i in 1..12) {
            peq.put(
                org.json.JSONObject()
                    .put("f", 80.0 * i)
                    .put("g", 2.0)
                    .put("q", 1.1),
            )
        }
        val profile = org.json.JSONObject()
            .put("enabled", true)
            .put("mode", "peq")
            .put("peq", peq)
        val map = org.json.JSONObject().put(EqualizerController.OUTPUT_GLOBAL, profile)
        ctx.getSharedPreferences("ftpmusic_equalizer", android.content.Context.MODE_PRIVATE)
            .edit()
            .putString("eq_mode", "peq")
            .putString("output_profiles_json", map.toString())
            .putString("global_profile_json", profile.toString())
            .commit()
        EqualizerController.attach(EqualizerAudioProcessor(), ctx)
        assertEquals(10, EqualizerController.peqSnapshot().size)
        assertEquals(80f, EqualizerController.peqSnapshot()[0].freqHz, 0.1f)
        assertEquals(800f, EqualizerController.peqSnapshot()[9].freqHz, 0.1f)
    }

    @Test
    fun `PEQ edit add and remove clamp and cap at ten bands`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.setMode(ctx, EqualizerAudioProcessor.Mode.PEQ)
        val start = EqualizerController.peqSnapshot().size
        EqualizerController.setPeqBand(
            ctx,
            0,
            ParametricBand(freqHz = 1f, gainDb = 40f, q = 40f),
        )
        val edited = EqualizerController.peqSnapshot()[0]
        assertEquals(5f, edited.freqHz, 0.01f)
        assertEquals(12f, edited.gainDb, 0.01f)
        assertEquals(10f, edited.q, 0.01f)
        EqualizerController.setPeqBand(ctx, 99, ParametricBand(1000f, 1f, 1f))
        assertEquals(5f, EqualizerController.peqSnapshot()[0].freqHz, 0.01f)

        while (EqualizerController.peqSnapshot().size < 10) {
            EqualizerController.addPeqBand(ctx)
        }
        assertEquals(10, EqualizerController.peqSnapshot().size)
        EqualizerController.addPeqBand(ctx)
        assertEquals(10, EqualizerController.peqSnapshot().size)

        EqualizerController.removePeqBand(ctx, 9)
        assertEquals(9, EqualizerController.peqSnapshot().size)
        while (EqualizerController.peqSnapshot().size > 1) {
            EqualizerController.removePeqBand(ctx, 0)
        }
        EqualizerController.removePeqBand(ctx, 0)
        assertEquals(1, EqualizerController.peqSnapshot().size)
        assertTrue(start >= 1)
    }

    @Test
    fun `attach survives mistyped equalizer prefs`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.resetForTests(ctx)
        ctx.getSharedPreferences("ftpmusic_equalizer", android.content.Context.MODE_PRIVATE)
            .edit()
            .putString("enabled", "true")
            .putString("preamp", "NaN")
            .commit()
        EqualizerController.attach(EqualizerAudioProcessor(), ctx)
        assertFalse(EqualizerController.enabled)
    }

    @Test
    fun `setPreamp clamps and treats non-finite as zero`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.setPreamp(ctx, 40f)
        assertEquals(12f, EqualizerController.preampDb, 0.01f)
        EqualizerController.setPreamp(ctx, -40f)
        assertEquals(-12f, EqualizerController.preampDb, 0.01f)
        EqualizerController.setPreamp(ctx, Float.NaN)
        assertEquals(0f, EqualizerController.preampDb, 0.01f)
        EqualizerController.setBand(ctx, 0, Float.POSITIVE_INFINITY)
        assertEquals(0f, EqualizerController.bandsSnapshot()[0], 0.01f)
    }

    @Test
    fun `loading PEQ profile with empty peq resets stale peaking bands`() {
        val ctx = RuntimeEnvironment.getApplication()
        EqualizerController.resetForTests(ctx)
        EqualizerController.setMode(ctx, EqualizerAudioProcessor.Mode.PEQ)
        EqualizerController.setPeqBand(ctx, 0, ParametricBand(2000f, 6f, 1.4f))
        assertEquals(6f, EqualizerController.peqSnapshot()[0].gainDb, 0.01f)
        val emptyPeq = org.json.JSONObject()
            .put("enabled", true)
            .put("mode", "peq")
            .put("preampDb", 0.0)
        ctx.getSharedPreferences("ftpmusic_equalizer", android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean("enabled", true)
            .putString("eq_mode", "peq")
            .putString("global_profile_json", emptyPeq.toString())
            .putString(
                "output_profiles_json",
                org.json.JSONObject().put(EqualizerController.OUTPUT_GLOBAL, emptyPeq).toString(),
            )
            .commit()
        EqualizerController.attach(EqualizerAudioProcessor(), ctx)
        assertEquals(EqualizerAudioProcessor.Mode.PEQ, EqualizerController.mode)
        assertTrue(EqualizerController.peqSnapshot().all { it.gainDb == 0f })
        assertTrue(EqualizerController.peqSnapshot().none { it.freqHz == 2000f && it.gainDb == 6f })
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
