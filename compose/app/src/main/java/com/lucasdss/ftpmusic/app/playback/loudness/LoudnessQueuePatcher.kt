package com.lucasdss.ftpmusic.app.playback.loudness

import android.os.Handler
import android.os.Looper
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import com.lucasdss.ftpmusic.app.playback.ReplayGainUtil

/**
 * Patches live Exo MediaItem extras when OpenSubsonic ReplayGain tags first
 * land in Room mid-queue (mirrors offline LUFS [ReplayGainUtil.refreshLocalGainOnPlayer]).
 */
object LoudnessQueuePatcher {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun onServerTagsMerged(rows: List<TrackEntity>) {
        if (rows.isEmpty()) return
        val snapshot = rows.map { row ->
            TagPatch(
                id = row.id,
                trackGain = row.rgTrackGain,
                albumGain = row.rgAlbumGain,
                trackPeak = row.rgTrackPeak,
                albumPeak = row.rgAlbumPeak,
            )
        }
        val apply = Runnable {
            val player = PlayerHolder.exoPlayer ?: PlayerHolder.player
            ReplayGainUtil.refreshServerGainsOnPlayer(
                player,
                snapshot.associate { patch ->
                    patch.id to ReplayGainUtil.ServerGainPatch(
                        trackGain = patch.trackGain,
                        albumGain = patch.albumGain,
                        trackPeak = patch.trackPeak,
                        albumPeak = patch.albumPeak,
                    )
                },
            )
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply.run()
        } else {
            mainHandler.post(apply)
        }
    }

    private data class TagPatch(
        val id: String,
        val trackGain: Float?,
        val albumGain: Float?,
        val trackPeak: Float?,
        val albumPeak: Float?,
    )
}
