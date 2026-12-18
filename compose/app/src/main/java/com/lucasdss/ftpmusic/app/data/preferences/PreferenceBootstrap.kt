package com.lucasdss.ftpmusic.app.data.preferences

import com.google.gson.Gson
import com.lucasdss.ftpmusic.app.data.cache.CoverArtFallbackService
import com.lucasdss.ftpmusic.app.data.network.CustomHeadersInterceptor
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Restores Settings prefs that live in process RAM after process death.
 * Called from [com.lucasdss.ftpmusic.app.FtpmusicApp.onCreate] so consumers
 * work before the user opens Settings (ADR-0044).
 */
@Singleton
class PreferenceBootstrap @Inject constructor(
    private val storage: SecureStorage,
    private val playbackManager: PlaybackManager,
    private val coverArtFallback: CoverArtFallbackService,
) {

    fun hydrate() {
        hydrateCustomHeaders()
        hydrateJournalAndContinuousPlay()
        hydrateLoudnessLeveling()
        hydrateCoverArtQuota()
    }

    fun hydrateLoudnessLeveling() {
        PlayerHolder.loudnessMode =
            com.lucasdss.ftpmusic.app.playback.LoudnessMode.fromStorage(
                storage.get(SecureStorage.KEY_LOUDNESS_LEVELING),
            )
        PlayerHolder.loudnessCachedOnly =
            storage.get(SecureStorage.KEY_LOUDNESS_CACHED_ONLY)?.toBooleanStrictOrNull() ?: false
        PlayerHolder.loudnessOfflineLufsEnabled =
            storage.get(SecureStorage.KEY_LOUDNESS_OFFLINE_LUFS)?.toBooleanStrictOrNull() ?: false
        PlayerHolder.loudnessAlbumContext =
            storage.get(SecureStorage.KEY_LOUDNESS_ALBUM_CONTEXT)?.toBooleanStrictOrNull() ?: false
        PlayerHolder.loudnessTargetLufs =
            com.lucasdss.ftpmusic.app.playback.LoudnessReference.fromStorage(
                storage.get(SecureStorage.KEY_LOUDNESS_TARGET),
            ).lufs
    }

    fun hydrateCustomHeaders() {
        val raw = storage.get(SecureStorage.KEY_CUSTOM_HEADERS) ?: return
        val headers = parseCustomHeaders(raw)
        CustomHeadersInterceptor.updateHeaders(headers)
    }

    fun hydrateJournalAndContinuousPlay() {
        val journalCap = storage.get(SecureStorage.KEY_QUEUE_JOURNAL_CAP)?.toIntOrNull() ?: 100
        playbackManager.setJournalCap(journalCap.coerceIn(10, 500))
        val continuous = storage.get(SecureStorage.KEY_CONTINUOUS_PLAY_ENABLED)
            ?.toBooleanStrictOrNull() ?: true
        playbackManager.setContinuousPlayEnabled(continuous)
        // Session kill switch survives process death; default follows master (ON).
        val session = storage.get(SecureStorage.KEY_SESSION_AUTOPLAY_ENABLED)
            ?.toBooleanStrictOrNull() ?: continuous
        playbackManager.hydrateSessionAutoplay(session)
    }

    fun hydrateCoverArtQuota() {
        val mb = storage.get(SecureStorage.KEY_COVER_ART_QUOTA_MB)?.toIntOrNull()
            ?: CoverArtFallbackService.DEFAULT_QUOTA_MB
        coverArtFallback.maxCacheBytes = mb.coerceIn(50, 1000).toLong() * 1024 * 1024
    }

    companion object {
        private val gson = Gson()

        /**
         * Encode headers as JSON `[["k","v"],...]` so values may contain `=` or `||`.
         * Falls back readers still accept legacy `k=v||k2=v2`.
         *
         * Uses `Array<Array<String>>` (not Gson TypeToken) so R8 minify cannot
         * strip generic signatures and crash [FtpmusicApp] on cold start.
         */
        fun encodeCustomHeaders(headers: List<Pair<String, String>>): String {
            val sanitized = CustomHeadersInterceptor.sanitizeHeaders(headers)
            val payload = sanitized.map { arrayOf(it.first, it.second) }.toTypedArray()
            return gson.toJson(payload)
        }

        /** Parse JSON encoding, or legacy `k=v||k2=v2`. */
        fun parseCustomHeaders(raw: String): List<Pair<String, String>> {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return emptyList()
            if (trimmed.startsWith("[")) {
                return runCatching {
                    val rows = gson.fromJson(trimmed, Array<Array<String>>::class.java)
                        ?: emptyArray()
                    CustomHeadersInterceptor.sanitizeHeaders(
                        rows.mapNotNull { row ->
                            if (row.size >= 2) row[0] to row[1] else null
                        },
                    )
                }.getOrElse { parseLegacyCustomHeaders(trimmed) }
            }
            return parseLegacyCustomHeaders(trimmed)
        }

        private fun parseLegacyCustomHeaders(raw: String): List<Pair<String, String>> =
            CustomHeadersInterceptor.sanitizeHeaders(
                raw.split("||").mapNotNull { part ->
                    val eq = part.indexOf('=')
                    if (eq > 0) part.substring(0, eq) to part.substring(eq + 1) else null
                },
            )
    }
}
