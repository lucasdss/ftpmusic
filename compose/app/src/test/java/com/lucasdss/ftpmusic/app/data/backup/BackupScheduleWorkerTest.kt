package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker
import com.lucasdss.ftpmusic.app.data.db.SyncStatus
import com.lucasdss.ftpmusic.app.playback.PlaybackState
import com.lucasdss.ftpmusic.app.playback.PlaybackStateProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BackupScheduleWorkerTest {
    private val schedule: BackupScheduleStore = mockk()
    private val archive: BackupArchive = mockk()
    private val playback: PlaybackStateProvider = mockk()
    private val metadataSync: MetadataSyncWorker = mockk()
    private val context: Context = mockk(relaxed = true)
    private val params: WorkerParameters = mockk(relaxed = true)
    private val playbackState = MutableStateFlow(PlaybackState())
    private val syncStatus = MutableStateFlow(SyncStatus())

    @Before
    fun setUp() {
        every { schedule.enabled() } returns true
        every { playback.playbackState } returns playbackState
        every { metadataSync.status } returns syncStatus
        coEvery { archive.runAutomatic() } returns AutomaticBackupResult.Ok
        playbackState.value = PlaybackState()
        syncStatus.value = SyncStatus()
    }

    @Test
    fun disabledAndSkipAndFailedAllReturnSuccess() = runBlocking {
        every { schedule.enabled() } returns false
        assertSuccess()

        every { schedule.enabled() } returns true
        playbackState.value = PlaybackState(isPlaying = true)
        assertSuccess()
        playbackState.value = PlaybackState(isBuffering = true)
        assertSuccess()
        playbackState.value = PlaybackState()
        syncStatus.value = SyncStatus(isRunning = true)
        assertSuccess()
        // Playing, buffering, and library sync are quiet-window skips: no zip, no backoff.
        coVerify(exactly = 0) { archive.runAutomatic() }

        syncStatus.value = SyncStatus(isRunning = false)
        listOf(
            AutomaticBackupResult.Failed,
            AutomaticBackupResult.Skipped,
            AutomaticBackupResult.Ok,
        ).forEach { outcome ->
            coEvery { archive.runAutomatic() } returns outcome
            assertSuccess()
        }
        coVerify(exactly = 3) { archive.runAutomatic() }
    }

    private suspend fun assertSuccess() {
        val result = BackupScheduleWorker(
            context = context,
            params = params,
            schedule = schedule,
            archive = archive,
            playback = playback,
            metadataSync = metadataSync,
        ).doWork()
        assertTrue("expected success, got $result", result is ListenableWorker.Result.Success)
    }
}
