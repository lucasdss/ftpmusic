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
}
