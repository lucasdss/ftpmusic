package com.lucasdss.ftpmusic.app.data.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.lucasdss.ftpmusic.app.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.GeneralSecurityException
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Outcome of a secret read that distinguishes "key absent" from "read failed".
 * A failed read (e.g. keystore momentarily unavailable, locked credential
 * storage) must never be treated as "no configuration" — that would silently
 * wipe working in-memory state.
 */
sealed interface SecretRead {
    data class Ok(val value: String) : SecretRead

    data object Missing : SecretRead

    data class Failed(val cause: Exception) : SecretRead
}

/** Minimal key-value secret storage. Implemented by [SecureStorage]. */
interface SecretStore {
    fun get(key: String): String?

    fun read(key: String): SecretRead

    /** @return false if the durable write failed. */
    fun put(key: String, value: String): Boolean

    /**
     * Write several keys in one durable transaction (no torn state).
     * @return false if the durable write failed.
     */
    fun putAll(values: Map<String, String>): Boolean

    fun remove(key: String)
}

@Singleton
class SecureStorage @Inject constructor(@ApplicationContext private val context: Context) : SecretStore {
    private val prefsName = "ftpmusic_secure"

    private val prefs: SharedPreferences by lazy { openPrefs() }

    private fun openPrefs(): SharedPreferences {
        // First attempt — never delete the file on failure.
        try {
            return createEncryptedPrefs()
        } catch (e: Exception) {
            android.util.Log.w(
                "ftpmusic-secure",
                "Encrypted prefs open failed (${e.javaClass.simpleName}): ${e.message}",
            )
        }
        // Second attempt without deleting — covers transient Keystore/StrongBox races.
        try {
            return createEncryptedPrefs()
        } catch (e: Exception) {
            android.util.Log.w(
                "ftpmusic-secure",
                "Encrypted prefs retry failed (${e.javaClass.simpleName}): ${e.message}",
            )
            if (!isLikelyCorruption(e)) {
                // Leave the file intact; surface failures on put/get.
                throw e
            }
        }
        // Confirmed corruption / permanently invalidated key — recreate empty store.
        android.util.Log.w("ftpmusic-secure", "Encrypted prefs corrupted, recreating")
        try {
            context.deleteSharedPreferences(prefsName)
        } catch (_: Exception) {
        }
        return createEncryptedPrefs()
    }

