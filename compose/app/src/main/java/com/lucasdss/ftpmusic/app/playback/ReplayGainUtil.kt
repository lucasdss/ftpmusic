package com.lucasdss.ftpmusic.app.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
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

    /** Prefer track gain when present (including 0 dB); else album. */
    fun selectGain(trackGain: Float?, albumGain: Float?): Float? =
        trackGain ?: albumGain

    fun dbToLinear(gainDb: Float): Float =
        10.0.pow(gainDb.toDouble() / 20.0).toFloat()

    /**
     * Clamp to ±20 dB, then limit positive boosts by peak (or +6 dB if no peak).
     */
    fun clampReplayGainDb(gainDb: Float, peak: Float?): Float {
        var g = gainDb.coerceIn(-20f, 20f)
        if (g <= 0f) return g
        if (peak != null && peak > 0f) {
            // Max boost so peak * 10^(g/20) <= 0.99
            val maxLinear = 0.99f / peak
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

    fun multiplierFromExtras(extras: Bundle?): Float {
        if (extras == null) return 1f
        val trackGain = extras.getFloatOrNull(EXTRA_TRACK_GAIN)
        val albumGain = extras.getFloatOrNull(EXTRA_ALBUM_GAIN)
        val gain = selectGain(trackGain, albumGain) ?: return 1f
        val peak = if (trackGain != null) {
            extras.getFloatOrNull(EXTRA_TRACK_PEAK)
        } else {
            extras.getFloatOrNull(EXTRA_ALBUM_PEAK)
        }
        return dbToLinear(clampReplayGainDb(gain, peak))
    }

    fun Bundle.putReplayGainExtras(
        trackGain: Float?,
        albumGain: Float?,
        trackPeak: Float?,
        albumPeak: Float?,
    ) {
        if (trackGain != null) putFloat(EXTRA_TRACK_GAIN, trackGain)
        if (albumGain != null) putFloat(EXTRA_ALBUM_GAIN, albumGain)
        if (trackPeak != null && trackPeak > 0f) putFloat(EXTRA_TRACK_PEAK, trackPeak)
        if (albumPeak != null && albumPeak > 0f) putFloat(EXTRA_ALBUM_PEAK, albumPeak)
    }

    /**
     * Single volume apply: [userVolume] × RG multiplier when leveling is on and not casting.
     */
    fun applyPlaybackVolume(
        exo: Player?,
        userVolume: Float,
        item: MediaItem?,
        levelingOn: Boolean,
        casting: Boolean,
    ) {
        val player = exo as? ExoPlayer ?: return
        val user = userVolume.coerceIn(0f, 1f)
        if (casting || !levelingOn) {
            player.volume = user
            PlayerHolder.rgMultiplier = 1f
            return
        }
        val mult = multiplierFromExtras(item?.mediaMetadata?.extras)
        PlayerHolder.rgMultiplier = mult
        player.volume = (user * mult).coerceIn(0f, 1f)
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
