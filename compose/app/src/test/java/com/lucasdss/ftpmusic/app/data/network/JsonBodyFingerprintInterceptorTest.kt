package com.lucasdss.ftpmusic.app.data.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonBodyFingerprintInterceptorTest {

    @Test
    fun `looksLikeJson accepts object and array after whitespace`() {
        assertTrue(JsonBodyFingerprintInterceptor.looksLikeJson("""{"a":1}""".toByteArray()))
        assertTrue(JsonBodyFingerprintInterceptor.looksLikeJson("\n  [1]".toByteArray()))
    }

    @Test
    fun `looksLikeJson rejects empty html and gzip magic`() {
        assertFalse(JsonBodyFingerprintInterceptor.looksLikeJson(byteArrayOf()))
        assertFalse(JsonBodyFingerprintInterceptor.looksLikeJson("<html>".toByteArray()))
        assertFalse(
            JsonBodyFingerprintInterceptor.looksLikeJson(byteArrayOf(0x1f, 0x8b.toByte(), 0x08)),
        )
    }

    @Test
    fun `formatPrefix includes hex and ascii`() {
        val prefix = JsonBodyFingerprintInterceptor.formatPrefix("<html>".toByteArray())
        assertTrue(prefix.startsWith("hex="))
        assertTrue(prefix.contains("ascii=<html>"))
        val gzipMagic = JsonBodyFingerprintInterceptor.formatPrefix(
            byteArrayOf(0x1f, 0x8b.toByte(), 0x08),
        )
        assertTrue(gzipMagic.contains("hex=1f8b08"))
        assertTrue(gzipMagic.contains("ascii=..."))
    }
}
