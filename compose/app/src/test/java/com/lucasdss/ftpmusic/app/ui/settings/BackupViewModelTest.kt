package com.lucasdss.ftpmusic.app.ui.settings

import android.net.Uri
import com.lucasdss.ftpmusic.app.data.backup.BackupArchive
import com.lucasdss.ftpmusic.app.data.backup.BackupExportResult
import com.lucasdss.ftpmusic.app.data.backup.BackupFolderCopy
import com.lucasdss.ftpmusic.app.data.backup.BackupRestoreResult
import com.lucasdss.ftpmusic.app.data.backup.BackupScheduleStore
import com.lucasdss.ftpmusic.app.data.backup.BackupScheduler
import com.lucasdss.ftpmusic.app.data.backup.ConfigBackupService
import com.lucasdss.ftpmusic.app.data.backup.ConfigRestoreService
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BackupViewModelTest {
    private val backupService: ConfigBackupService = mockk()
    private val restoreService: ConfigRestoreService = mockk()
    private val schedule: BackupScheduleStore = mockk(relaxed = true)
    private val scheduler: BackupScheduler = mockk(relaxed = true)
    private val archive: BackupArchive = mockk(relaxed = true)
    private val folder: BackupFolderCopy = mockk(relaxed = true)
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var viewModel: BackupViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        every { backupService.suggestedFileName() } returns "ftpmusic-backup-20260101.zip"
        every { archive.epochs() } returns emptyList()
        viewModel = BackupViewModel(
            backupService,
            restoreService,
            schedule,
            scheduler,
            archive,
            folder,
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `export with secrets requires matching passphrase`() = runTest(testDispatcher) {
        viewModel.setIncludeSecrets(true)
        viewModel.setExportPassphrase("one")
        viewModel.setExportPassphraseConfirm("two")
        viewModel.exportTo(mockk())
        advanceUntilIdle()
        coVerify(exactly = 0) { backupService.exportToUri(any(), any(), any()) }
        assertFalse(viewModel.state.value.busy)
        assertEquals(null, viewModel.state.value.statusMessage)
    }

    @Test
    fun `export refuses empty passphrase when secrets included`() = runTest(testDispatcher) {
        viewModel.setIncludeSecrets(true)
        viewModel.exportTo(mockk())
        advanceUntilIdle()
        coVerify(exactly = 0) { backupService.exportToUri(any(), any(), any()) }
    }

    @Test
    fun `busy export ignores second tap`() = runTest(testDispatcher) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { backupService.exportToUri(any(), any(), any()) } coAnswers {
            gate.await()
            BackupExportResult.Ok(0)
        }
        val uri = mockk<Uri>()
        viewModel.exportTo(uri)
        advanceUntilIdle()
        assertTrue(viewModel.state.value.busy)
        viewModel.exportTo(uri)
        gate.complete(Unit)
        advanceUntilIdle()
        coVerify(exactly = 1) { backupService.exportToUri(uri, false, null) }
        assertFalse(viewModel.state.value.busy)
        assertTrue(viewModel.state.value.statusMessage!!.contains("Backup saved"))
    }

    @Test
    fun `restore success leaves restarting status`() = runTest(testDispatcher) {
        coEvery { restoreService.restoreFromUri(any(), any()) } returns BackupRestoreResult.Restarting
        viewModel.setRestorePassphrase("secret")
        viewModel.restoreFrom(mockk())
        advanceUntilIdle()
        assertEquals("Restarting…", viewModel.state.value.statusMessage)
        coVerify { restoreService.restoreFromUri(any(), "secret") }
    }

    @Test
    fun `restore failure clears busy and surfaces message`() = runTest(testDispatcher) {
        coEvery { restoreService.restoreFromUri(any(), any()) } returns
            BackupRestoreResult.Failed("Wrong passphrase")
        viewModel.restoreFrom(mockk())
        advanceUntilIdle()
        assertFalse(viewModel.state.value.busy)
        assertEquals("Wrong passphrase", viewModel.state.value.statusMessage)
    }
}
