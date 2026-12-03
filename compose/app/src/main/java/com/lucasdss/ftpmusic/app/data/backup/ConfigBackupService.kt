package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
import android.net.Uri
import com.lucasdss.ftpmusic.app.BuildConfig
import com.lucasdss.ftpmusic.app.data.cover.CollectionCoverStore
import com.lucasdss.ftpmusic.app.data.db.AppDatabase
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.playback.CastPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

sealed class BackupExportResult {
    data class Ok(val downloadedCount: Int) : BackupExportResult()

    data class Failed(val message: String) : BackupExportResult()
}

@Singleton
class ConfigBackupService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storage: SecureStorage,
    private val castPreferences: CastPreferences,
    private val db: AppDatabase,
    private val trackDao: TrackDao,
) {
    fun suggestedFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        return "ftpmusic-backup-$stamp.zip"
    }

    suspend fun exportToUri(
        uri: Uri,
        includeSecrets: Boolean,
        passphrase: String?,
    ): BackupExportResult = withContext(Dispatchers.IO) {
        if (includeSecrets && passphrase.isNullOrEmpty()) {
            return@withContext BackupExportResult.Failed("Passphrase required when including secrets")
        }
        try {
            val prefsJson = buildPrefsJson()
            val secretsBlob = if (includeSecrets) {
                val secrets = buildSecretsJson()
                BackupPassphraseCrypto.encrypt(secrets.toString(), passphrase!!)
            } else {
                null
            }
            // Checkpoint/copy first, then read download IDs from the same snapshot
            // so manifest intent matches the exported DB.
            val dbCopy = checkpointAndCopyDb()
            try {
                val downloadIds = readDownloadedTrackIdsFromCopy(dbCopy)
                    ?: trackDao.getDownloadedTrackIds()
                val manifest = BackupManifest(
                    schemaVersion = BackupManifest.CURRENT_SCHEMA,
                    appVersion = BuildConfig.VERSION_NAME,
                    roomDbVersion = AppDatabase.VERSION,
                    createdAt = System.currentTimeMillis(),
                    includeSecrets = includeSecrets,
                    downloadedTrackIds = downloadIds,
                )
                context.contentResolver.openOutputStream(uri)?.use { raw ->
                    ZipOutputStream(BufferedOutputStream(raw)).use { zip ->
                        zip.putNextEntry(ZipEntry(ENTRY_MANIFEST))
                        zip.write(manifest.toJson().toString().toByteArray(Charsets.UTF_8))
                        zip.closeEntry()

                        zip.putNextEntry(ZipEntry(ENTRY_PREFS))
                        zip.write(prefsJson.toString().toByteArray(Charsets.UTF_8))
                        zip.closeEntry()

                        if (secretsBlob != null) {
                            zip.putNextEntry(ZipEntry(ENTRY_SECRETS))
                            zip.write(secretsBlob.toByteArray(Charsets.UTF_8))
                            zip.closeEntry()
                        }

                        zip.putNextEntry(ZipEntry(ENTRY_DB))
                        FileInputStream(dbCopy).use { it.copyTo(zip) }
                        zip.closeEntry()

                        addCovers(zip)
                    }
                } ?: return@withContext BackupExportResult.Failed("Could not open destination")
                BackupExportResult.Ok(downloadIds.size)
            } finally {
                dbCopy.delete()
            }
        } catch (e: Exception) {
            BackupExportResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun buildPrefsJson(): JSONObject {
        val json = JSONObject()
        for (key in BackupKeys.PREF_KEYS) {
            val value = storage.get(key) ?: continue
            json.put(key, value)
        }
        json.put(BackupKeys.CAST_FROM_PHONE, castPreferences.castFromPhone.toString())
        json.put(BackupKeys.CAST_USE_HTTP, castPreferences.useHttpForCast.toString())
        return json
    }

    private fun buildSecretsJson(): JSONObject {
        val json = JSONObject()
        for (key in BackupKeys.SECRET_KEYS) {
            val value = storage.get(key) ?: continue
            json.put(key, value)
        }
        return json
    }

    private fun checkpointAndCopyDb(): File {
        try {
            db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { /* drain */ }
        } catch (_: Exception) {
            // Best-effort; still copy the main file.
        }
        val src = context.getDatabasePath(DB_NAME)
        val dest = File(context.cacheDir, "ftpmusic-backup-export-${System.currentTimeMillis()}.db")
        src.copyTo(dest, overwrite = true)
        return dest
    }

    /**
     * Read download IDs from the checkpointed copy so manifest matches zip DB.
     * @return null when the copy cannot be queried (caller may fall back to live DAO).
     */
    private fun readDownloadedTrackIdsFromCopy(dbFile: File): List<String>? {
        return try {
            android.database.sqlite.SQLiteDatabase.openDatabase(
                dbFile.path,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
            ).use { sqlite ->
                sqlite.rawQuery(
                    "SELECT id FROM tracks WHERE is_downloaded = 1",
                    null,
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            val id = cursor.getString(0)?.trim().orEmpty()
                            if (id.isNotEmpty()) add(id)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun addCovers(zip: ZipOutputStream) {
        val root = File(context.filesDir, CollectionCoverStore.DIR)
        if (!root.isDirectory) return
        root.walkTopDown().filter { it.isFile }.forEach { file ->
            val rel = file.relativeTo(root).path.replace('\\', '/')
            zip.putNextEntry(ZipEntry("$ENTRY_COVERS_DIR$rel"))
            FileInputStream(file).use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }

    companion object {
        const val DB_NAME = "ftpmusic.db"
        const val ENTRY_MANIFEST = "manifest.json"
        const val ENTRY_PREFS = "prefs.json"
        const val ENTRY_SECRETS = "secrets.enc"
        const val ENTRY_DB = "ftpmusic.db"
        const val ENTRY_COVERS_DIR = "collection_covers/"
        const val MIME_ZIP = "application/zip"
    }
}
