package com.lucasdss.ftpmusic.app.party

import com.lucasdss.ftpmusic.app.ui.player.PartyInviteQrDp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PartyQrEncoderTest {
    @Test
    fun encode_blankReturnsNull() {
        assertNull(PartyQrEncoder.encode(""))
        assertNull(PartyQrEncoder.encode("https://x", sizePx = 0))
    }

    @Test
    fun encode_640MatchesInviteSheetContract() {
        assertEquals(260, PartyInviteQrDp)
        val bmp = PartyQrEncoder.encode("https://music.xdsa.net/party/aabbccddee", sizePx = 640)
        assertNotNull(bmp)
        assertEquals(640, bmp!!.width)
        assertEquals(640, bmp.height)
    }
}
