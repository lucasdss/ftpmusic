package com.lucasdss.ftpmusic.app.data.network

import com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Logs a compact fingerprint when a `/rest/` response body is not JSON-shaped
 * (empty, HTML, leftover gzip magic, etc.) so Share diagnostics can explain
 * Gson `MalformedJsonException` at line 1 column 1 without enabling lenient mode.
 */
class JsonBodyFingerprintInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        val path = request.url.encodedPath
        if (!path.contains("/rest/")) return response
        val peek = runCatching { response.peekBody(PEEK_BYTES).bytes() }.getOrNull() ?: return response
        if (looksLikeJson(peek)) return response
        DiagnosticLog.w(
            TAG,
            "non-json rest body path=$path status=${response.code} " +
                "ct=${response.header("Content-Type") ?: "-"} " +
                "ce=${response.header("Content-Encoding") ?: "-"} " +
                "prefix=${formatPrefix(peek)}",
        )
        return response
    }

    companion object {
        private const val TAG = "ftpmusic-http"
        private const val PEEK_BYTES = 64L

        internal fun looksLikeJson(bytes: ByteArray): Boolean {
            var i = 0
            while (i < bytes.size && bytes[i].toInt().toChar().isWhitespace()) i++
            if (i >= bytes.size) return false
            val c = bytes[i].toInt().toChar()
            return c == '{' || c == '['
        }

        internal fun formatPrefix(bytes: ByteArray): String {
            val n = minOf(bytes.size, 32)
            val hex = bytes.take(n).joinToString("") { b -> "%02x".format(b) }
            val ascii = buildString {
                for (i in 0 until n) {
                    val c = bytes[i].toInt() and 0xFF
                    append(if (c in 0x20..0x7e) c.toChar() else '.')
                }
            }
            return "hex=$hex ascii=$ascii"
        }
    }
}
