package com.lucasdss.ftpmusic.app.data.backup

import android.app.Application

import androidx.test.core.app.ApplicationProvider
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import androidx.work.testing.WorkManagerTestInitHelper
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackupSchedulerTest {
    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerImpl.setDelegate(null)
    }

    @After
    fun tearDown() {
        WorkManagerImpl.setDelegate(null)
    }

    @Test
    fun syncEnqueuesConfigBackupWithIdleChargingConstraints() {
        assertEquals("config_backup", BackupScheduleWorker.UNIQUE_WORK_NAME)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val workManager = WorkManager.getInstance(context)
        val name = BackupScheduleWorker.UNIQUE_WORK_NAME

        // Charging keeps the decoy from running in the test scheduler. KEEP would
        // leave this 15-minute request; UPDATE must replace it.
        val decoy = PeriodicWorkRequestBuilder<BackupScheduleWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiresCharging(true).build())
            .build()
        workManager.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.KEEP, decoy)
            .result
            .get(5, TimeUnit.SECONDS)
        ShadowLooper.idleMainLooper()

        val scheduler = BackupScheduler(context)
        ShadowLog.clear()
        scheduler.sync(enabled = true)
        ShadowLooper.idleMainLooper()

        val infos = workManager.getWorkInfosForUniqueWork(name).get(5, TimeUnit.SECONDS)
        val detail = infos.joinToString { "${it.state} interval=${it.periodicityInfo?.repeatIntervalMillis}" }
        val skipped = ShadowLog.getLogs().filter { it.tag == "ftpmusic-backup" }.joinToString { it.msg }
        val enqueued = infos.filter { it.state == WorkInfo.State.ENQUEUED }
        assertEquals("work=[$detail] skipped=[$skipped]", 1, enqueued.size)
        val info = enqueued.single()
        assertEquals(TimeUnit.HOURS.toMillis(24), info.periodicityInfo!!.repeatIntervalMillis)
        assertEquals(0L, info.initialDelayMillis)
        assertTrue(info.tags.contains(name))
        assertTrue(info.tags.contains(BackupScheduleWorker::class.java.name))
        assertEquals(
            Constraints.Builder()
                .setRequiresCharging(true)
                .setRequiresDeviceIdle(true)
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .build(),
            info.constraints,
        )

        scheduler.sync(enabled = true)
        val again = workManager.getWorkInfosForUniqueWork(name)
            .get(5, TimeUnit.SECONDS)
            .filter { it.state == WorkInfo.State.ENQUEUED }
        assertEquals(1, again.size)

        scheduler.sync(enabled = false)
        val cancelled = workManager.getWorkInfosForUniqueWork(name).get(5, TimeUnit.SECONDS)
        assertTrue(cancelled.none { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING })
        assertTrue(cancelled.any { it.state == WorkInfo.State.CANCELLED })

        // When WorkManager is unavailable, sync must not throw and must log.
        // Full-suite pollution can leave getInstance resolvable after setDelegate(null);
        // then the skip path is not exercised and zero skip logs is OK.
        WorkManagerImpl.setDelegate(null)
        ShadowLog.clear()
        val wmUnavailable = try {
            WorkManager.getInstance(context)
            false
        } catch (_: IllegalStateException) {
            true
        }
        scheduler.sync(enabled = true)
        scheduler.sync(enabled = false)
        val logs = ShadowLog.getLogs().filter {
            it.tag == "ftpmusic-backup" && it.msg.contains("Backup schedule sync skipped")
        }
        if (wmUnavailable) {
            assertEquals("skip logs=$logs", 2, logs.size)
        } else {
            assertTrue("unexpected skip logs when WM still resolvable: $logs", logs.isEmpty())
        }
    }
}
