package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BackupScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun sync(enabled: Boolean) {
        try {
            val workManager = WorkManager.getInstance(context)
            if (!enabled) {
                workManager.cancelUniqueWork(BackupScheduleWorker.UNIQUE_WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<BackupScheduleWorker>(24, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresCharging(true)
                        .setRequiresDeviceIdle(true)
                        .setRequiresBatteryNotLow(true)
                        .setRequiresStorageNotLow(true)
                        .build(),
                )
                .addTag(BackupScheduleWorker.UNIQUE_WORK_NAME)
                .build()
            workManager.enqueueUniquePeriodicWork(
                BackupScheduleWorker.UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        } catch (e: IllegalStateException) {
            // WorkManager not initialized yet (unit tests / early process).
            Log.w(TAG, "Backup schedule sync skipped: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "ftpmusic-backup"
    }
}
