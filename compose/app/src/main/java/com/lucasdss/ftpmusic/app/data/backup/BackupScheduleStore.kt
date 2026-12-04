package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Schedule and folder grant. Kept out of [SecureStorage] so a restore does not
 * rewrite this device's job, and out of the zip because the URI is local.
 */
@Singleton
class BackupScheduleStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(): Boolean = prefs.getBoolean(KEY_ENABLED, false)

    fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, value).commit()
    }

    fun retentionDays(): Int =
        BackupRetention.clampDays(prefs.getInt(KEY_DAYS, BackupRetention.DEFAULT_DAYS))

    fun setRetentionDays(days: Int) {
        prefs.edit().putInt(KEY_DAYS, BackupRetention.clampDays(days)).commit()
    }

    fun treeUri(): Uri? = prefs.getString(KEY_TREE, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }

    fun folderLabel(): String? = prefs.getString(KEY_LABEL, null)?.takeIf { treeUri() != null }

    fun setFolder(uri: Uri, label: String) {
        prefs.edit()
            .putString(KEY_TREE, uri.toString())
            .putString(KEY_LABEL, label)
            .putBoolean(KEY_FOLDER_FAILED, false)
            .commit()
    }

    fun clearFolder() {
        prefs.edit()
            .remove(KEY_TREE)
            .remove(KEY_LABEL)
            .putBoolean(KEY_FOLDER_FAILED, false)
            .commit()
    }

    fun lastSuccessAt(): Long = prefs.getLong(KEY_LAST, 0L)

    fun setLastSuccessAt(epochMs: Long) {
        prefs.edit().putLong(KEY_LAST, epochMs).commit()
    }

    fun folderCopyFailed(): Boolean = prefs.getBoolean(KEY_FOLDER_FAILED, false)

    fun setFolderCopyFailed(failed: Boolean) {
        prefs.edit().putBoolean(KEY_FOLDER_FAILED, failed).commit()
    }

    companion object {
        const val PREFS = "ftpmusic_backup_schedule"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_DAYS = "retention_days"
        private const val KEY_TREE = "tree_uri"
        private const val KEY_LABEL = "folder_label"
        private const val KEY_LAST = "last_success_at"
        private const val KEY_FOLDER_FAILED = "folder_copy_failed"
    }
}
