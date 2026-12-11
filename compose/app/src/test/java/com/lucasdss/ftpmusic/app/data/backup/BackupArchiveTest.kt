package com.lucasdss.ftpmusic.app.data.backup

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import java.nio.file.Files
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
    fun `copies lists epoch files newest first with their lengths`() {
        val dir = archive.backupsDir()
        File(dir, "ftpmusic-backup-1000000000000.zip").writeBytes(ByteArray(4))
        File(dir, "ftpmusic-backup-1000000003000.zip").writeBytes(ByteArray(9))
        File(dir, "ftpmusic-backup-20261204-120000.zip").writeBytes(ByteArray(20))
        File(dir, "torn.partial").writeBytes(ByteArray(7))

        assertEquals(
            listOf(
                LocalBackupCopy(1_000_000_003_000L, 9L),
                LocalBackupCopy(1_000_000_000_000L, 4L),
            ),
            archive.copies(),
        )
    }

    @Test
    fun `copies skips directories partial names and non positive epochs`() {
        val dir = archive.backupsDir()
        File(dir, "ftpmusic-backup-1700000002000.zip").mkdirs()
        File(dir, "ftpmusic-backup-0000000000.zip").writeBytes(ByteArray(2))
        File(dir, "ftpmusic-backup-1700000003000.zip").writeBytes(ByteArray(0))

        assertEquals(null, archive.fileForEpoch(0L))
        assertEquals(null, archive.fileForEpoch(-1L))
        assertEquals(null, archive.fileForEpoch(1_700_000_002_000L))
        assertEquals(
            listOf(LocalBackupCopy(1_700_000_003_000L, 0L)),
            archive.copies(),
        )
    }

    @Test
    fun `copies orders epochs numerically when the digit lengths differ`() {
        val dir = archive.backupsDir()
        File(dir, "ftpmusic-backup-9999999999.zip").writeBytes(ByteArray(1))
        File(dir, "ftpmusic-backup-10000000000.zip").writeBytes(ByteArray(2))

        assertEquals(
            listOf(
                LocalBackupCopy(10_000_000_000L, 2L),
                LocalBackupCopy(9_999_999_999L, 1L),
            ),
            archive.copies(),
        )
    }

    @Test
    fun `copies omits a symlink that resolves outside the backup directory`() {
        val dir = archive.backupsDir()
        val real = File(dir, "ftpmusic-backup-1700000000000.zip")
        real.writeBytes(ByteArray(3))
        val outside = File(context.cacheDir, "escape-backup.zip")
        outside.writeBytes(ByteArray(8))
        val linkEpoch = 1_700_000_001_000L
        val link = File(dir, "ftpmusic-backup-$linkEpoch.zip")
        Files.createSymbolicLink(link.toPath(), outside.toPath())

        assertTrue(link.isFile)
        assertEquals(null, archive.fileForEpoch(linkEpoch))
        assertEquals(listOf(LocalBackupCopy(1_700_000_000_000L, 3L)), archive.copies())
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
