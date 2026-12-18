package com.lucasdss.ftpmusic.app.playback.eq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EqualizerProfileCompatTest {

    @Test
    fun `legacy JSON without mode or peq loads as GEQ`() {
        val raw = """
            {"enabled":true,"preampDb":-1.0,"bands":[5.5,4.3,3.5,2.5,1.3,0,0,0,0,0]}
        """.trimIndent()
        val profile = EqualizerProfile.fromJson(raw)
        requireNotNull(profile)
        assertEquals(EqualizerAudioProcessor.Mode.GEQ, profile.mode)
        assertTrue(profile.peqBands.isEmpty())
        assertEquals(-1f, profile.preampDb, 0.01f)
        assertEquals(5.5f, profile.bandsDb[0], 0.01f)
        assertTrue(profile.enabled)
    }

    @Test
    fun `fromJson caps peaking bands at ten`() {
        val peq = org.json.JSONArray()
        for (i in 1..12) {
            peq.put(
                org.json.JSONObject()
                    .put("f", 100.0 * i)
                    .put("g", 1.0)
                    .put("q", 1.4),
            )
        }
        val raw = org.json.JSONObject()
            .put("enabled", true)
            .put("mode", "peq")
            .put("peq", peq)
            .toString()
        val profile = EqualizerProfile.fromJson(raw)
        requireNotNull(profile)
        assertEquals(10, profile.peqBands.size)
        assertEquals(100f, profile.peqBands[0].freqHz, 0.1f)
        assertEquals(1000f, profile.peqBands[9].freqHz, 0.1f)
    }

    @Test
    fun `fromJson rejects blank and corrupt payloads`() {
        assertEquals(null, EqualizerProfile.fromJson(null))
        assertEquals(null, EqualizerProfile.fromJson("  "))
        assertEquals(null, EqualizerProfile.fromJson("not-json"))
    }

    @Test
    fun `fromJson treats non-finite preamp and bands as zero`() {
        val raw = """{"enabled":true,"preampDb":"NaN","bands":["Infinity",1,0,0,0,0,0,0,0,0]}"""
        val profile = EqualizerProfile.fromJson(raw)
        requireNotNull(profile)
        assertEquals(0f, profile.preampDb, 0.01f)
        assertEquals(0f, profile.bandsDb[0], 0.01f)
        assertEquals(1f, profile.bandsDb[1], 0.01f)
    }
}
