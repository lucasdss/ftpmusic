package com.lucasdss.ftpmusic.app.playback.loudness

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object OfflineLufsScheduler {
    private const val UNIQUE = "offline_lufs_scan"

    /**
     * @param replaceExisting When true (worker self-continuation), use REPLACE so
     *   a new batch can enqueue while the current unique work is still RUNNING.
     *   KEEP would be a silent no-op and leave the scan stuck after the first batch.
     */
    fun enqueue(context: Context, replaceExisting: Boolean = false) {
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(false)
            .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
            .build()
        val request = OneTimeWorkRequestBuilder<OfflineLufsWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(
                androidx.work.BackoffPolicy.EXPONENTIAL,
                30,
                TimeUnit.SECONDS,
            )
            .addTag(UNIQUE)
            .build()
        val policy = if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        try {
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE, policy, request)
        } catch (e: Exception) {
            android.util.Log.d("ftpmusic-lufs", "WorkManager unavailable: ${e.message}")
        }
    }

    /** Cancel pending/running offline LUFS work when the user turns the opt-in off. */
    fun cancel(context: Context) {
        try {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE)
        } catch (e: Exception) {
            android.util.Log.d("ftpmusic-lufs", "WorkManager cancel unavailable: ${e.message}")
        }
    }
}
