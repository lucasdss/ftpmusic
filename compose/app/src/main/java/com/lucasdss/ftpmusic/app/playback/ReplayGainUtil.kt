package com.lucasdss.ftpmusic.app.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.lucasdss.ftpmusic.app.data.model.Track
import kotlin.math.pow

/**
 * OpenSubsonic ReplayGain apply path for local ExoPlayer.
 * Spec: specs/replaygain-loudness-spec.md
 */
object ReplayGainUtil {
    const val EXTRA_TRACK_GAIN = "replaygain_track_gain"
    const val EXTRA_ALBUM_GAIN = "replaygain_album_gain"
    const val EXTRA_TRACK_PEAK = "replaygain_track_peak"
    const val EXTRA_ALBUM_PEAK = "replaygain_album_peak"
    const val EXTRA_LOCAL_GAIN = "replaygain_local_gain"
    const val EXTRA_LOCAL_PEAK = "replaygain_local_peak"
    const val EXTRA_HAS_LOCAL_AUDIO = "has_local_audio"

    /** Prefer track gain when present (including 0 dB); else album. */
    fun selectGain(trackGain: Float?, albumGain: Float?): Float? =
        trackGain ?: albumGain

    /**
     * Select gain for [mode]. [albumContext] only affects [LoudnessMode.AUTOMATIC].
     */
    fun selectGainForMode(
        mode: LoudnessMode,
        trackGain: Float?,
        albumGain: Float?,
        albumContext: Boolean,
    ): Float? {
        if (mode == LoudnessMode.OFF) return null
        return when (mode) {
            LoudnessMode.TRACK -> trackGain ?: albumGain
            LoudnessMode.ALBUM -> albumGain ?: trackGain
            LoudnessMode.AUTOMATIC ->
                if (albumContext) albumGain ?: trackGain else trackGain ?: albumGain
            LoudnessMode.OFF -> null
        }
    }

    fun dbToLinear(gainDb: Float): Float =
        10.0.pow(gainDb.toDouble() / 20.0).toFloat()

    /**
     * Clamp to ±20 dB, then limit positive boosts by peak (or +6 dB if no peak).
     */
    fun clampReplayGainDb(gainDb: Float, peak: Float?): Float {
        if (!gainDb.isFinite()) return 0f
        var g = gainDb.coerceIn(-20f, 20f)
        if (g <= 0f) return g
        val safePeak = peak?.takeIf { it.isFinite() && it > 0f }
        if (safePeak != null) {
            // Max boost so peak * 10^(g/20) <= 0.99
            val maxLinear = 0.99f / safePeak
            if (maxLinear <= 1f) {
                g = 0f
            } else {
                val maxDb = (20.0 * kotlin.math.log10(maxLinear.toDouble())).toFloat()
                g = minOf(g, maxDb)
            }
        } else {
            g = minOf(g, 6f)
        }
        return g.coerceIn(-20f, 20f)
    }

    fun multiplierFromExtras(
        extras: Bundle?,
        mode: LoudnessMode = LoudnessMode.TRACK,
        albumContext: Boolean = false,
        allowLocalFill: Boolean = false,
    ): Float {
        if (extras == null || mode == LoudnessMode.OFF) return 1f
        val trackGain = extras.getFloatOrNull(EXTRA_TRACK_GAIN)
        val albumGain = extras.getFloatOrNull(EXTRA_ALBUM_GAIN)
        var gain = selectGainForMode(mode, trackGain, albumGain, albumContext)
        var peak: Float? = null
        if (gain != null) {
            peak = when {
                mode == LoudnessMode.ALBUM || (mode == LoudnessMode.AUTOMATIC && albumContext) ->
                    extras.getFloatOrNull(EXTRA_ALBUM_PEAK)
                        ?: extras.getFloatOrNull(EXTRA_TRACK_PEAK)
                else ->
                    if (trackGain != null) {
                        extras.getFloatOrNull(EXTRA_TRACK_PEAK)
                    } else {
                        extras.getFloatOrNull(EXTRA_ALBUM_PEAK)
                    }
            }
        } else if (allowLocalFill) {
            gain = extras.getFloatOrNull(EXTRA_LOCAL_GAIN)
            peak = extras.getFloatOrNull(EXTRA_LOCAL_PEAK)
        }
        if (gain == null) return 1f
        return dbToLinear(clampReplayGainDb(gain, peak))
    }

    fun Bundle.putReplayGainExtras(
        trackGain: Float?,
        albumGain: Float?,
        trackPeak: Float?,
        albumPeak: Float?,
        localGain: Float? = null,
        localPeak: Float? = null,
        hasLocalAudio: Boolean = false,
    ) {
        if (trackGain != null) putFloat(EXTRA_TRACK_GAIN, trackGain)
        if (albumGain != null) putFloat(EXTRA_ALBUM_GAIN, albumGain)
        if (trackPeak != null && trackPeak > 0f) putFloat(EXTRA_TRACK_PEAK, trackPeak)
        if (albumPeak != null && albumPeak > 0f) putFloat(EXTRA_ALBUM_PEAK, albumPeak)
        if (localGain != null) putFloat(EXTRA_LOCAL_GAIN, localGain)
        if (localPeak != null && localPeak > 0f) putFloat(EXTRA_LOCAL_PEAK, localPeak)
        if (hasLocalAudio) putBoolean(EXTRA_HAS_LOCAL_AUDIO, true)
    }

    /** Write every loudness field carried on a playback [Track]. */
    fun Bundle.putReplayGainExtras(track: Track) {
        putReplayGainExtras(
            trackGain = track.rgTrackGain,
            albumGain = track.rgAlbumGain,
            trackPeak = track.rgTrackPeak,
            albumPeak = track.rgAlbumPeak,
            localGain = track.rgLocalGain,
            localPeak = track.rgLocalPeak,
            hasLocalAudio = track.hasLocalAudio,
        )
    }

