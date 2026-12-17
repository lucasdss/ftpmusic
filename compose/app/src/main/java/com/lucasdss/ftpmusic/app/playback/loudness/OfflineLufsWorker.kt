package com.lucasdss.ftpmusic.app.playback.loudness

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import com.lucasdss.ftpmusic.app.playback.ReplayGainUtil
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Opt-in WorkManager job: measure LUFS for local cached/downloaded tracks that
 * lack OpenSubsonic ReplayGain tags. Writes [rg_local_gain] only; never overwrites tags.
 */
@HiltWorker
class OfflineLufsWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val trackDao: TrackDao,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!PlayerHolder.loudnessOfflineLufsEnabled) {
            return Result.success()
        }
        if (!LibEbur128.ensureLoaded()) {
            Log.w(TAG, "native lib unavailable — skipping")
            return Result.failure()
        }
        return try {
            val batch = trackDao.getTracksNeedingLocalLufs(BATCH)
            if (batch.isEmpty()) return Result.success()
            var ok = 0
            var failed = 0
            for (track in batch) {
                if (isStopped) return Result.success()
                val path = track.cachedFilePath ?: continue
                // Skip if tags appeared since query (race with metadata sync).
                if (track.rgTrackGain != null || track.rgAlbumGain != null) continue
                val measured = OfflineLufsAnalyzer.analyzeFile(applicationContext, path)
                if (measured != null) {
                    trackDao.setLocalReplayGain(
                        trackId = track.id,
                        gain = measured.gainDb,
                        peak = measured.truePeakLinear,
                    )
                    // Patch local Exo queue (not CastPlayer) so fill survives Cast end.
                    withContext(Dispatchers.Main.immediate) {
                        ReplayGainUtil.refreshLocalGainOnPlayer(
                            player = PlayerHolder.exoPlayer ?: PlayerHolder.player,
                            trackId = track.id,
                            gain = measured.gainDb,
                            peak = measured.truePeakLinear,
                        )
                    }
                    ok++
                } else {
                    // Neutral fill so corrupt/unreadable files leave the workset
                    // (avoids infinite WorkManager spin). 0 dB = no loudness change.
                    trackDao.setLocalReplayGain(trackId = track.id, gain = 0f, peak = null)
                    withContext(Dispatchers.Main.immediate) {
                        ReplayGainUtil.refreshLocalGainOnPlayer(
                            player = PlayerHolder.exoPlayer ?: PlayerHolder.player,
                            trackId = track.id,
                            gain = 0f,
                            peak = null,
                        )
                    }
                    failed++
                }
                delay(BETWEEN_TRACK_MS)
            }
            Log.d(TAG, "scanned=${batch.size} filled=$ok failed=$failed")
            // Continue when the batch was full and rows left the workset (fill
            // or 0 dB sentinel). ok-only gated scans after eight undecodable
            // files. REPLACE: KEEP is a no-op while this unique work is RUNNING.
            val retired = ok + failed
            if (retired > 0 && batch.size >= BATCH && PlayerHolder.loudnessOfflineLufsEnabled) {
                OfflineLufsScheduler.enqueue(applicationContext, replaceExisting = true)
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "offline LUFS failed: ${e.message}", e)
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val TAG = "ftpmusic-lufs"
        private const val BATCH = 8
        private const val BETWEEN_TRACK_MS = 100L
    }
}