    private fun createEncryptedPrefs(): SharedPreferences {
        val key = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        return EncryptedSharedPreferences.create(
            prefsName,
            key,
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    /**
     * True only when the existing encrypted file / master key is unusable and
     * must be wiped. Transient Keystore service hiccups return false.
     */
    internal fun isLikelyCorruption(e: Throwable): Boolean {
        var cur: Throwable? = e
        while (cur != null) {
            when (cur) {
                is AEADBadTagException,
                is KeyPermanentlyInvalidatedException,
                is UnrecoverableKeyException,
                -> return true
                is GeneralSecurityException -> {
                    val msg = cur.message.orEmpty()
                    if (msg.contains("MAC", ignoreCase = true) ||
                        msg.contains("decrypt", ignoreCase = true) ||
                        msg.contains("bad tag", ignoreCase = true) ||
                        msg.contains("InvalidKey", ignoreCase = true)
                    ) {
                        return true
                    }
                }
            }
            // ProviderException / KeyStoreException without decrypt signals → transient.
            if (cur is ProviderException || cur is KeyStoreException) {
                val msg = cur.message.orEmpty()
                if (msg.contains("Key permanently invalidated", ignoreCase = true) ||
                    msg.contains("Signature/MAC verification failed", ignoreCase = true)
                ) {
                    return true
                }
            }
            cur = cur.cause
        }
        return false
    }

    override fun put(key: String, value: String): Boolean = try {
        // commit() (not apply()) — credentials must survive an immediate
        // process kill after "Settings saved".
        prefs.edit().putString(key, value).commit()
    } catch (e: Exception) {
        android.util.Log.w("ftpmusic-secure", "put($key) failed: ${e.javaClass.simpleName}")
        false
    }

    override fun putAll(values: Map<String, String>): Boolean {
        if (values.isEmpty()) return true
        return try {
            val editor = prefs.edit()
            values.forEach { (k, v) -> editor.putString(k, v) }
            editor.commit()
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-secure", "putAll failed: ${e.javaClass.simpleName}")
            false
        }
    }

    override fun get(key: String): String? = when (val result = read(key)) {
        is SecretRead.Ok -> result.value
        SecretRead.Missing -> null
        is SecretRead.Failed -> null
    }

    override fun read(key: String): SecretRead = try {
        val value = prefs.getString(key, null)
        if (BuildConfig.IMAGE_DIAGNOSTICS) {
            android.util.Log.w(
                "ftpmusic-secure",
                "[diag] read($key) -> ${if (value == null) "MISSING" else "ok(len=${value.length})"}",
            )
        }
        if (value == null) SecretRead.Missing else SecretRead.Ok(value)
    } catch (e: Exception) {
        if (BuildConfig.IMAGE_DIAGNOSTICS) {
            android.util.Log.w(
                "ftpmusic-secure",
                "[diag] read($key) FAILED: ${e.javaClass.simpleName}: ${e.message}",
            )
        }
        SecretRead.Failed(e)
    }

    override fun remove(key: String) {
        try {
            prefs.edit().remove(key).commit()
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-secure", "remove($key) failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Purge credentials stored by the REMOVED Remote Library Management
     * (yt-dlp) feature. Keys may linger in encrypted prefs from pre-1.0.0
     * configurations; the feature is gone, so delete them on startup.
     * Guarded no-op — storage failures must never crash startup.
     */
    fun removeRemoteSourceKeys() {
        listOf(
            "remote_source_header_name",
            "remote_source_header_value",
            "remote_source_url",
            "api_base_path",
            // Pre-1.0.0 legacy key names (first Play release resets versioning)
            "yt_header_name",
            "yt_header_value",
            "yt_server_url",
        ).forEach { remove(it) }
    }

    companion object {
        const val KEY_PASSWORD = "server_password"
        const val KEY_URL = "server_url"
        const val KEY_USERNAME = "server_username"
        const val KEY_QUEUE_JOURNAL_CAP = "queue_journal_cap"
        const val KEY_CONTINUOUS_PLAY_ENABLED = "continuous_play_enabled"

        /** Dislike of the current song skips to the next one. Missing key means on. */
        const val KEY_DISLIKE_SKIP_CURRENT = "dislike_skip_current"

        /**
         * Loudness mode: off | automatic | track | album.
         * Legacy values `true`/`false` still accepted via [com.lucasdss.ftpmusic.app.playback.LoudnessMode.fromStorage].
         */
        const val KEY_LOUDNESS_LEVELING = "playback_loudness_leveling"

        /** When true, apply ReplayGain only for cached/downloaded local audio. Default false. */
        const val KEY_LOUDNESS_CACHED_ONLY = "playback_loudness_cached_only"

        /** Opt-in offline LUFS estimate for untagged local files. Default false. */
        const val KEY_LOUDNESS_OFFLINE_LUFS = "playback_loudness_offline_lufs"

        /** Last play context was an album (Automatic loudness). Default false. */
        const val KEY_LOUDNESS_ALBUM_CONTEXT = "playback_loudness_album_context"

        /**
         * Loudness reference remap: `rg18` (−18 LUFS ReplayGain 2.0) or `ebu23` (−23 EBU).
         * Remap only — does not re-scan. Default rg18.
         */
        const val KEY_LOUDNESS_TARGET = "playback_loudness_target"

        /**
         * When true and casting, request Navidrome `format=opus_rg` (or configured
         * cast RG format) so the server bakes ReplayGain into the stream.
         */
        const val KEY_CAST_RG_TRANSCODE = "playback_cast_rg_transcode"

        /** OpenSubsonic stream `format` for Cast RG bake-in (default opus_rg). */
        const val KEY_CAST_RG_FORMAT = "playback_cast_rg_format"

        /**
         * Session Autoplay for the current queue (Queue kill switch).
         * Re-inits from [KEY_CONTINUOUS_PLAY_ENABLED] on each new context start.
         */
        const val KEY_SESSION_AUTOPLAY_ENABLED = "session_autoplay_enabled"
        const val KEY_COVER_ART_QUOTA_MB = "cover_art_quota_mb"

        /** ADR 0151: active bundled collection cover style pack id (anime, futuristic, …). */
        const val KEY_COVER_STYLE_PACK = "cover_style_pack"

        /** Apply active theme filter recipes to in-app album/artist art (default off). */
        const val KEY_THEMED_COVER_ART = "themed_cover_art"
        const val KEY_AUDIO_CACHE_MAX_BYTES = "audio_cache_max_bytes"
        const val KEY_SYNC_INTERVAL_HOURS = "sync_interval_hours"

        /** Home Recently Added refresh TTL in minutes (ADR-0109). Max = Sync Interval. */
        const val KEY_HOME_RECENT_TTL_MINUTES = "home_recent_ttl_minutes"
        const val KEY_PREFER_ITUNES_ART = "prefer_itunes_art"
        const val KEY_LASTFM_API_KEY = "lastfm_api_key"
        const val KEY_QUEUE_OVERWRITE_BEHAVIOR = "queue_overwrite_behavior"

        /** ADR-0135: Add to Queue placement — manual_end (default) | session_end. */
        const val KEY_ADD_TO_QUEUE_PLACEMENT = "add_to_queue_placement"

        /**
         * ADR-0145: Artist Play All order —
         * shuffle_albums (default) | shuffle | album_year_asc | album_year_desc |
         * album_name_asc | album_name_desc.
         */
        const val KEY_ARTIST_PLAY_ORDER = "artist_play_order"

        /**
         * ADR-0152: Artist Songs **browse** sort — independent from Play All.
         * play_count_desc (default) | play_count_asc | random | album_name_asc |
         * album_name_desc | album_year_asc | album_year_desc | track_name_asc |
         * track_name_desc.
         */
        const val KEY_ARTIST_SONGS_SORT = "artist_songs_sort"

        /** ADR-0152: Album detail track order — disc_track (default) | play_count_desc | play_count_asc. */
        const val KEY_ALBUM_TRACK_SORT = "album_track_sort"
        const val KEY_CUSTOM_HEADERS = "custom_headers"
        const val KEY_AUTO_DOWNLOAD_PLAYLISTS = "auto_download_playlists"

        /** ADR-0197: global download quality ceiling — original|high|standard|saver (default original). */
        const val KEY_DOWNLOAD_QUALITY = "download_quality"

        /** Software offline mode toggle — persisted so it survives process death. */
        const val KEY_OFFLINE_MODE = "offline_mode"

        // v43: Home section visibility toggles (Settings → Home & Favorites)
        const val KEY_HOME_SHOW_PLAYLISTS = "home_show_playlists"
        const val KEY_HOME_SHOW_FAV_ARTISTS = "home_show_fav_artists"
        const val KEY_HOME_SHOW_FAV_ALBUMS = "home_show_fav_albums"
        const val KEY_HOME_SHOW_FAV_RADIO = "home_show_fav_radio"

        // v46: Playback notifications feature toggle (Settings → Notifications).
        // OFF keeps the FGS-satisfying minimal notification, without media
        // controls/artwork (lock-screen controls disappear).
        const val KEY_PLAYBACK_NOTIFICATIONS = "playback_notifications"

        // v47 legacy: "Download on Wi-Fi only" — migrate once into KEY_CELLULAR_MEDIA_POLICY
        // (ADR-0105). Stop writing; still read for migration.
        const val KEY_DOWNLOAD_MOBILE_DATA = "download_mobile_data"

        // ADR-0105: cellular media policy (auto_cache | minimal | local_only)
        const val KEY_CELLULAR_MEDIA_POLICY = "cellular_media_policy"

        // ADR-0105: library FULL+DELTA sync waits for Wi‑Fi / Ethernet when true
        const val KEY_LIBRARY_SYNC_WIFI_ONLY = "library_sync_wifi_only"

        // v49: Hide bottom-nav labels (icon-only). Default OFF (labels shown).
        const val KEY_NAV_HIDE_LABELS = "nav_hide_labels"

        // v71 legacy (ADR-0071) — read fallback only; writes use KEY_BT_*.
        const val KEY_CAR_BT_RESUME_ENABLED = "car_bt_resume_enabled"
        const val KEY_CAR_BT_DEVICE_MACS = "car_bt_device_macs"

        // v72: Generic Bluetooth A2DP resume (ADR-0072).
        const val KEY_BT_RESUME_ENABLED = "bt_resume_enabled"
        const val KEY_BT_RESUME_MODE = "bt_resume_mode" // any | selected
        const val KEY_BT_DEVICE_MACS = "bt_device_macs"
        /** ADR-0154: treat remote Stop as Pause (keep queue for car reconnect). */
        const val KEY_BT_IGNORE_REMOTE_STOP = "bt_ignore_remote_stop"
        /** Newline-joined last-N BtResumeEvents lines (survive process death). */
        const val KEY_BT_RESUME_EVENTS = "bt_resume_events"
        /** One-shot tip to enable/configure Bluetooth auto play was shown. */
        const val KEY_BT_AUTOPLAY_TIP_SHOWN = "bt_autoplay_tip_shown"

        /** Opt-in: include lyrics_cache text in FTS rebuild (ADR 0080 / phase-2). */
        const val KEY_SEARCH_LYRICS = "search_lyrics_enabled"

        // ADR-0099 / ADR-0103: Settings → Typography (density + role scales + fonts)
        const val KEY_TYPO_DENSITY = "typo_density"
        const val KEY_TYPO_HEADING_SCALE = "typo_heading_scale"
        const val KEY_TYPO_BODY_SCALE = "typo_body_scale"
        const val KEY_TYPO_LABEL_SCALE = "typo_label_scale"
        const val KEY_TYPO_UI_FONT = "typo_ui_font"
        const val KEY_TYPO_CAPTION_FONT = "typo_caption_font"
        const val KEY_TYPO_WEIGHT_BIAS = "typo_weight_bias"

        // ADR-0104 / ADR-0105: Settings → Appearance — track list chrome (defaults ON)
        const val KEY_LIST_SHOW_REACTIONS = "list_show_reactions"
        const val KEY_LIST_SHOW_DURATION = "list_show_duration"
        const val KEY_LIST_SHOW_ALBUM_TRACK_NUMBERS = "list_show_album_track_numbers"
        const val KEY_LIST_SHOW_SEQUENCE = "list_show_sequence"

        // ADR-0126: Settings → Appearance — auto-scroll lists to now playing (default ON)
        const val KEY_LIST_AUTO_CENTER_NOW_PLAYING = "list_auto_center_now_playing"

        /** Appearance: player scrub / transport haptics (default ON). */
        const val KEY_PLAYER_HAPTICS_ENABLED = "player_haptics_enabled"

        // ADR-0183: Settings → Appearance — Now Playing chrome + seek style
        const val KEY_PLAYER_SEEK_STYLE = "player_seek_style"
        const val KEY_PLAYER_SHOW_SLEEP_TIMER = "player_show_sleep_timer"
        const val KEY_PLAYER_SHOW_LYRICS_CHIP = "player_show_lyrics_chip"
        const val KEY_PLAYER_SHOW_REACTIONS_RATING = "player_show_reactions_rating"

        /** ADR-0158: phone alert when Android Auto first connects (default ON). */
        const val KEY_AA_CONNECT_ALERT_ENABLED = "aa_connect_alert_enabled"
        /** Comma-separated Auto controller package fingerprints already notified. */
        const val KEY_AA_SEEN_CONTROLLERS = "aa_seen_controllers"

        /**
         * ADR-0166: first-setup listen seed from Subsonic playCount/playDate
         * completed for this install/account bind ("true" when done).
         */
        const val KEY_LISTEN_HISTORY_SEEDED = "listen_history_seeded"

        /** Active Web Jam host session id (survive process death for rebind). */
        const val KEY_PARTY_SESSION_ID = "party_session_id"
        /** Host member token for the active party session. */
        const val KEY_PARTY_MEMBER_TOKEN = "party_member_token"
        /** Stable playback-node device id (lease continuity across rebind). */
        const val KEY_PARTY_DEVICE_ID = "party_device_id"
    }
}
