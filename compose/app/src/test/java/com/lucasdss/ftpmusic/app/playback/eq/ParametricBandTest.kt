package com.lucasdss.ftpmusic.app.playback.eq

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ParametricBandTest {

    @Test
    fun `fromJson rejects out of range frequency`() {
        assertNull(ParametricBand.fromJson(JSONObject().put("f", 2.0).put("g", 1.0)))
        assertNull(ParametricBand.fromJson(JSONObject().put("f", 30_000.0).put("g", 1.0)))
        assertNull(ParametricBand.fromJson(JSONObject().put("g", 1.0)))
    }

    @Test
    fun `fromJson clamps gain and Q`() {
        val band = ParametricBand.fromJson(
            JSONObject().put("f", 1000.0).put("g", 40.0).put("q", 0.01),
        )
        assertNotNull(band)
        assertEquals(12f, band!!.gainDb, 0.01f)
        assertEquals(0.1f, band.q, 0.01f)
        val highQ = ParametricBand.fromJson(
            JSONObject().put("f", 1000.0).put("g", -40.0).put("q", 40.0),
        )
        assertNotNull(highQ)
        assertEquals(-12f, highQ!!.gainDb, 0.01f)
        assertEquals(10f, highQ.q, 0.01f)
    }

    @Test
    fun `fromJson treats non-finite gain and Q as defaults`() {
        val band = ParametricBand.fromJson(
            JSONObject("""{"f":1000,"g":"NaN","q":"Infinity"}"""),
        )
        assertNotNull(band)
        assertEquals(0f, band!!.gainDb, 0.01f)
        assertEquals(1.4f, band.q, 0.01f)
    }
}
