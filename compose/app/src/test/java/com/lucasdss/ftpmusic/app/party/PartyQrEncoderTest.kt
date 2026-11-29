package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertNull
import org.junit.Test

class PartyQrEncoderTest {
    @Test
    fun encode_blankReturnsNull() {
        assertNull(PartyQrEncoder.encode(""))
        assertNull(PartyQrEncoder.encode("https://x", sizePx = 0))
    }
}
