package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

sealed class AutomaticBackupResult {
    data object Ok : AutomaticBackupResult()

    data object Skipped : AutomaticBackupResult()

    data object Failed : AutomaticBackupResult()
}

/** One automatic zip under `filesDir/backups`. Secrets are never in these files. */
data class LocalBackupCopy(
    val epoch: Long,
    val bytes: Long,
)

@Singleton
class BackupArchive @Inject constructor(
    @ApplicationContext private val context: Context,
    private val backupService: ConfigBackupService,
    private val schedule: BackupScheduleStore,
    private val folder: BackupFolderCopy,
) {
    fun backupsDir(): File = File(context.filesDir, DIR).apply { mkdirs() }

    fun epochs(): List<Long> =
        backupsDir().list()?.mapNotNull { BackupRetention.epochOf(it) }?.sortedDescending().orEmpty()

    fun copies(): List<LocalBackupCopy> =
        epochs().mapNotNull { epoch ->
            fileForEpoch(epoch)?.let { LocalBackupCopy(epoch, it.length()) }
        }

    fun fileForEpoch(epoch: Long): File? {
        if (epoch <= 0L) return null
        val dir = backupsDir()
        val file = File(dir, fileName(epoch))
        if (!file.isFile) return null
        val parent = file.canonicalFile.parentFile ?: return null
        if (parent != dir.canonicalFile) return null
        return file
    }

    suspend fun runAutomatic(): AutomaticBackupResult {
        val dir = backupsDir()
        dir.listFiles()?.filter { it.name.endsWith(".partial") }?.forEach { it.delete() }
        val epoch = System.currentTimeMillis()
        val partial = File(dir, "ftpmusic-backup-$epoch.partial")
        val final = File(dir, fileName(epoch))
        try {
            return when (val result = backupService.exportToFile(partial, includeSecrets = false, passphrase = null)) {
                is BackupExportResult.Ok -> {
                    if (!partial.renameTo(final)) {
                        partial.delete()
                        AutomaticBackupResult.Failed
                    } else {
                        pruneLocal(protectEpoch = epoch)
                        schedule.setLastSuccessAt(epoch)
                        copyFolder(final, epoch)
                        AutomaticBackupResult.Ok
                    }
                }
                BackupExportResult.Busy -> {
                    partial.delete()
                    AutomaticBackupResult.Skipped
                }
                is BackupExportResult.Failed -> {
                    partial.delete()
                    AutomaticBackupResult.Failed
                }
            }
        } catch (e: CancellationException) {
            partial.delete()
            throw e
        }
    }

    fun pruneLocal(nowMs: Long = System.currentTimeMillis(), protectEpoch: Long? = null) {
        val dir = backupsDir()
        val names = dir.list()?.toList().orEmpty()
        val drop = BackupRetention.namesToDelete(
            names = names,
            nowMs = nowMs,
            days = schedule.retentionDays(),
            protectEpoch = protectEpoch,
        ).toSet()
        dir.listFiles()?.forEach { file ->
            if (file.name in drop) file.delete()
        }
    }

    private suspend fun copyFolder(file: File, epoch: Long) {
        val tree = schedule.treeUri()
        if (tree == null) {
            schedule.setFolderCopyFailed(false)
            return
        }
        val copied = try {
            folder.copyZip(tree, file, file.name)
        } catch (e: TimeoutCancellationException) {
            false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        schedule.setFolderCopyFailed(!copied)
        if (!copied) return
        try {
            folder.prune(tree, schedule.retentionDays(), epoch)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun fileName(epoch: Long) = "ftpmusic-backup-$epoch.zip"

    companion object {
        const val DIR = "backups"

        fun uriFor(file: File): Uri = Uri.fromFile(file)
    }
}
