package com.lucasdss.ftpmusic.app.playback.eq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEqApoParserTest {

    @Test
    fun `parses preamp and peaking filter`() {
        val text = """
            Preamp: -6.0 dB
            Filter: ON PK Fc 1000 Hz Gain -3.5 dB Q 1.41
        """.trimIndent()
        val r = AutoEqApoParser.parse(text)
        assertEquals(-6f, r.preampDb, 0.01f)
        assertEquals(1, r.peqBands.size)
        assertEquals(1000f, r.peqBands[0].freqHz, 0.1f)
        assertEquals(-3.5f, r.peqBands[0].gainDb, 0.01f)
    }

    @Test
    fun `parses GraphicEQ onto ten bands`() {
        val text = "GraphicEQ: 31 2.0; 62 1.0; 125 0.0; 250 -1.0; 500 0; 1000 1; 2000 2; 4000 1; 8000 0; 16000 -1"
        val r = AutoEqApoParser.parse(text)
        assertNotNull(r.geqBandsDb)
        assertEquals(10, r.geqBandsDb!!.size)
        assertEquals(2.0f, r.geqBandsDb!![0], 0.01f)
    }

    @Test
    fun `parses numbered AutoEQ Filter lines`() {
        val text = """
            Preamp: -6.1 dB
            Filter 1: ON PK Fc 105 Hz Gain 6.4 dB Q 0.70
            Filter 2: ON PK Fc 2500 Hz Gain -2.1 dB Q 1.20
        """.trimIndent()
        val r = AutoEqApoParser.parse(text)
        assertEquals(-6.1f, r.preampDb, 0.01f)
        assertEquals(2, r.peqBands.size)
        assertEquals(105f, r.peqBands[0].freqHz, 0.1f)
        assertEquals(6.4f, r.peqBands[0].gainDb, 0.01f)
        assertEquals(2500f, r.peqBands[1].freqHz, 0.1f)
    }

    @Test
    fun `caps imported peaking filters at ten bands`() {
        val lines = (1..12).joinToString("\n") { i ->
            "Filter $i: ON PK Fc ${100 * i} Hz Gain 1.0 dB Q 1.0"
        }
        val r = AutoEqApoParser.parse(lines)
        assertEquals(10, r.peqBands.size)
        assertEquals(100f, r.peqBands[0].freqHz, 0.1f)
        assertEquals(1000f, r.peqBands[9].freqHz, 0.1f)
    }

    @Test
    fun `skips OFF peaking filters`() {
        val text = """
            Filter 1: OFF PK Fc 105 Hz Gain 6.4 dB Q 0.70
            Filter 2: ON PK Fc 1000 Hz Gain -3.5 dB Q 1.41
        """.trimIndent()
        val r = AutoEqApoParser.parse(text)
        assertEquals(1, r.peqBands.size)
        assertEquals(1000f, r.peqBands[0].freqHz, 0.1f)
    }

    @Test
    fun `skips non-peaking filters`() {
        val text = """
            Filter 1: ON LS Fc 105 Hz Gain 6.4 dB Q 0.70
            Filter 2: ON PK Fc 1000 Hz Gain -3.5 dB Q 1.41
        """.trimIndent()
        val r = AutoEqApoParser.parse(text)
        assertEquals(1, r.peqBands.size)
        assertEquals(1000f, r.peqBands[0].freqHz, 0.1f)
    }
}
