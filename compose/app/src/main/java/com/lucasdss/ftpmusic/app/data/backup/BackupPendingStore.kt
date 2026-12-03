package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONArray

/**
 * Plain prefs surviving process restart after a DB swap restore.
 * Holds download-intent IDs so heal can run after [com.lucasdss.ftpmusic.app.data.cache.CacheService.initialize].
 */
@Singleton
class BackupPendingStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun setPendingDownloadIds(ids: List<String>) {
        val arr = JSONArray()
        ids.forEach { arr.put(it) }
        prefs.edit()
            .putString(KEY_DOWNLOAD_IDS, arr.toString())
            .putBoolean(KEY_PENDING, true)
            .commit()
    }

    fun hasPendingHeal(): Boolean = prefs.getBoolean(KEY_PENDING, false)

    /** Clears pending heal without consuming IDs (rollback after failed restore apply). */
    fun clearPending() {
        prefs.edit()
            .remove(KEY_DOWNLOAD_IDS)
            .putBoolean(KEY_PENDING, false)
            .commit()
    }

    /**
     * Returns pending download IDs without clearing.
     * Heal should mark/enqueue first, then [clearPending], so process death mid-heal can retry.
     */
    fun peekPendingDownloadIds(): List<String> {
        if (!prefs.getBoolean(KEY_PENDING, false)) return emptyList()
        return parseIds(prefs.getString(KEY_DOWNLOAD_IDS, null))
    }

    /** Returns and clears pending download IDs. Prefer [peekPendingDownloadIds] + [clearPending] for heal. */
    fun consumePendingDownloadIds(): List<String> {
        val ids = peekPendingDownloadIds()
        if (prefs.getBoolean(KEY_PENDING, false) || prefs.contains(KEY_DOWNLOAD_IDS)) {
            clearPending()
        }
        return ids
    }

    private fun parseIds(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val id = arr.optString(i).trim()
                    if (id.isNotEmpty()) add(id)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        const val PREFS = "ftpmusic_backup"
        private const val KEY_DOWNLOAD_IDS = "pending_download_ids"
        private const val KEY_PENDING = "pending_heal"
    }
}