    /**
     * Read [putReplayGainExtras] keys back onto [track].
     * Missing keys stay null (0 dB is a real tag when the key is present).
     */
    fun withReplayGainExtras(track: Track, extras: Bundle?): Track {
        if (extras == null) return track
        return track.copy(
            rgTrackGain = extras.getFloatOrNull(EXTRA_TRACK_GAIN),
            rgAlbumGain = extras.getFloatOrNull(EXTRA_ALBUM_GAIN),
            rgTrackPeak = extras.getFloatOrNull(EXTRA_TRACK_PEAK),
            rgAlbumPeak = extras.getFloatOrNull(EXTRA_ALBUM_PEAK),
            rgLocalGain = extras.getFloatOrNull(EXTRA_LOCAL_GAIN),
            rgLocalPeak = extras.getFloatOrNull(EXTRA_LOCAL_PEAK),
            hasLocalAudio = hasLocalAudio(extras),
        )
    }

    fun hasLocalAudio(extras: Bundle?): Boolean =
        extras?.getBoolean(EXTRA_HAS_LOCAL_AUDIO, false) == true

    /** True when cached-only gate should suppress leveling for this item. */
    fun shouldSkipCachedOnly(cachedOnly: Boolean, extras: Bundle?): Boolean =
        cachedOnly && !hasLocalAudio(extras)

    /**
     * Single volume apply: [userVolume] × RG multiplier when leveling is on and not casting.
     */
    fun applyPlaybackVolume(
        exo: Player?,
        userVolume: Float,
        item: MediaItem?,
        levelingOn: Boolean,
        casting: Boolean,
        mode: LoudnessMode = if (levelingOn) PlayerHolder.loudnessMode else LoudnessMode.OFF,
        albumContext: Boolean = PlayerHolder.loudnessAlbumContext,
        cachedOnly: Boolean = PlayerHolder.loudnessCachedOnly,
        allowLocalFill: Boolean = PlayerHolder.loudnessOfflineLufsEnabled,
    ) {
        // Volume apply works on any Player (ExoPlayer in production; mocks in tests).
        val player = exo ?: return
        val user = userVolume.coerceIn(0f, 1f)
        val effectiveMode =
            if (!levelingOn || mode == LoudnessMode.OFF) {
                LoudnessMode.OFF
            } else {
                mode
            }
        if (casting || effectiveMode == LoudnessMode.OFF) {
            player.volume = user
            PlayerHolder.rgMultiplier = 1f
            return
        }
        val extras = item?.mediaMetadata?.extras
        if (cachedOnly && !hasLocalAudio(extras)) {
            player.volume = user
            PlayerHolder.rgMultiplier = 1f
            return
        }
        val mult = multiplierFromExtras(
            extras = extras,
            mode = effectiveMode,
            albumContext = albumContext,
            allowLocalFill = allowLocalFill,
        )
        PlayerHolder.rgMultiplier = mult
        player.volume = (user * mult).coerceIn(0f, 1f)
    }

    /**
     * Patch [EXTRA_LOCAL_GAIN]/[EXTRA_LOCAL_PEAK] onto every Exo queue row whose
     * [MediaItem.mediaId] matches [trackId], then re-apply volume if that row is current.
     * Used when offline LUFS fills Room while the track is already queued.
     */
    fun refreshLocalGainOnPlayer(
        player: Player?,
        trackId: String,
        gain: Float,
        peak: Float?,
    ) {
        val p = player ?: return
        if (trackId.isBlank()) return
        val count = try {
            p.mediaItemCount
        } catch (_: Exception) {
            return
        }
        var touchedCurrent = false
        for (i in 0 until count) {
            val item = try {
                p.getMediaItemAt(i)
            } catch (_: Exception) {
                continue
            }
            if (item.mediaId != trackId) continue
            val extras = Bundle(item.mediaMetadata.extras ?: Bundle())
            extras.putFloat(EXTRA_LOCAL_GAIN, gain)
            if (peak != null && peak > 0f) {
                extras.putFloat(EXTRA_LOCAL_PEAK, peak)
            } else {
                extras.remove(EXTRA_LOCAL_PEAK)
            }
            val meta = item.mediaMetadata.buildUpon().setExtras(extras).build()
            val updated = item.buildUpon().setMediaMetadata(meta).build()
            try {
                p.replaceMediaItem(i, updated)
            } catch (_: Exception) {
                continue
            }
            if (i == p.currentMediaItemIndex) touchedCurrent = true
        }
        if (touchedCurrent) {
            applyPlaybackVolume(
                exo = p,
                userVolume = PlayerHolder.userVolume,
                item = p.currentMediaItem,
                levelingOn = PlayerHolder.loudnessLevelingEnabled,
                casting = PlayerHolder.isCasting,
            )
        }
    }

    /** @deprecated Use [applyPlaybackVolume]. Kept for older call sites/tests. */
    fun applyReplayGain(player: Player?, trackGain: Float?, albumGain: Float?) {
        val exo = player as? ExoPlayer ?: return
        val gain = selectGain(trackGain, albumGain) ?: run {
            exo.volume = PlayerHolder.userVolume.coerceIn(0f, 1f)
            PlayerHolder.rgMultiplier = 1f
            return
        }
        val mult = dbToLinear(clampReplayGainDb(gain, null))
        PlayerHolder.rgMultiplier = mult
        exo.volume = (PlayerHolder.userVolume.coerceIn(0f, 1f) * mult).coerceIn(0f, 1f)
    }

    private fun Bundle.getFloatOrNull(key: String): Float? {
        if (!containsKey(key)) return null
        return getFloat(key)
    }
}
