package com.lucasdss.ftpmusic.app.data.backup

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackupArchiveTest {
    private lateinit var context: Application
    private val backup: ConfigBackupService = mockk()
    private val folder: BackupFolderCopy = mockk(relaxed = true)
    private lateinit var schedule: BackupScheduleStore
    private lateinit var archive: BackupArchive

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        schedule = BackupScheduleStore(context)
        schedule.setRetentionDays(14)
        archive = BackupArchive(context, backup, schedule, folder)
        archive.backupsDir().listFiles()?.forEach { it.delete() }
    }

    @Test
    fun `failed export removes the partial and keeps the previous zip`() = runBlocking {
        val previous = File(archive.backupsDir(), "ftpmusic-backup-1700000000000.zip")
        previous.writeText("good")
        val partial = File(archive.backupsDir(), "leftover.partial")
        partial.writeText("torn")
        coEvery { backup.exportToFile(any(), false, null) } returns BackupExportResult.Failed("nope")

        val result = archive.runAutomatic()

        assertEquals(AutomaticBackupResult.Failed, result)
        assertTrue(previous.readText() == "good")
        assertFalse(partial.exists())
        assertTrue(archive.backupsDir().list()?.none { it.endsWith(".partial") } == true)
    }

    @Test
    fun `success renames and drops generations older than the window`() = runBlocking {
        schedule.setFolder(Uri.parse("content://com.example/tree/backups"), "Backups")
        val old = File(archive.backupsDir(), "ftpmusic-backup-1000000000000.zip")
        old.writeText("old")
        coEvery { backup.exportToFile(any(), false, null) } coAnswers {
            firstArg<File>().writeText("new")
            BackupExportResult.Ok(0)
        }
        coEvery { folder.copyZip(any(), any(), any()) } returns false

        val result = archive.runAutomatic()

        assertEquals(AutomaticBackupResult.Ok, result)
        assertFalse(old.exists())
        assertEquals(1, archive.epochs().size)
        assertTrue(schedule.folderCopyFailed())
        assertTrue(schedule.lastSuccessAt() > 0L)
    }

    @Test
    fun `prune keeps the newest file when every copy is past the window`() {
        val dir = archive.backupsDir()
        File(dir, "ftpmusic-backup-1000000000000.zip").writeText("a")
        File(dir, "ftpmusic-backup-1000000001000.zip").writeText("b")
        File(dir, "ftpmusic-backup-20261204.zip").writeText("manual")
        schedule.setRetentionDays(1)
        archive.pruneLocal(nowMs = 1000000001000 + 10L * BackupRetention.DAY_MS)
        assertFalse(File(dir, "ftpmusic-backup-1000000000000.zip").exists())
        assertTrue(File(dir, "ftpmusic-backup-1000000001000.zip").exists())
        assertTrue(File(dir, "ftpmusic-backup-20261204.zip").exists())
    }

    @Test
    fun `policy skips playback and library sync only`() {
        assertFalse(BackupRunPolicy.shouldSkip(false, false, false))
        assertTrue(BackupRunPolicy.shouldSkip(true, false, false))
        assertTrue(BackupRunPolicy.shouldSkip(false, true, false))
        assertTrue(BackupRunPolicy.shouldSkip(false, false, true))
    }

    @Test
    fun `file uri stays inside the backup directory`() {
        val epoch = 1700000000000L
        val file = File(archive.backupsDir(), "ftpmusic-backup-$epoch.zip")
        file.writeText("zip")
        val uri = archive.fileForEpoch(epoch)?.let { BackupArchive.uriFor(it) }
        assertEquals(Uri.fromFile(file), uri)
        assertEquals(null, archive.fileForEpoch(1L))
    }
}
