package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.model.ReplayGainParse
import com.lucasdss.ftpmusic.app.data.model.Track
import kotlinx.coroutines.CancellationException

/**
 * Overlay Room ReplayGain / local LUFS / hasLocalAudio onto playback [Track]s.
 * Used when UI lists come from caches that omit rg_* (album cache, playlist entries).
 */
object LoudnessTrackEnricher {
    private const val ID_CHUNK = 500

    suspend fun enrich(trackDao: TrackDao, tracks: List<Track>): List<Track> {
        if (tracks.isEmpty()) return tracks
        return try {
            val byId = HashMap<String, com.lucasdss.ftpmusic.app.data.db.TrackEntity>(tracks.size)
            for (chunk in tracks.map { it.id }.chunked(ID_CHUNK)) {
                trackDao.getTracksByIds(chunk).forEach { byId[it.id] = it }
            }
            tracks.map { track ->
                val e = byId[track.id] ?: return@map track
                with(ReplayGainParse) {
                    track.withRoomLoudness(
                        rgTrackGain = e.rgTrackGain,
                        rgAlbumGain = e.rgAlbumGain,
                        rgTrackPeak = e.rgTrackPeak,
                        rgAlbumPeak = e.rgAlbumPeak,
                        rgLocalGain = e.rgLocalGain,
                        rgLocalPeak = e.rgLocalPeak,
                        hasLocalAudio = e.isDownloaded || !e.cachedFilePath.isNullOrBlank(),
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            tracks
        }
    }
}
