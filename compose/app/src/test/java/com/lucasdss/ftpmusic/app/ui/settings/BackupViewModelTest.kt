package com.lucasdss.ftpmusic.app.ui.settings

import android.net.Uri
import com.lucasdss.ftpmusic.app.data.backup.BackupArchive
import com.lucasdss.ftpmusic.app.data.backup.BackupExportResult
import com.lucasdss.ftpmusic.app.data.backup.BackupFolderCopy
import com.lucasdss.ftpmusic.app.data.backup.BackupRestoreResult
import com.lucasdss.ftpmusic.app.data.backup.BackupRetention
import com.lucasdss.ftpmusic.app.data.backup.BackupScheduleStore
import com.lucasdss.ftpmusic.app.data.backup.BackupScheduler
import com.lucasdss.ftpmusic.app.data.backup.ConfigBackupService
import com.lucasdss.ftpmusic.app.data.backup.ConfigRestoreService
import com.lucasdss.ftpmusic.app.data.backup.LocalBackupCopy
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
        every { archive.copies() } returns emptyList()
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
    fun `refresh loads local copies`() = runTest(testDispatcher) {
        val copies = listOf(LocalBackupCopy(20L, 100L), LocalBackupCopy(10L, 40L))
        every { archive.copies() } returns copies
        viewModel.refresh()
        assertEquals(copies, viewModel.state.value.localCopies)
    }

    @Test
    fun `missing local copy refreshes the list and toasts`() = runTest(testDispatcher) {
        val copies = listOf(LocalBackupCopy(3L, 9L))
        every { archive.copies() } returns copies
        val toasts = mutableListOf<String>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.toastEvents.collect { toasts.add(it) }
        }
        viewModel.reportMissingLocalCopy("gone")
        assertEquals(copies, viewModel.state.value.localCopies)
        assertEquals(listOf("gone"), toasts)
        job.cancel()
    }

    @Test
    fun `setRetentionDays clamps on the caller thread`() = runTest(testDispatcher) {
        viewModel.setRetentionDays(0)
        assertEquals(BackupRetention.MIN_DAYS, viewModel.state.value.retentionDays)
        viewModel.setRetentionDays(91)
        assertEquals(BackupRetention.MAX_DAYS, viewModel.state.value.retentionDays)
    }

    @Test
    fun `setRetentionDays reloads copies after prune`() = runTest(testDispatcher) {
        val after = listOf(LocalBackupCopy(20L, 8L))
        every { archive.pruneLocal(any(), any()) } answers {
            every { archive.copies() } returns after
        }
        viewModel.setRetentionDays(7)
        assertEquals(7, viewModel.state.value.retentionDays)
        verify(timeout = 2_000) { archive.pruneLocal(any(), any()) }
        val deadline = System.nanoTime() + 2_000_000_000L
        while (viewModel.state.value.localCopies != after && System.nanoTime() < deadline) {
            Thread.sleep(15)
        }
        assertEquals(after, viewModel.state.value.localCopies)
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
