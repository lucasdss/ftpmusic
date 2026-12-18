package com.lucasdss.ftpmusic.app.playback

import android.net.Uri
import androidx.media3.cast.MediaItemConverter
import androidx.media3.common.MediaItem
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaTrack
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Converts Media3 [MediaItem]s (with direct Subsonic server URLs) to Cast [MediaQueueItem]s
 * and vice-versa.
 *
 * Local playback uses DIRECT Subsonic URLs — ExoPlayer's CacheDataSource handles caching
 * (no local proxy). Legacy proxy-format URLs (http://127.0.0.1:9000/stream?id=<id>&url=<encoded>)
 * from old persisted queues are still recognized and unwrapped.
 * Cast playback uses direct Subsonic URLs (Tier 1) or LAN proxy URLs (Tier 3, user-opt-in).
 *
 * URL resolution respects [CastPreferences.useHttpForCast] (http vs https) and
 * [CastPreferences.castFromPhone] (LAN proxy tier).
 */
@Singleton
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SubsonicMediaItemConverter @Inject constructor(
    private val castPreferences: CastPreferences,
    private val secureStorage: SecureStorage? = null,
) : MediaItemConverter {

    override fun toMediaQueueItem(item: MediaItem): MediaQueueItem =
        toMediaQueueItem(item, assignItemId = true)

    /**
     * @param assignItemId When true (queueLoad / ClearAndPlay), stamp
     *   `itemId = queueEntryId` so JumpTo/Remove/Move address Dual entryIds
     *   (ADR-0040). When false (`queueInsertItems` / Add / Play Next), leave
     *   itemId unassigned — Cast rejects inserts with a pre-set itemId
     *   (`INVALID_PARAMS` / "Invalid Request"). Entry identity still rides in
     *   customData.entryId for post-insert resolve.
     */
    fun toMediaQueueItem(item: MediaItem, assignItemId: Boolean): MediaQueueItem {
        val mediaId = item.mediaId
        val (castUrl, mimeType) = resolveReceiverPlayback(item)

        // Cast receiver uses streamDuration to calculate remaining time,
        // which drives preload (preloadTime fires when remaining ≤ preloadTime).
        // Without this, preload never triggers and auto-advance stalls.
        val durationMs = item.mediaMetadata.extras?.getLong("duration") ?: 0L

        val mediaInfo = MediaInfo.Builder(castUrl)
            .setContentType(mimeType)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setStreamDuration(durationMs)
            .setMetadata(buildCastMetadata(item))
            .build()

        // Embed trackId in customData for reverse-mapping by CastQueueWindow.
        // The receiver preserves customData through the session, allowing us to
        // map receiver itemIds back to full-queue mediaIds on transitions.
        val customData = org.json.JSONObject()
        customData.put("trackId", mediaId)
        val entryId = item.queueEntryId()
        if (entryId > 0) customData.put("entryId", entryId)
        // CastTimelineTracker may rebuild MediaItems via toMediaItem on cache
        // miss (raw queueLoad / reconnect). ReplayGain lives on extras, so
        // carry those keys through customData for Cast→local reapply.
        putReplayGainCustomData(customData, item.mediaMetadata.extras)

        val builder = MediaQueueItem.Builder(mediaInfo)
            .setAutoplay(true)
            // Receiver preloads the next item 45s before the current ends —
            // gives slower servers/transcodes time to buffer for gapless advance.
            // Without this, auto-advance stalls 5-15s while the receiver
            // connects and buffers from scratch.
            .setPreloadTime(45.0)
            .setCustomData(customData)
        if (assignItemId) {
            builder.setItemId(if (entryId > 0) entryId else mediaId.hashCode())
        }
        return builder.build()
    }

    /** Insert-path converter — itemId left for the receiver to assign. */
    fun toMediaQueueItemForInsert(item: MediaItem): MediaQueueItem =
        toMediaQueueItem(item, assignItemId = false)

    override fun toMediaItem(queueItem: MediaQueueItem): MediaItem {
        val mediaInfo = queueItem.media
        val castUrl = mediaInfo?.contentId
        // NEVER return MediaItem.EMPTY here: it has a null localConfiguration,
        // and its null URI crashes DefaultMediaSourceFactory.checkNotNull during
        // the Cast→ExoPlayer state transfer (onSessionEnding / onSessionUnavailable).
        // Build a valid fallback item instead.
        if (mediaInfo == null || castUrl.isNullOrEmpty()) {
            return buildFallbackItem(queueItem)
        }

        // Tier 3 LAN proxy URLs die when the Cast session ends — unwrap the embedded
        // remote URL so local playback doesn't point at a dead proxy.
        val localUrl = localUrlFromCastContentId(castUrl)

        // Extract track ID — prefer customData (set by CastQueueWindow), fall back to URL
        val trackId = queueItem.customData?.let { cd ->
            val id = cd.optString("trackId", "")
            if (id.isNotEmpty()) id else null
        } ?: extractTrackId(castUrl)

        val castMetadata = mediaInfo.metadata
        val extras = replayGainExtrasFromCustomData(queueItem.customData)
        val metadata = androidx.media3.common.MediaMetadata.Builder()
            .setTitle(castMetadata?.getString(MediaMetadata.KEY_TITLE))
            .setArtist(castMetadata?.getString(MediaMetadata.KEY_ARTIST))
            .setAlbumTitle(castMetadata?.getString(MediaMetadata.KEY_ALBUM_TITLE))
            .setExtras(extras)
            .apply {
                castMetadata?.getImages()?.firstOrNull()?.url?.toString()?.let { url ->
                    setArtworkUri(Uri.parse(url))
                }
            }
            .build()

        return MediaItem.Builder()
            .setMediaId(trackId ?: "")
            .setUri(localUrl) // Direct URL, not proxy — CacheDataSource handles local caching
            .setMediaMetadata(metadata)
            .build()
    }

    /**
     * Build a playable MediaItem when the Cast queue item lacks media/contentId.
     * Reconstructs a stream URL from the trackId if available (valid URI, avoids
     * the NPE in DefaultMediaSourceFactory), else uses a non-null placeholder.
     * Internal for regression testing.
     */
    internal fun buildFallbackItem(queueItem: MediaQueueItem): MediaItem {
        val trackId = queueItem.customData?.optString("trackId", "")
            ?.takeIf { it.isNotEmpty() }
        val url = if (trackId != null && com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.isConfigured()) {
            val base = com.lucasdss.ftpmusic.app.di.DynamicBaseUrl.url.trimEnd('/')
            "$base/rest/stream?id=$trackId"
        } else {
            "https://music.example.com/rest/stream?id=unknown"
        }
        val castMetadata = queueItem.media?.metadata
        val metadata = androidx.media3.common.MediaMetadata.Builder()
            .setTitle(castMetadata?.getString(MediaMetadata.KEY_TITLE))
            .setArtist(castMetadata?.getString(MediaMetadata.KEY_ARTIST))
            .setExtras(replayGainExtrasFromCustomData(queueItem.customData))
            .build()
        return MediaItem.Builder()
            .setMediaId(trackId ?: queueItem.itemId.toString())
            .setUri(url)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun putReplayGainCustomData(customData: org.json.JSONObject, extras: android.os.Bundle?) {
        if (extras == null) return
        fun putFloatKey(key: String) {
            if (!extras.containsKey(key)) return
            val value = extras.getFloat(key)
            // JSONObject.put rejects NaN/Infinity and would abort Cast convert.
            if (!value.isFinite()) return
            customData.put(key, value.toDouble())
        }
        putFloatKey(ReplayGainUtil.EXTRA_TRACK_GAIN)
        putFloatKey(ReplayGainUtil.EXTRA_ALBUM_GAIN)
        putFloatKey(ReplayGainUtil.EXTRA_TRACK_PEAK)
        putFloatKey(ReplayGainUtil.EXTRA_ALBUM_PEAK)
        putFloatKey(ReplayGainUtil.EXTRA_LOCAL_GAIN)
        putFloatKey(ReplayGainUtil.EXTRA_LOCAL_PEAK)
        if (extras.getBoolean(ReplayGainUtil.EXTRA_HAS_LOCAL_AUDIO, false)) {
            customData.put(ReplayGainUtil.EXTRA_HAS_LOCAL_AUDIO, true)
        }
    }

    private fun replayGainExtrasFromCustomData(customData: org.json.JSONObject?): android.os.Bundle {
        val extras = android.os.Bundle()
        if (customData == null) return extras
        fun takeFloat(key: String) {
            if (!customData.has(key) || customData.isNull(key)) return
            val value = customData.optDouble(key, Double.NaN).toFloat()
            if (value.isFinite()) extras.putFloat(key, value)
        }
        takeFloat(ReplayGainUtil.EXTRA_TRACK_GAIN)
        takeFloat(ReplayGainUtil.EXTRA_ALBUM_GAIN)
        takeFloat(ReplayGainUtil.EXTRA_TRACK_PEAK)
        takeFloat(ReplayGainUtil.EXTRA_ALBUM_PEAK)
        takeFloat(ReplayGainUtil.EXTRA_LOCAL_GAIN)
        takeFloat(ReplayGainUtil.EXTRA_LOCAL_PEAK)
        if (customData.optBoolean(ReplayGainUtil.EXTRA_HAS_LOCAL_AUDIO, false)) {
            extras.putBoolean(ReplayGainUtil.EXTRA_HAS_LOCAL_AUDIO, true)
        }
        return extras
    }

    // ── URL resolution ──────────────────────────────────────────────

    /**
     * Visible for testing: resolves the Cast URL from a proxy URL.
     * In production, [toMediaQueueItem] calls this internally.
     */
    @androidx.annotation.VisibleForTesting
    internal fun resolveCastUrlFromProxy(proxyUrl: String, mediaId: String): String {
        val remoteUrl = extractRemoteUrl(proxyUrl) ?: proxyUrl
        return resolveCastUrl(mediaId, remoteUrl)
    }

    /**
     * Receiver URL + MIME for [item]. Cast SDK [MediaInfo.contentId] is empty
     * in plain JVM unit tests, so tests assert this path instead.
     */
    @androidx.annotation.VisibleForTesting
    internal fun resolveReceiverPlayback(item: MediaItem): Pair<String, String> {
        val uriStr = item.localConfiguration?.uri?.toString() ?: ""
        val remoteUrl = extractRemoteUrl(uriStr) ?: uriStr
        // Tier 3 serves the cached original bytes and never asks Navidrome to
        // transcode, so a bake-in format would mislabel MIME and skip RG.
        val format = if (castPreferences.castFromPhone) {
            null
        } else {
            CastRgStreamPolicy.streamFormat(secureStorage)
        }
        val remoteForCast = CastRgStreamPolicy.withStreamFormat(remoteUrl, format)
        val castUrl = resolveCastUrl(item.mediaId, remoteForCast)
        val formatApplied = format != null &&
            (remoteForCast.contains("format=$format") || castUrl.contains("format=$format"))
        val mimeType = if (formatApplied) {
            CastRgStreamPolicy.mimeTypeForFormat(format) ?: resolveMimeType(item)
        } else {
            resolveMimeType(item)
        }
        return castUrl to mimeType
    }

    /** Unwrap Tier-3 proxy URLs and strip Cast RG `format=` for Dual/Exo restore. */
    @androidx.annotation.VisibleForTesting
    internal fun localUrlFromCastContentId(castUrl: String): String {
        val unwrapped = if (castUrl.contains(":9000/stream") && castUrl.contains("url=")) {
            extractRemoteUrl(castUrl) ?: castUrl
        } else {
            castUrl
        }
        return CastRgStreamPolicy.stripStreamFormat(unwrapped)
    }

    /**
     * Extract the embedded remote URL from legacy proxy URLs; returns null for direct URLs.
     * Legacy proxy format: http://127.0.0.1:9000/stream?id=<id>&url=<encodedRemoteUrl>
     * (also matches Tier 3 LAN proxy URLs, which use the same shape).
     */
    private fun extractRemoteUrl(proxyUrl: String): String? {
        if (!proxyUrl.contains("url=")) return null
        return try {
            // Use manual extraction for reliability in all environments
            val urlIdx = proxyUrl.indexOf("url=")
            if (urlIdx < 0) return null
            val encoded = proxyUrl.substring(urlIdx + 4)
            // Strip trailing params (but url= is the last param in our proxy URLs)
            val ampIdx = encoded.indexOf('&')
            val value = if (ampIdx > 0) encoded.substring(0, ampIdx) else encoded
            // Uri.getQueryParameter automatically decodes, but our manual approach doesn't.
            // Check if the value looks URL-encoded before decoding.
            if (value.contains("%")) {
                java.net.URLDecoder.decode(value, "UTF-8")
            } else {
                value
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Resolve the Cast-appropriate URL for a given track.
     *
     * Tier 1 (default): Direct Subsonic server URL, optionally downgraded to HTTP
     * on a site-local IPv4 literal (Cast Happy-Eyeballs otherwise prefers public
     * AAAA → Cloudflare Always-HTTPS, which Nest Hub cannot play).
     * Tier 3 (castFromPhone): LAN proxy URL — phone streams cached file to Cast receiver.
     */
    private fun resolveCastUrl(mediaId: String, remoteUrl: String): String {
        if (castPreferences.castFromPhone) {
            val lanIp = getLanIpAddress() ?: return remoteUrl
            val encoded = URLEncoder.encode(remoteUrl, "UTF-8")
            return "http://$lanIp:9000/stream?id=$mediaId&url=$encoded"
        }

        // Tier 1: Cast is LAN-only. Prefer http://<site-local-ipv4>/… so the
        // receiver never follows public DNS/AAAA to Cloudflare. If no LAN A
        // exists, keep the original URL (typically HTTPS) rather than a public
        // http://hostname that could leave the LAN.
        return if (castPreferences.useHttpForCast) {
            lanOnlyCastHttpUrl(remoteUrl) ?: remoteUrl
        } else {
            remoteUrl
        }
    }

    /**
     * Build a LAN-only Cast HTTP URL, or null if the host has no site-local IPv4.
     * Never returns a public-hostname HTTP URL.
     */
    internal fun lanOnlyCastHttpUrl(remoteUrl: String): String? {
        if (remoteUrl.isEmpty()) return null
        val httpUrl = when {
            remoteUrl.startsWith("https://") -> remoteUrl.replaceFirst("https://", "http://")
            remoteUrl.startsWith("http://") -> remoteUrl
            else -> return null
        }
        return preferLanIpv4Http(httpUrl)?.takeIf { isSiteLocalHttpUrl(it) }
    }

    /**
     * Rewrite `http://hostname/...` to `http://<site-local-ipv4>/...` when DNS
     * yields a LAN A record. Returns null when no site-local A exists (do not
     * fall back to a public hostname). Already-literal site-local IPv4 is kept.
     *
     * Uses [java.net.URI] (not android.net.Uri) so JVM unit tests can exercise it.
     */
    internal fun preferLanIpv4Http(httpUrl: String): String? {
        if (!httpUrl.startsWith("http://")) return null
        return try {
            val uri = java.net.URI(httpUrl)
            val host = uri.host ?: return null
            val ipv4 = when {
                IPV4_LITERAL.matches(host) -> host.takeIf { isSiteLocalIpv4Literal(it) }
                else -> resolveSiteLocalIpv4(host)
            } ?: return null
            val port = uri.port
            val authority = if (port != -1) "$ipv4:$port" else ipv4
            java.net.URI(
                uri.scheme,
                authority,
                uri.path,
                uri.query,
                uri.fragment,
            ).toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun isSiteLocalHttpUrl(url: String): Boolean = try {
        val host = java.net.URI(url).host ?: return false
        isSiteLocalIpv4Literal(host)
    } catch (_: Exception) {
        false
    }

    private fun isSiteLocalIpv4Literal(host: String): Boolean {
        if (!IPV4_LITERAL.matches(host)) return false
        return try {
            val addr = java.net.InetAddress.getByName(host)
            addr is java.net.Inet4Address && addr.isSiteLocalAddress
        } catch (_: Exception) {
            false
        }
    }

    /** Extract track ID from a Subsonic stream URL (id=<id> or /rest/stream?id=<id>). */
    private fun extractTrackId(castUrl: String): String? = try {
        Uri.parse(castUrl).getQueryParameter("id")
    } catch (_: Exception) {
        null
    }

    /** Get LAN IP address for Tier 3 Cast-from-Phone. */
    private fun getLanIpAddress(): String? = try {
        java.net.NetworkInterface.getNetworkInterfaces()?.asSequence()
            ?.flatMap { it.inetAddresses.asSequence() }
            ?.firstOrNull { it.isSiteLocalAddress && !it.isLoopbackAddress }
            ?.hostAddress
    } catch (_: Exception) {
        null
    }

    private fun resolveSiteLocalIpv4(host: String): String? = try {
        java.net.InetAddress.getAllByName(host)
            .firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress
    } catch (_: Exception) {
        null
    }

    // ── Metadata helpers ────────────────────────────────────────────

    private fun resolveMimeType(item: MediaItem): String {
        val mime = item.localConfiguration?.mimeType
        if (mime != null && mime != "application/octet-stream") return mime
        // Infer from URL extension
        val uri = item.localConfiguration?.uri?.toString() ?: return "audio/mpeg"
        return when {
            uri.contains(".flac", ignoreCase = true) -> "audio/flac"
            uri.contains(".ogg", ignoreCase = true) || uri.contains(".opus", ignoreCase = true) -> "audio/ogg"
            uri.contains(".aac", ignoreCase = true) -> "audio/aac"
            uri.contains(".wav", ignoreCase = true) -> "audio/wav"
            else -> "audio/mpeg"
        }
    }

    private fun buildCastMetadata(item: MediaItem): MediaMetadata {
        val src = item.mediaMetadata
        val cast = MediaMetadata(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK)
        src.title?.let { cast.putString(MediaMetadata.KEY_TITLE, it.toString()) }
        src.artist?.let { cast.putString(MediaMetadata.KEY_ARTIST, it.toString()) }
        src.albumTitle?.let { cast.putString(MediaMetadata.KEY_ALBUM_TITLE, it.toString()) }
        src.subtitle?.let { cast.putString(MediaMetadata.KEY_SUBTITLE, it.toString()) }
        src.artworkUri?.let { artwork ->
            val castArtwork = if (castPreferences.useHttpForCast) {
                lanOnlyCastHttpUrl(artwork.toString())?.let { Uri.parse(it) } ?: artwork
            } else {
                artwork
            }
            cast.addImage(com.google.android.gms.common.images.WebImage(castArtwork))
        }
        return cast
    }

    private companion object {
        private val IPV4_LITERAL = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")
    }
}
