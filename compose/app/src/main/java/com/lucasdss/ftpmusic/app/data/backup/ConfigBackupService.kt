package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
import android.net.Uri
import com.lucasdss.ftpmusic.app.BuildConfig
import com.lucasdss.ftpmusic.app.data.cover.CollectionCoverStore
import com.lucasdss.ftpmusic.app.data.db.AppDatabase
import com.lucasdss.ftpmusic.app.data.security.SecretRead
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.playback.CastPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

sealed class BackupExportResult {
    data class Ok(val downloadedCount: Int) : BackupExportResult()

    data object Busy : BackupExportResult()

    data class Failed(val message: String) : BackupExportResult()
}

@Singleton
class ConfigBackupService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storage: SecureStorage,
    private val castPreferences: CastPreferences,
    private val db: AppDatabase,
    private val flight: BackupFlight = BackupFlight(),
) {
    fun suggestedFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return "ftpmusic-backup-$stamp.zip"
    }

    suspend fun exportToUri(
        uri: Uri,
        includeSecrets: Boolean,
        passphrase: String?,
    ): BackupExportResult = export(includeSecrets, passphrase) {
        context.contentResolver.openOutputStream(uri)
    }

    suspend fun exportToFile(
        dest: File,
        includeSecrets: Boolean,
        passphrase: String?,
    ): BackupExportResult = export(includeSecrets, passphrase) {
        dest.parentFile?.mkdirs()
        FileOutputStream(dest)
    }

    private suspend fun export(
        includeSecrets: Boolean,
        passphrase: String?,
        open: () -> OutputStream?,
    ): BackupExportResult = withContext(Dispatchers.IO) {
        if (includeSecrets && passphrase.isNullOrEmpty()) {
            return@withContext BackupExportResult.Failed("Passphrase required when including secrets")
        }
        flight.tryWithLock {
            writeExport(includeSecrets, passphrase, open)
        } ?: BackupExportResult.Busy
    }

    private fun writeExport(
        includeSecrets: Boolean,
        passphrase: String?,
        open: () -> OutputStream?,
    ): BackupExportResult {
        var dbCopy: File? = null
        try {
            val prefsJson = buildPrefsJson()
            val secretsBlob = if (includeSecrets) {
                val secrets = buildSecretsJson()
                BackupPassphraseCrypto.encrypt(secrets.toString(), passphrase!!)
            } else {
                null
            }
            dbCopy = snapshotDatabase()
            val downloadIds = readDownloadedTrackIdsFromCopy(dbCopy)
                ?: throw IllegalStateException(MSG_SNAPSHOT)
            val roomDbVersion = readUserVersionFromCopy(dbCopy)
                ?: throw IllegalStateException(MSG_SNAPSHOT)
            val manifest = BackupManifest(
                schemaVersion = BackupManifest.CURRENT_SCHEMA,
                appVersion = BuildConfig.VERSION_NAME,
                roomDbVersion = roomDbVersion,
                createdAt = System.currentTimeMillis(),
                includeSecrets = includeSecrets,
                downloadedTrackIds = downloadIds,
            )
            val coverFiles = coverFiles()
            val uncompressed = dbCopy.length() +
                coverFiles.sumOf { it.length() } +
                manifest.toJson().toString().length +
                prefsJson.toString().length +
                (secretsBlob?.length ?: 0)
            if (uncompressed > BackupZipExtractor.MAX_TOTAL_UNCOMPRESSED_BYTES) {
                return BackupExportResult.Failed(MSG_TOO_LARGE)
            }
            val raw = open() ?: return BackupExportResult.Failed(MSG_OPEN)
            raw.use { stream ->
                ZipOutputStream(BufferedOutputStream(stream)).use { zip ->
                    putBytes(zip, ENTRY_MANIFEST, manifest.toJson().toString())
                    putBytes(zip, ENTRY_PREFS, prefsJson.toString())
                    val eqJson = buildEqualizerJson()
                    if (eqJson != null) {
                        putBytes(zip, BackupKeys.ENTRY_EQUALIZER, eqJson.toString())
                    }
                    if (secretsBlob != null) {
                        putBytes(zip, ENTRY_SECRETS, secretsBlob)
                    }
                    zip.putNextEntry(ZipEntry(ENTRY_DB))
                    FileInputStream(dbCopy).use { it.copyTo(zip) }
                    zip.closeEntry()
                    addCovers(zip, coverFiles)
                }
            }
            return BackupExportResult.Ok(downloadIds.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return BackupExportResult.Failed(failureMessage(e))
        } finally {
            dbCopy?.delete()
        }
    }

    private fun buildPrefsJson(): JSONObject {
        val json = JSONObject()
        for (key in BackupKeys.PREF_KEYS) {
            json.putStored(key, storage.read(key))
        }
        json.put(BackupKeys.CAST_FROM_PHONE, castPreferences.castFromPhone.toString())
        json.put(BackupKeys.CAST_USE_HTTP, castPreferences.useHttpForCast.toString())
        return json
    }

    /** Dump [BackupKeys.EQUALIZER_PREFS_NAME] SharedPreferences into JSON (all string/bool/float). */
    private fun buildEqualizerJson(): JSONObject? {
        val prefs = context.getSharedPreferences(
            BackupKeys.EQUALIZER_PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        val all = prefs.all
        if (all.isEmpty()) return null
        val json = JSONObject()
        for ((key, value) in all) {
            when (value) {
                null -> Unit
                is String -> json.put(key, value)
                is Boolean -> json.put(key, value)
                is Int -> json.put(key, value)
                is Long -> json.put(key, value)
                is Float -> json.put(key, value.toDouble())
                else -> json.put(key, value.toString())
            }
        }
        return json
    }

    private fun buildSecretsJson(): JSONObject {
        val json = JSONObject()
        for (key in BackupKeys.SECRET_KEYS) {
            json.putStored(key, storage.read(key))
        }
        return json
    }

    /**
     * Hold the Room connection in exclusive locking mode, checkpoint, and copy
     * the main file only when the checkpoint reports zero busy frames.
     * Checkpointing inside an explicit transaction does not run.
     */
    private fun snapshotDatabase(): File {
        val sqlite = db.openHelper.writableDatabase
        var exclusive = false
        try {
            sqlite.query("PRAGMA locking_mode = EXCLUSIVE").use { }
            exclusive = true
            sqlite.query("PRAGMA user_version").use { }
            sqlite.query("PRAGMA wal_checkpoint(FULL)").use { cursor ->
                if (!cursor.moveToFirst() || cursor.getInt(0) != 0) {
                    throw IllegalStateException(MSG_SNAPSHOT)
                }
            }
            val src = context.getDatabasePath(DB_NAME)
            if (!src.isFile || src.length() == 0L) {
                throw IllegalStateException(MSG_SNAPSHOT)
            }
            val dest = File(context.cacheDir, "ftpmusic-backup-export-${System.currentTimeMillis()}.db")
            src.copyTo(dest, overwrite = true)
            return dest
        } finally {
            if (exclusive) {
                try {
                    sqlite.query("PRAGMA locking_mode = NORMAL").use { }
                } catch (_: Exception) {
                }
            }
        }
    }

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

    /** Prefer the snapshot's PRAGMA user_version so export cannot drift from Room. */
    private fun readUserVersionFromCopy(dbFile: File): Int? {
        return try {
            android.database.sqlite.SQLiteDatabase.openDatabase(
                dbFile.path,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
            ).use { sqlite ->
                val version = sqlite.version
                if (version < 1) null else version
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun coverFiles(): List<File> {
        val root = File(context.filesDir, CollectionCoverStore.DIR)
        if (!root.isDirectory) return emptyList()
        return root.walkTopDown()
            .filter { it.isFile && !it.name.endsWith(".tmp") }
            .toList()
    }

    private fun addCovers(zip: ZipOutputStream, files: List<File>) {
        val root = File(context.filesDir, CollectionCoverStore.DIR)
        for (file in files) {
            val rel = file.relativeTo(root).path.replace('\\', '/')
            zip.putNextEntry(ZipEntry("$ENTRY_COVERS_DIR$rel"))
            FileInputStream(file).use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }

    private fun putBytes(zip: ZipOutputStream, name: String, text: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(text.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun JSONObject.putStored(key: String, result: SecretRead) {
        when (result) {
            is SecretRead.Ok -> put(key, result.value)
            SecretRead.Missing -> Unit
            is SecretRead.Failed -> throw IllegalStateException(MSG_READ)
        }
    }

    private fun failureMessage(e: Exception): String {
        val msg = e.message
        return if (msg != null && msg in KNOWN_FAILURES) msg else MSG_EXPORT
    }

    companion object {
        const val DB_NAME = "ftpmusic.db"
        const val ENTRY_MANIFEST = "manifest.json"
        const val ENTRY_PREFS = "prefs.json"
        const val ENTRY_SECRETS = "secrets.enc"
        const val ENTRY_DB = "ftpmusic.db"
        const val ENTRY_COVERS_DIR = "collection_covers/"
        const val MIME_ZIP = "application/zip"

        const val MSG_SNAPSHOT = "Could not snapshot the library"
        const val MSG_TOO_LARGE = "Backup is too large to restore"
        const val MSG_OPEN = "Could not open destination"
        const val MSG_READ = "Could not read settings"
        const val MSG_EXPORT = "Could not export backup"
        const val MSG_BUSY = "Backup already running"

        private val KNOWN_FAILURES = setOf(
            MSG_SNAPSHOT,
            MSG_TOO_LARGE,
            MSG_OPEN,
            MSG_READ,
            "Passphrase required when including secrets",
        )
    }
}
