package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker
import com.lucasdss.ftpmusic.app.playback.PlaybackStateProvider
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class BackupScheduleWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val schedule: BackupScheduleStore,
    private val archive: BackupArchive,
    private val playback: PlaybackStateProvider,
    private val metadataSync: MetadataSyncWorker,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!schedule.enabled()) return Result.success()
        val state = playback.playbackState.value
        if (BackupRunPolicy.shouldSkip(
                isPlaying = state.isPlaying,
                isBuffering = state.isBuffering,
                librarySyncRunning = metadataSync.status.value.isRunning,
            )
        ) {
            return Result.success()
        }
        return when (archive.runAutomatic()) {
            AutomaticBackupResult.Ok,
            AutomaticBackupResult.Skipped,
            AutomaticBackupResult.Failed,
            -> Result.success()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "config_backup"
    }
}
