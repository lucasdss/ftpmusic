package com.lucasdss.ftpmusic.app.data.backup

import com.lucasdss.ftpmusic.app.data.security.SecureStorage

/**
 * Classifies SecureStorage keys for config backup.
 * Secrets are omitted unless the user opts in (then encrypted in `secrets.enc`).
 */
object BackupKeys {
    /** Always treated as secrets — never plain in prefs.json. */
    val SECRET_KEYS: Set<String> = setOf(
        SecureStorage.KEY_PASSWORD,
        SecureStorage.KEY_LASTFM_API_KEY,
        SecureStorage.KEY_CUSTOM_HEADERS,
        SecureStorage.KEY_PARTY_SESSION_ID,
        SecureStorage.KEY_PARTY_MEMBER_TOKEN,
        SecureStorage.KEY_PARTY_DEVICE_ID,
    )

    /**
     * Non-secret SecureStorage keys exported to prefs.json.
     * [SecureStorage.KEY_URL] and [SecureStorage.KEY_USERNAME] are connection
     * hints and are always included when present.
     */
    val PREF_KEYS: Set<String> = setOf(
        SecureStorage.KEY_URL,
        SecureStorage.KEY_USERNAME,
        SecureStorage.KEY_QUEUE_JOURNAL_CAP,
        SecureStorage.KEY_CONTINUOUS_PLAY_ENABLED,
        SecureStorage.KEY_DISLIKE_SKIP_CURRENT,
        SecureStorage.KEY_SESSION_AUTOPLAY_ENABLED,
        SecureStorage.KEY_COVER_ART_QUOTA_MB,
        SecureStorage.KEY_COVER_STYLE_PACK,
        SecureStorage.KEY_THEMED_COVER_ART,
        SecureStorage.KEY_AUDIO_CACHE_MAX_BYTES,
        SecureStorage.KEY_SYNC_INTERVAL_HOURS,
        SecureStorage.KEY_HOME_RECENT_TTL_MINUTES,
        SecureStorage.KEY_PREFER_ITUNES_ART,
        SecureStorage.KEY_QUEUE_OVERWRITE_BEHAVIOR,
        SecureStorage.KEY_ADD_TO_QUEUE_PLACEMENT,
        SecureStorage.KEY_ARTIST_PLAY_ORDER,
        SecureStorage.KEY_ARTIST_SONGS_SORT,
        SecureStorage.KEY_ALBUM_TRACK_SORT,
        SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS,
        SecureStorage.KEY_DOWNLOAD_QUALITY,
        SecureStorage.KEY_OFFLINE_MODE,
        SecureStorage.KEY_HOME_SHOW_PLAYLISTS,
        SecureStorage.KEY_HOME_SHOW_FAV_ARTISTS,
        SecureStorage.KEY_HOME_SHOW_FAV_ALBUMS,
        SecureStorage.KEY_HOME_SHOW_FAV_RADIO,
        SecureStorage.KEY_PLAYBACK_NOTIFICATIONS,
        SecureStorage.KEY_DOWNLOAD_MOBILE_DATA,
        SecureStorage.KEY_CELLULAR_MEDIA_POLICY,
        SecureStorage.KEY_LIBRARY_SYNC_WIFI_ONLY,
        SecureStorage.KEY_NAV_HIDE_LABELS,
        SecureStorage.KEY_CAR_BT_RESUME_ENABLED,
        SecureStorage.KEY_CAR_BT_DEVICE_MACS,
        SecureStorage.KEY_BT_RESUME_ENABLED,
        SecureStorage.KEY_BT_RESUME_MODE,
        SecureStorage.KEY_BT_DEVICE_MACS,
        SecureStorage.KEY_BT_IGNORE_REMOTE_STOP,
        SecureStorage.KEY_BT_RESUME_EVENTS,
        SecureStorage.KEY_BT_AUTOPLAY_TIP_SHOWN,
        SecureStorage.KEY_SEARCH_LYRICS,
        SecureStorage.KEY_TYPO_DENSITY,
        SecureStorage.KEY_TYPO_HEADING_SCALE,
        SecureStorage.KEY_TYPO_BODY_SCALE,
        SecureStorage.KEY_TYPO_LABEL_SCALE,
        SecureStorage.KEY_TYPO_UI_FONT,
        SecureStorage.KEY_TYPO_CAPTION_FONT,
        SecureStorage.KEY_TYPO_WEIGHT_BIAS,
        SecureStorage.KEY_LIST_SHOW_REACTIONS,
        SecureStorage.KEY_LIST_SHOW_DURATION,
        SecureStorage.KEY_LIST_SHOW_ALBUM_TRACK_NUMBERS,
        SecureStorage.KEY_LIST_SHOW_SEQUENCE,
        SecureStorage.KEY_LIST_AUTO_CENTER_NOW_PLAYING,
        SecureStorage.KEY_PLAYER_HAPTICS_ENABLED,
        SecureStorage.KEY_PLAYER_SEEK_STYLE,
        SecureStorage.KEY_PLAYER_SHOW_SLEEP_TIMER,
        SecureStorage.KEY_PLAYER_SHOW_LYRICS_CHIP,
        SecureStorage.KEY_PLAYER_SHOW_REACTIONS_RATING,
        SecureStorage.KEY_LOUDNESS_LEVELING,
        SecureStorage.KEY_LOUDNESS_CACHED_ONLY,
        SecureStorage.KEY_LOUDNESS_OFFLINE_LUFS,
        SecureStorage.KEY_LOUDNESS_ALBUM_CONTEXT,
        SecureStorage.KEY_LOUDNESS_TARGET,
        SecureStorage.KEY_CAST_RG_TRANSCODE,
        SecureStorage.KEY_CAST_RG_FORMAT,
        SecureStorage.KEY_AA_CONNECT_ALERT_ENABLED,
        SecureStorage.KEY_AA_SEEN_CONTROLLERS,
        SecureStorage.KEY_LISTEN_HISTORY_SEEDED,
    )

    const val CAST_FROM_PHONE = "cast.cast_from_phone"
    const val CAST_USE_HTTP = "cast.cast_use_http"

    /** SharedPreferences name for local EQ curves (exported as equalizer.json). */
    const val EQUALIZER_PREFS_NAME = "ftpmusic_equalizer"

    /** Zip entry for EQ SharedPreferences dump. */
    const val ENTRY_EQUALIZER = "equalizer.json"
}
