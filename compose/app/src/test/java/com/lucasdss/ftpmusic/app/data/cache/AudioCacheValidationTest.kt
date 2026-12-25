package com.lucasdss.ftpmusic.app.data.cache

import com.lucasdss.ftpmusic.app.data.cache.AudioCacheValidation.PayloadVerdict
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioCacheValidationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun file(bytes: ByteArray): File {
        val f = tempFolder.newFile()
        f.writeBytes(bytes)
        return f
    }

    private fun padded(magic: ByteArray, size: Int = AudioCacheValidation.MIN_CACHED_AUDIO_BYTES.toInt()): ByteArray {
        val out = ByteArray(size)
        magic.copyInto(out)
        return out
    }

    @Test
    fun `rejects tiny subsonic json error bodies`() {
        val poison = subsonicErrorJsonBytes()
        assertTrue(poison.size < AudioCacheValidation.MIN_CACHED_AUDIO_BYTES)
        assertTrue(AudioCacheValidation.looksLikeSubsonicError(poison))
        assertFalse(AudioCacheValidation.looksLikeAudio(file(poison)))
    }

    @Test
    fun `rejects subsonic xml error even when padded past min size`() {
        val xml =
            (
                """<?xml version="1.0"?>""" +
                    """<subsonic-response status="failed" version="1.16.1">""" +
                    """<error code="70" message="x"/></subsonic-response>"""
                ).toByteArray()
        val padded = xml + ByteArray(5000) { 0 }
        assertTrue(AudioCacheValidation.looksLikeSubsonicError(padded.copyOf(512)))
        assertFalse(AudioCacheValidation.looksLikeAudioBytes(padded, padded.size.toLong()))
    }

    @Test
    fun `rejects json failed status without needing xml`() {
        val json = """{"status":"failed","error":{"code":40}}""".toByteArray()
        assertTrue(AudioCacheValidation.looksLikeSubsonicError(json))
        assertFalse(
            AudioCacheValidation.looksLikeAudioBytes(
                padded(json),
                AudioCacheValidation.MIN_CACHED_AUDIO_BYTES,
            ),
        )
    }

    @Test
    fun `rejects below min size even with mp3 frame sync`() {
        val tiny = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
        assertFalse(AudioCacheValidation.looksLikeAudioBytes(tiny, tiny.size.toLong()))
    }

    @Test
    fun `rejects missing empty and short headers`() {
        assertFalse(AudioCacheValidation.looksLikeAudio(File(tempFolder.root, "missing.bin")))
        assertFalse(AudioCacheValidation.looksLikeAudio(file(ByteArray(0))))
        assertFalse(AudioCacheValidation.looksLikeAudioBytes(byteArrayOf(1, 2, 3), 5000))
        assertFalse(AudioCacheValidation.looksLikeAudio(file(ByteArray(100) { 0 })))
    }

    @Test
    fun `rejects random padded payload without magic`() {
        assertFalse(AudioCacheValidation.looksLikeAudio(file(ByteArray(5000) { 0x11 })))
    }

    @Test
    fun `classify poison undersize and subsonic unknown for random playable for id3`() {
        assertEquals(
            PayloadVerdict.POISON,
            AudioCacheValidation.classifyBytes(byteArrayOf(1, 2, 3, 4), 100),
        )
        assertEquals(
            PayloadVerdict.POISON,
            AudioCacheValidation.classifyBytes(padded(subsonicErrorJsonBytes())),
        )
        assertEquals(
            PayloadVerdict.UNKNOWN,
            AudioCacheValidation.classify(file(ByteArray(5000) { 0x11 })),
        )
        assertEquals(
            PayloadVerdict.PLAYABLE,
            AudioCacheValidation.classify(file(fakeAudioBytes())),
        )
    }

    @Test
    fun `accepts aiff and wavpack magic`() {
        assertTrue(
            AudioCacheValidation.hasAudioMagic(
                padded(
                    byteArrayOf(
                        'F'.code.toByte(),
                        'O'.code.toByte(),
                        'R'.code.toByte(),
                        'M'.code.toByte(),
                        0, 0, 0, 0,
                        'A'.code.toByte(),
                        'I'.code.toByte(),
                        'F'.code.toByte(),
                        'F'.code.toByte(),
                    ),
                ),
            ),
        )
        assertTrue(
            AudioCacheValidation.hasAudioMagic(
                padded(
                    byteArrayOf(
                        'w'.code.toByte(),
                        'v'.code.toByte(),
                        'p'.code.toByte(),
                        'k'.code.toByte(),
                    ),
                ),
            ),
        )
        assertTrue(
            AudioCacheValidation.looksLikeAudio(
                file(
                    padded(
                        byteArrayOf(
                            'F'.code.toByte(),
                            'O'.code.toByte(),
                            'R'.code.toByte(),
                            'M'.code.toByte(),
                            0, 0, 0, 0,
                            'A'.code.toByte(),
                            'I'.code.toByte(),
                            'F'.code.toByte(),
                            'C'.code.toByte(),
                        ),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `accepts id3 mpeg flac ogg wave and ftyp magic`() {
        assertTrue(AudioCacheValidation.looksLikeAudio(file(fakeAudioBytes())))
        assertTrue(
            AudioCacheValidation.looksLikeAudio(
                file(padded(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00))),
            ),
        )
        assertTrue(
            AudioCacheValidation.looksLikeAudio(
                file(
                    padded(
                        byteArrayOf(
                            'f'.code.toByte(),
                            'L'.code.toByte(),
                            'a'.code.toByte(),
                            'C'.code.toByte(),
                        ),
                    ),
                ),
            ),
        )
        assertTrue(
            AudioCacheValidation.looksLikeAudio(
                file(
                    padded(
                        byteArrayOf(
                            'O'.code.toByte(),
                            'g'.code.toByte(),
                            'g'.code.toByte(),
                            'S'.code.toByte(),
                        ),
                    ),
                ),
            ),
        )
        assertTrue(
            AudioCacheValidation.looksLikeAudio(
                file(
                    padded(
                        byteArrayOf(
                            'R'.code.toByte(),
                            'I'.code.toByte(),
                            'F'.code.toByte(),
                            'F'.code.toByte(),
                            0, 0, 0, 0,
                            'W'.code.toByte(),
                            'A'.code.toByte(),
                            'V'.code.toByte(),
                            'E'.code.toByte(),
                        ),
                    ),
                ),
            ),
        )
        assertTrue(
            AudioCacheValidation.looksLikeAudio(
                file(
                    padded(
                        byteArrayOf(
                            0,
                            0,
                            0,
                            0,
                            'f'.code.toByte(),
                            't'.code.toByte(),
                            'y'.code.toByte(),
                            'p'.code.toByte(),
                        ),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `riff without wave is not audio`() {
        val riffOnly = padded(
            byteArrayOf(
                'R'.code.toByte(),
                'I'.code.toByte(),
                'F'.code.toByte(),
                'F'.code.toByte(),
                0, 0, 0, 0,
                'A'.code.toByte(),
                'V'.code.toByte(),
                'I'.code.toByte(),
                ' '.code.toByte(),
            ),
        )
        assertFalse(AudioCacheValidation.looksLikeAudioBytes(riffOnly, riffOnly.size.toLong()))
    }

    @Test
    fun `content type gate rejects json and xml accepts audio and octet-stream`() {
        assertFalse(AudioCacheValidation.isAcceptableStreamContentType("application/json"))
        assertFalse(AudioCacheValidation.isAcceptableStreamContentType("text/xml; charset=utf-8"))
        assertFalse(AudioCacheValidation.isAcceptableStreamContentType("text/html"))
        assertTrue(AudioCacheValidation.isAcceptableStreamContentType("audio/mpeg"))
        assertTrue(AudioCacheValidation.isAcceptableStreamContentType("audio/flac; codecs=flac"))
        assertTrue(AudioCacheValidation.isAcceptableStreamContentType("application/octet-stream"))
        assertTrue(AudioCacheValidation.isAcceptableStreamContentType("binary/octet-stream"))
        assertTrue(AudioCacheValidation.isAcceptableStreamContentType(null))
        assertTrue(AudioCacheValidation.isAcceptableStreamContentType(""))
        assertTrue(AudioCacheValidation.isAcceptableStreamContentType("application/ogg"))
        assertTrue(AudioCacheValidation.isAcceptableStreamContentType("   "))
        assertTrue(AudioCacheValidation.isAcceptableStreamContentType("video/mp4"))
        assertTrue(AudioCacheValidation.isAcceptableStreamContentType("application/mp4"))
        assertTrue(AudioCacheValidation.isAcceptableStreamContentType("application/x-flac"))
    }

    @Test
    fun `subsonic error sniff ignores empty and non matching ascii`() {
        assertFalse(AudioCacheValidation.looksLikeSubsonicError(ByteArray(0)))
        assertFalse(AudioCacheValidation.looksLikeSubsonicError("hello world".toByteArray()))
        assertFalse(AudioCacheValidation.looksLikeSubsonicError("""{"status":"ok"}""".toByteArray()))
        assertTrue(AudioCacheValidation.looksLikeSubsonicError("""{"subsonic-response":{}}""".toByteArray()))
        assertTrue(
            AudioCacheValidation.looksLikeSubsonicError(
                """  <?xml version="1.0"?><root xmlns="subsonic"></root>""".toByteArray(),
            ),
        )
        assertTrue(
            AudioCacheValidation.looksLikeSubsonicError(
                """{"status":"ok","error":{"code":0}}""".toByteArray(),
            ),
        )
    }

    @Test
    fun `looksLikeAudio false when path is a directory`() {
        assertFalse(AudioCacheValidation.looksLikeAudio(tempFolder.root))
    }

    @Test
    fun `mpeg sync requires 0xE0 mask on second byte`() {
        val bad = padded(byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0x00))
        assertFalse(AudioCacheValidation.hasAudioMagic(bad))
        val good = padded(byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0x00, 0x00))
        assertTrue(AudioCacheValidation.hasAudioMagic(good))
    }

    private fun ascii(vararg parts: Any): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (p in parts) {
            when (p) {
                is String -> out.write(p.toByteArray(Charsets.US_ASCII))
                is Int -> out.write(p)
                is ByteArray -> out.write(p)
            }
        }
        return out.toByteArray()
    }

    @Test
    fun `codecOf maps recognized headers to format tokens`() {
        assertEquals("MP3", AudioCacheValidation.codecOf(file(ascii("ID3", 0x04, 0x00, ByteArray(16)))))
        assertEquals("MP3", AudioCacheValidation.codecOf(file(ascii(0xFF, 0xFB, 0x90, 0x64, ByteArray(16)))))
        assertEquals("FLAC", AudioCacheValidation.codecOf(file(ascii("fLaC", ByteArray(16)))))
        assertEquals("OGG", AudioCacheValidation.codecOf(file(ascii("OggS", ByteArray(16)))))
        assertEquals("M4A", AudioCacheValidation.codecOf(file(ascii(ByteArray(4), "ftypM4A ", ByteArray(8)))))
        assertEquals("WAV", AudioCacheValidation.codecOf(file(ascii("RIFF", ByteArray(4), "WAVEfmt ", ByteArray(8)))))
        assertEquals("AIFF", AudioCacheValidation.codecOf(file(ascii("FORM", ByteArray(4), "AIFF", ByteArray(8)))))
        assertEquals("AIFF", AudioCacheValidation.codecOf(file(ascii("FORM", ByteArray(4), "AIFC", ByteArray(8)))))
        assertEquals("WV", AudioCacheValidation.codecOf(file(ascii("wvpk", ByteArray(16)))))
    }

    @Test
    fun `codecOf returns null for unknown short missing and near-miss headers`() {
        assertNull(AudioCacheValidation.codecOf(file(ascii("RIFF", ByteArray(4), "AVI ", ByteArray(8)))))
        assertNull(AudioCacheValidation.codecOf(file(ascii("FORM", ByteArray(4), "XXXX", ByteArray(8)))))
        assertNull(AudioCacheValidation.codecOf(file(ascii("ID"))))
        // Exactly 4 bytes is enough to read the fLaC magic.
        assertEquals("FLAC", AudioCacheValidation.codecOf(file(ascii("fLaC"))))
        assertNull(AudioCacheValidation.codecOf(file(ascii("fLa"))))
        assertNull(AudioCacheValidation.codecOf(file(ascii("abc"))))
        assertNull(AudioCacheValidation.codecOf(file(ByteArray(0))))
        assertNull(AudioCacheValidation.codecOf(File(tempFolder.root, "missing.bin")))
        assertNull(AudioCacheValidation.codecOf(file(ByteArray(64) { 0x7F })))
        assertNull(AudioCacheValidation.codecOf(file(ascii("RIFF", ByteArray(2)))))
        assertNull(AudioCacheValidation.codecOf(file(ascii(ByteArray(4), "ftyx", ByteArray(8)))))
        // 7-byte header: an M4A 'ftyp' tag is truncated, so the 8-byte check fails.
        assertNull(AudioCacheValidation.codecOfBytes(ascii(ByteArray(4), "fty")))
        // An ID3 prefix with a non-numeric version byte is still reported as MP3
        // (the magic check is intentionally byte-0/1/2 only).
        assertEquals("MP3", AudioCacheValidation.codecOf(file(ascii("ID3", 0x00))))
    }

    @Test
    fun `codecOfBytes handles short input without throwing`() {
        assertNull(AudioCacheValidation.codecOfBytes(ByteArray(0)))
        assertNull(AudioCacheValidation.codecOfBytes(ByteArray(3) { 'I'.code.toByte() }))
        assertEquals("MP3", AudioCacheValidation.codecOfBytes(ascii("ID3", 0)))
    }

    @Test
    fun `codecOf reads only the header of a large file`() {
        val big = ByteArray(64 * 1024)
        "fLaC".toByteArray().copyInto(big)
        assertEquals("FLAC", AudioCacheValidation.codecOf(file(big)))
    }
}
