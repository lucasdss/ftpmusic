package com.lucasdss.ftpmusic.app.data.network

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Injects custom HTTP headers into every request to the Subsonic server.
 * Headers are set by the user in Settings / Connect Advanced and persisted
 * to SecureStorage.
 */
class CustomHeadersInterceptor : Interceptor {

    companion object {
        const val MAX_HEADERS = 5

        /** RFC 7230 token characters for header field-names. */
        private val HEADER_NAME = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")

        /** Max 5 custom headers. Shared across all interceptor instances. */
        @Volatile
        var headers: List<Pair<String, String>> = emptyList()
            private set

        /**
         * Set from UI. Persist externally via SecureStorage.
         * Drops blank, CRLF/NUL-tainted, or non-token keys/values; caps at [MAX_HEADERS].
         */
        fun updateHeaders(newHeaders: List<Pair<String, String>>) {
            headers = sanitizeHeaders(newHeaders)
        }

        /** Clear in-memory headers (Disconnect). */
        fun clearHeaders() {
            headers = emptyList()
        }

        fun sanitizeHeaders(newHeaders: List<Pair<String, String>>): List<Pair<String, String>> =
            newHeaders
                .map { it.first.trim() to it.second }
                .filter { (key, value) ->
                    key.isNotBlank() &&
                        value.isNotBlank() &&
                        isSafeHeaderName(key) &&
                        isSafeHeaderValue(value)
                }
                .take(MAX_HEADERS)

        fun isSafeHeaderName(name: String): Boolean =
            name.isNotBlank() &&
                !containsControlOrCrlf(name) &&
                HEADER_NAME.matches(name)

        fun isSafeHeaderValue(value: String): Boolean =
            value.isNotBlank() && !containsControlOrCrlf(value)

        private fun containsControlOrCrlf(s: String): Boolean =
            s.any { ch -> ch == '\r' || ch == '\n' || ch == '\u0000' || ch.code < 0x20 && ch != '\t' }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val current = headers
        if (current.isEmpty()) return chain.proceed(chain.request())
        val builder = chain.request().newBuilder()
        for ((key, value) in current) {
            builder.addHeader(key, value)
        }
        return chain.proceed(builder.build())
    }
}
