package com.lucasdss.ftpmusic.app.data.cache

import androidx.annotation.StringRes
import com.lucasdss.ftpmusic.app.R

/**
 * ADR-0197: global download quality ceiling.
 *
 * A ceiling, not a target: Navidrome/Subsonic downstream transcoding is
 * best-effort (it never upsamples), so the server may return a lower bitrate
 * when the source is below [maxBitRate]. [ORIGINAL] omits `maxBitRate` from
 * the stream URL entirely.
 *
 * The stream baseline is [HIGH] (320) — streaming, prefetch and warm-up lanes
 * keep the legacy `maxBitRate=320` default. Stream-only spans have no recorded
 * level (`download_quality = null`) and are treated as [HIGH] when deciding
 * promote vs re-fetch.
 */
enum class DownloadQuality(
    val key: String,
    @StringRes val labelRes: Int,
    @StringRes val hintRes: Int,
    /** Ordering for "stored satisfies requested": higher = better. */
    val rank: Int,
    /** `maxBitRate` query param; `null` = Original → omit the param. */
    val maxBitRate: Int?,
) {
    ORIGINAL(
        key = "original",
        labelRes = R.string.settings_download_quality_original,
        hintRes = R.string.settings_download_quality_original_hint,
        rank = 4,
        maxBitRate = null,
    ),
    HIGH(
        key = "high",
        labelRes = R.string.settings_download_quality_high,
        hintRes = R.string.settings_download_quality_high_hint,
        rank = 3,
        maxBitRate = 320,
    ),
    STANDARD(
        key = "standard",
        labelRes = R.string.settings_download_quality_standard,
        hintRes = R.string.settings_download_quality_standard_hint,
        rank = 2,
        maxBitRate = 160,
    ),
    SAVER(
        key = "saver",
        labelRes = R.string.settings_download_quality_saver,
        hintRes = R.string.settings_download_quality_saver_hint,
        rank = 1,
        maxBitRate = 96,
    );

    companion object {
        val DEFAULT: DownloadQuality = ORIGINAL

        /** Lenient parse: null / unknown values fall back to [DEFAULT] (Original). */
        fun fromKey(key: String?): DownloadQuality = fromKeyOrNull(key) ?: DEFAULT

        fun fromKeyOrNull(key: String?): DownloadQuality? = entries.firstOrNull { it.key == key }
    }
}
