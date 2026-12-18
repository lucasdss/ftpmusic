package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class CastRgStreamPolicyTest {

    @Before
    fun setup() {
        PlayerHolder.isCasting = false
    }

    @After
    fun teardown() {
        PlayerHolder.isCasting = false
    }

    @Test
    fun `null when not casting`() {
        val storage = mockk<SecureStorage>()
        every { storage.get(SecureStorage.KEY_CAST_RG_TRANSCODE) } returns "true"
        assertNull(CastRgStreamPolicy.streamFormat(storage))
    }

    @Test
    fun `default opus_rg when casting and enabled`() {
        PlayerHolder.isCasting = true
        val storage = mockk<SecureStorage>()
        every { storage.get(SecureStorage.KEY_CAST_RG_TRANSCODE) } returns "true"
        every { storage.get(SecureStorage.KEY_CAST_RG_FORMAT) } returns null
        assertEquals("opus_rg", CastRgStreamPolicy.streamFormat(storage))
    }

    @Test
    fun `null when casting but transcode missing or false`() {
        PlayerHolder.isCasting = true
        val missing = mockk<SecureStorage>()
        every { missing.get(SecureStorage.KEY_CAST_RG_TRANSCODE) } returns null
        assertNull(CastRgStreamPolicy.streamFormat(missing))

        val off = mockk<SecureStorage>()
        every { off.get(SecureStorage.KEY_CAST_RG_TRANSCODE) } returns "false"
        assertNull(CastRgStreamPolicy.streamFormat(off))
    }

    @Test
    fun `withStreamFormat appends only on rest stream urls`() {
        val raw = "https://music.example.com/rest/stream?id=t1&u=user"
        assertEquals(
            "$raw&format=opus_rg",
            CastRgStreamPolicy.withStreamFormat(raw, "opus_rg"),
        )
        assertEquals(raw, CastRgStreamPolicy.withStreamFormat(raw, null))
        assertEquals(
            "file:///cache/t1",
            CastRgStreamPolicy.withStreamFormat("file:///cache/t1", "opus_rg"),
        )
    }

    @Test
    fun `stripStreamFormat removes format and keeps other query params`() {
        val baked = "https://music.example.com/rest/stream?id=t1&format=opus_rg&u=user"
        assertEquals(
            "https://music.example.com/rest/stream?id=t1&u=user",
            CastRgStreamPolicy.stripStreamFormat(baked),
        )
    }

    @Test
    fun `custom format token is accepted and injection is rejected`() {
        PlayerHolder.isCasting = true
        val storage = mockk<SecureStorage>()
        every { storage.get(SecureStorage.KEY_CAST_RG_TRANSCODE) } returns "true"
        every { storage.get(SecureStorage.KEY_CAST_RG_FORMAT) } returns "mp3_rg"
        assertEquals("mp3_rg", CastRgStreamPolicy.streamFormat(storage))

        every { storage.get(SecureStorage.KEY_CAST_RG_FORMAT) } returns "opus_rg&foo=bar"
        assertEquals("opus_rg", CastRgStreamPolicy.streamFormat(storage))

        val raw = "https://music.example.com/rest/stream?id=t1&u=user"
        assertEquals(raw, CastRgStreamPolicy.withStreamFormat(raw, "opus_rg&x=1"))
        assertEquals("$raw&format=mp3_rg", CastRgStreamPolicy.withStreamFormat(raw, "MP3_RG"))
    }

    @Test
    fun `mimeTypeForFormat maps bake-in containers`() {
        assertEquals("audio/ogg;codecs=opus", CastRgStreamPolicy.mimeTypeForFormat("opus_rg"))
        assertEquals("audio/mpeg", CastRgStreamPolicy.mimeTypeForFormat("mp3_rg"))
        assertEquals(null, CastRgStreamPolicy.mimeTypeForFormat(null))
        assertEquals(null, CastRgStreamPolicy.mimeTypeForFormat("raw"))
    }
}
