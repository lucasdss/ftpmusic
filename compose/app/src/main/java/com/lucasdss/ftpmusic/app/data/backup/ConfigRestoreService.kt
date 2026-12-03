package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.cover.CollectionCoverStore
import com.lucasdss.ftpmusic.app.data.db.AppDatabase
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.ServerConfigStore
import com.lucasdss.ftpmusic.app.playback.CastPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

sealed class BackupRestoreResult {
    /** Prefs/DB applied; process will restart. */
    data object Restarting : BackupRestoreResult()

    data class Failed(val message: String) : BackupRestoreResult()
}

@Singleton
class ConfigRestoreService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storage: SecureStorage,
    private val castPreferences: CastPreferences,
    private val db: AppDatabase,
    private val trackDao: TrackDao,
    private val pendingStore: BackupPendingStore,
    private val downloadManager: DownloadManager,
    private val authHelper: SubsonicAuthHelper,
    private val serverConfigStore: ServerConfigStore,
) {
    /**
     * Validate + apply backup from SAF URI. On success replaces the DB, queues
     * download heal, and restarts the process.
     */
    suspend fun restoreFromUri(
        uri: Uri,
        passphrase: String?,
    ): BackupRestoreResult = withContext(Dispatchers.IO) {
        val staging = File(context.cacheDir, "ftpmusic-restore-${System.currentTimeMillis()}")
        try {
            if (!staging.mkdirs()) {
                return@withContext BackupRestoreResult.Failed("Could not create staging dir")
            }
            val extracted = extractZip(uri, staging)
                ?: return@withContext BackupRestoreResult.Failed("Could not read backup zip")

            val manifestFile = File(extracted, ConfigBackupService.ENTRY_MANIFEST)
            if (!manifestFile.isFile) {
                return@withContext BackupRestoreResult.Failed("Missing manifest.json")
            }
            val manifest = try {
                BackupManifest.fromJson(manifestFile.readText(Charsets.UTF_8))
            } catch (e: Exception) {
                return@withContext BackupRestoreResult.Failed("Invalid manifest: ${e.message}")
            }
            when (val v = validateManifestForRestore(manifest, AppDatabase.VERSION)) {
                is BackupValidation.Failed -> return@withContext BackupRestoreResult.Failed(v.reason)
                is BackupValidation.Ok -> Unit
            }

            val prefsFile = File(extracted, ConfigBackupService.ENTRY_PREFS)
            if (!prefsFile.isFile) {
                return@withContext BackupRestoreResult.Failed("Missing prefs.json")
            }
            val prefsJson = JSONObject(prefsFile.readText(Charsets.UTF_8))

            val secretsFile = File(extracted, ConfigBackupService.ENTRY_SECRETS)
            val secretsJson = when {
                !manifest.includeSecrets -> null
                !secretsFile.isFile -> {
                    return@withContext BackupRestoreResult.Failed("Backup claims secrets but secrets.enc missing")
                }
                passphrase.isNullOrEmpty() -> {
                    return@withContext BackupRestoreResult.Failed("Passphrase required to restore secrets")
                }
                else -> {
                    try {
                        val plain = BackupPassphraseCrypto.decrypt(
                            secretsFile.readText(Charsets.UTF_8),
                            passphrase,
                        )
                        JSONObject(plain)
                    } catch (e: Exception) {
                        return@withContext BackupRestoreResult.Failed("Wrong passphrase or corrupt secrets")
                    }
                }
            }

            val dbFile = File(extracted, ConfigBackupService.ENTRY_DB)
            if (!dbFile.isFile) {
                return@withContext BackupRestoreResult.Failed("Missing ftpmusic.db")
            }

            applyPrefs(prefsJson)
            if (secretsJson != null) {
                applySecrets(secretsJson)
            }
            // Republish server config from whatever we just wrote.
            serverConfigStore.initialize(force = true)

            restoreCovers(File(extracted, "collection_covers"))

            // Persist heal IDs before DB swap / restart.
            pendingStore.setPendingDownloadIds(manifest.downloadedTrackIds)

            replaceDatabase(dbFile)

            restartProcess()
            BackupRestoreResult.Restarting
        } catch (e: Exception) {
            Log.w(TAG, "restore failed: ${e.message}", e)
            BackupRestoreResult.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            staging.deleteRecursively()
        }
    }

    /**
     * Call after [com.lucasdss.ftpmusic.app.data.cache.CacheService.initialize]
     * so download intent wins over clearCacheState.
     */
    suspend fun healPendingDownloadsAfterInit() {
        val ids = pendingStore.consumePendingDownloadIds()
        if (ids.isEmpty()) return
        Log.i(TAG, "heal downloads count=${ids.size}")
        for (id in ids) {
            try {
                trackDao.markDownloadIntent(id)
            } catch (e: Exception) {
                Log.w(TAG, "markDownloadIntent $id failed: ${e.message}")
            }
        }
        val config = serverConfigStore.initialize(force = false)
        if (!config.isConfigured || config.password.isBlank()) {
            Log.i(TAG, "heal: server not configured — flags kept, enqueue deferred")
            return
        }
        val base = config.url.trimEnd('/')
        for (id in ids) {
            try {
                val url = authHelper.buildStreamUrl(base, id, config.username, config.password)
                downloadManager.enqueue(id, url, priority = 1, isDownload = true)
            } catch (e: Exception) {
                Log.w(TAG, "enqueue $id failed: ${e.message}")
            }
        }
    }

    private fun applyPrefs(json: JSONObject) {
        val map = mutableMapOf<String, String>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key in BackupKeys.SECRET_KEYS) continue
            val value = json.optString(key, "")
            when (key) {
                BackupKeys.CAST_FROM_PHONE ->
                    castPreferences.castFromPhone = value.toBooleanStrictOrNull() ?: false
                BackupKeys.CAST_USE_HTTP ->
                    castPreferences.useHttpForCast = value.toBooleanStrictOrNull() ?: true
                else -> if (key in BackupKeys.PREF_KEYS) map[key] = value
            }
        }
        if (map.isNotEmpty()) storage.putAll(map)
    }

    private fun applySecrets(json: JSONObject) {
        val map = mutableMapOf<String, String>()
        for (key in BackupKeys.SECRET_KEYS) {
            if (!json.has(key)) continue
            map[key] = json.getString(key)
        }
        if (map.isNotEmpty()) storage.putAll(map)
        val url = storage.get(SecureStorage.KEY_URL).orEmpty()
        val user = storage.get(SecureStorage.KEY_USERNAME).orEmpty()
        val pass = storage.get(SecureStorage.KEY_PASSWORD).orEmpty()
        if (url.isNotBlank() && user.isNotBlank()) {
            serverConfigStore.set(url, user, pass)
        }
    }

    private fun restoreCovers(fromDir: File) {
        if (!fromDir.isDirectory) return
        val destRoot = File(context.filesDir, CollectionCoverStore.DIR)
        destRoot.mkdirs()
        fromDir.walkTopDown().filter { it.isFile }.forEach { file ->
            val rel = file.relativeTo(fromDir).path
            val dest = File(destRoot, rel)
            dest.parentFile?.mkdirs()
            file.copyTo(dest, overwrite = true)
        }
    }

    private fun replaceDatabase(sourceDb: File) {
        try {
            db.close()
        } catch (e: Exception) {
            Log.w(TAG, "db.close: ${e.message}")
        }
        val target = context.getDatabasePath(ConfigBackupService.DB_NAME)
        target.parentFile?.mkdirs()
        // Drop WAL/SHM so Room opens a clean main file.
        File(target.path + "-wal").delete()
        File(target.path + "-shm").delete()
        File(target.path + "-journal").delete()
        sourceDb.copyTo(target, overwrite = true)
    }

    private fun extractZip(uri: Uri, staging: File): File? {
        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(BufferedInputStream(raw)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name.trimStart('/')
                    if (name.contains("..")) {
                        zip.closeEntry()
                        entry = zip.nextEntry
                        continue
                    }
                    val outFile = File(staging, name)
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { out -> zip.copyTo(out) }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            return staging
        }
        return null
    }

    private fun restartProcess() {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return
        launch.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP,
        )
        context.startActivity(launch)
        Runtime.getRuntime().exit(0)
    }

    companion object {
        private const val TAG = "ftpmusic-backup"
    }
}
