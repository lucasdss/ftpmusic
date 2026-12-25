package com.lucasdss.ftpmusic.app.data.network

import java.math.BigInteger
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SubsonicAuthHelper @Inject constructor() {

    fun buildAuthParams(username: String, password: String): Map<String, String> {
        val salt = (100000..999999).random().toString()
        val token = md5("$password$salt")
        return mapOf(
            "u" to username,
            "t" to token,
            "s" to salt,
            "v" to "1.16.1",
            "c" to "ftpmusic",
            "f" to "json",
        )
    }

    /**
     * Build a stream URL. [maxBitRate] is a quality ceiling (ADR-0197):
     * `null` = Original → omit `maxBitRate` entirely (server-native file).
     * The default 320 keeps streaming/prefetch/warm-up URLs byte-identical.
     */
    fun buildStreamUrl(
        serverUrl: String,
        trackId: String,
        username: String,
        password: String,
        maxBitRate: Int? = 320,
        format: String? = null,
    ): String {
        val auth = buildAuthParams(username, password)
        val params = auth.entries.joinToString("&") { "${it.key}=${it.value}" }
        val bitRatePart = maxBitRate?.let { "&maxBitRate=$it" }.orEmpty()
        val formatPart = format?.takeIf { it.isNotBlank() }?.let { "&format=$it" }.orEmpty()
        return "$serverUrl/rest/stream?id=$trackId&$params$bitRatePart$formatPart"
    }

    /**
     * Deterministic stream URL for party projection applies — same track/credentials
     * always yield the same URI so Exo/Room avoid timeline churn across CAS deltas.
     */
    fun buildStreamUrlStable(
        serverUrl: String,
        trackId: String,
        username: String,
        password: String,
        maxBitRate: Int = 320,
        format: String? = null,
    ): String {
        val salt = (trackId.hashCode() and 0x7fffffff).toString()
        val token = md5("$password$salt")
        val params = listOf(
            "u" to username,
            "t" to token,
            "s" to salt,
            "v" to "1.16.1",
            "c" to "ftpmusic",
            "f" to "json",
        ).joinToString("&") { "${it.first}=${it.second}" }
        val formatPart = format?.takeIf { it.isNotBlank() }?.let { "&format=$it" }.orEmpty()
        return "${serverUrl.trimEnd('/')}/rest/stream?id=$trackId&$params&maxBitRate=$maxBitRate$formatPart"
    }

    /**
     * Build an authenticated cover art URL. Uses a deterministic salt derived from
     * coverArtId so the same URL is produced across app restarts — this lets Coil's
     * disk cache persist and prevents re-downloading every cover on each launch.
     */
    fun buildCoverArtUrl(
        serverUrl: String,
        username: String,
        password: String,
        coverArtId: String,
        size: Int = 300,
    ): String {
        val salt = (coverArtId.hashCode() and 0x7fffffff).toString()
        val token = md5("$password$salt")
        val params = listOf(
            "u" to username,
            "t" to token,
            "s" to salt,
            "v" to "1.16.1",
            "c" to "ftpmusic",
            "f" to "json",
            "size" to size.toString(),
        ).joinToString("&") { "${it.first}=${it.second}" }
        return "${serverUrl.trimEnd('/')}/rest/getCoverArt?id=$coverArtId&$params"
    }

    private val backingUrlCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 256
    }
    private val coverArtUrlCache = java.util.Collections.synchronizedMap(backingUrlCache)

    /**
     * Cached version — reuses auth params per coverArtId so Coil's disk cache
     * keeps hitting the same URL. The key includes base/username/password:
     * keying on `coverArtId:size` alone returned a stale (or empty-base) URL
     * forever after a server or credential change.
     */
    fun buildCoverArtUrlCached(
        serverUrl: String,
        username: String,
        password: String,
        coverArtId: String,
        size: Int = 300,
    ): String {
        val key = "$serverUrl|$username|$password|$coverArtId|$size"
        return coverArtUrlCache.getOrPut(key) {
            buildCoverArtUrl(serverUrl, username, password, coverArtId, size)
        }
    }

    private fun md5(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        val digest = md.digest(input.toByteArray())
        return BigInteger(1, digest).toString(16).padStart(32, '0')
    }

    /** Check Subsonic response status. Returns true on "ok", false on "failed". */
    fun checkResponseStatus(response: Map<String, Any>): Boolean {
        val sr = response["subsonic-response"] as? Map<*, *> ?: return true // assume ok if malformed
        return sr["status"] as? String != "failed"
    }

    /** Extract error message from a failed Subsonic response. */
    fun getResponseError(response: Map<String, Any>): String {
        val sr = response["subsonic-response"] as? Map<*, *> ?: return "Unknown error"
        val error = sr["error"] as? Map<*, *> ?: return "Unknown error"
        return "${error["code"]}: ${error["message"]}"
    }

    /** Subsonic error code from a failed response, or null if absent/malformed. */
    fun getResponseErrorCode(response: Map<String, Any>): Int? {
        val sr = response["subsonic-response"] as? Map<*, *> ?: return null
        val error = sr["error"] as? Map<*, *> ?: return null
        return when (val code = error["code"]) {
            is Number -> code.toInt()
            is String -> code.toIntOrNull()
            else -> null
        }
    }

    /**
     * Subsonic returns HTTP 200 even for auth failures — the truth is in
     * `subsonic-response.status`. Throw when status is failed so callers
     * (Connect / Settings Test) never treat a rejected login as success.
     * On ok, marks the server reachable (validated JSON path, not raw HTTP).
     */
    fun requireOk(response: Map<String, Any>) {
        if (!checkResponseStatus(response)) {
            throw IllegalStateException(getResponseError(response))
        }
        com.lucasdss.ftpmusic.app.di.ReachabilityStateHolder.onApiSuccess()
    }
}
