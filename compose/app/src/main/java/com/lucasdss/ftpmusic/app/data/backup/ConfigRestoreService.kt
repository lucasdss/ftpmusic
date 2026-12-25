package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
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
import java.io.File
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
    private val processRestarter: BackupProcessRestarter,
    private val flight: BackupFlight = BackupFlight(),
) {
    /**
     * Validate + apply backup from SAF URI. On success replaces the DB, queues
     * download heal, and restarts the process.
     *
     * Mutations run only after full validation (including secrets decrypt) and
     * after a restart intent can be resolved. Prefs/cast are snapshotted so
     * failures before DB swap can roll back.
     */
    suspend fun restoreFromUri(
        uri: Uri,
        passphrase: String?,
    ): BackupRestoreResult {
        return flight.tryWithLock { restoreLocked(uri, passphrase) }
            ?: BackupRestoreResult.Failed(ConfigBackupService.MSG_BUSY)
    }

    private suspend fun restoreLocked(
        uri: Uri,
        passphrase: String?,
    ): BackupRestoreResult = withContext(Dispatchers.IO) {
        val staging = File(context.cacheDir, "ftpmusic-restore-${System.currentTimeMillis()}")
        var snapshot: PrefsSnapshot? = null
        var pendingWritten = false
        var dbReplaced = false
        try {
            if (!staging.mkdirs()) {
                return@withContext BackupRestoreResult.Failed("Could not create staging dir")
            }

            val extracted = when (
                val extractedResult = context.contentResolver.openInputStream(uri)?.use { raw ->
                    BackupZipExtractor.extract(raw, staging)
                }
            ) {
                null -> return@withContext BackupRestoreResult.Failed("Could not read backup zip")
                is BackupZipExtractor.Result.Failed ->
                    return@withContext BackupRestoreResult.Failed(extractedResult.message)
                is BackupZipExtractor.Result.Ok -> extractedResult.root
            }

            val ready = when (val prepared = prepareRestorePayload(extracted, passphrase)) {
                is PrepareResult.Failed ->
                    return@withContext BackupRestoreResult.Failed(prepared.message)
                is PrepareResult.Ready -> prepared
            }

            // Resolve restart before any irreversible mutation.
            processRestarter.ensureCanRestart(context)?.let { err ->
                return@withContext BackupRestoreResult.Failed(err)
            }

            snapshot = snapshotPrefs()
            try {
                applyPrefs(ready.prefsJson)
                EqualizerPrefsBackup.apply(context, ready.equalizerJson)
                if (ready.secretsJson != null) {
                    applySecrets(ready.secretsJson)
                } else {
                    clearSecretKeys()
                }
                serverConfigStore.initialize(force = true)

                restoreCovers(File(extracted, "collection_covers"))

                if (ready.manifest.downloadedTrackIds.isNotEmpty()) {
                    pendingStore.setPendingDownloadIds(ready.manifest.downloadedTrackIds)
                    pendingWritten = true
                }

                replaceDatabase(ready.dbFile)
                dbReplaced = true

                // Exit does not unwind finally — drop staging before leaving this process.
                staging.deleteRecursively()

                val restartError = processRestarter.restart(context)
                if (restartError != null) {
                    // DB already swapped — never return to a live process with closed Room.
                    Log.e(TAG, "restart after DB swap failed: $restartError — forcing exit")
                    processRestarter.forceExitAfterDbSwap()
                    return@withContext BackupRestoreResult.Failed(restartError)
                }
                BackupRestoreResult.Restarting
            } catch (e: Exception) {
                Log.w(TAG, "restore apply failed: ${e.message}", e)
                if (dbReplaced) {
                    Log.e(TAG, "failure after DB swap — forcing exit: ${e.message}")
                    processRestarter.forceExitAfterDbSwap()
                } else {
                    snapshot?.let { restoreSnapshot(it) }
                    if (pendingWritten) {
                        pendingStore.clearPending()
                    }
                }
                BackupRestoreResult.Failed(e.message ?: e.javaClass.simpleName)
            }
        } catch (e: Exception) {
            Log.w(TAG, "restore failed: ${e.message}", e)
            if (dbReplaced) {
                processRestarter.forceExitAfterDbSwap()
            } else {
                snapshot?.let { restoreSnapshot(it) }
            }
            BackupRestoreResult.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            if (!dbReplaced) {
                staging.deleteRecursively()
            }
        }
    }

    /**
     * Call after [com.lucasdss.ftpmusic.app.data.cache.CacheService.initialize]
     * so download intent wins over clearCacheState.
     */
    suspend fun healPendingDownloadsAfterInit() {
        val ids = pendingStore.peekPendingDownloadIds()
        if (ids.isEmpty()) {
            // Stale pending flag with no IDs (e.g. empty restore list) — drop it.
            if (pendingStore.hasPendingHeal()) pendingStore.clearPending()
            return
        }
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
            // Keep pending so the next cold start can re-mark after clearCacheState.
            Log.i(TAG, "heal: server not configured — flags kept, pending retained")
            return
        }
        val base = config.url.trimEnd('/')
        val quality = com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.fromKey(
            storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY),
        )
        for (id in ids) {
            try {
                val url = authHelper.buildStreamUrl(
                    base,
                    id,
                    config.username,
                    config.password,
                    maxBitRate = quality.maxBitRate,
                )
                downloadManager.requestDownload(id, url, quality)
            } catch (e: Exception) {
                Log.w(TAG, "enqueue $id failed: ${e.message}")
            }
        }
        // Clear only after configured enqueue pass so crash mid-heal can retry.
        pendingStore.clearPending()
    }

    private sealed class PrepareResult {
        data class Ready(
            val manifest: BackupManifest,
            val prefsJson: JSONObject,
            val secretsJson: JSONObject?,
            val dbFile: File,
            val equalizerJson: JSONObject? = null,
        ) : PrepareResult()

        data class Failed(val message: String) : PrepareResult()
    }

    private fun prepareRestorePayload(
        extracted: File,
        passphrase: String?,
    ): PrepareResult {
        val manifestFile = File(extracted, ConfigBackupService.ENTRY_MANIFEST)
        if (!manifestFile.isFile) {
            return PrepareResult.Failed("Missing manifest.json")
        }
        val manifest = try {
            BackupManifest.fromJson(manifestFile.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            return PrepareResult.Failed("Invalid manifest: ${e.message}")
        }
        when (val v = validateManifestForRestore(manifest, AppDatabase.VERSION)) {
            is BackupValidation.Failed -> return PrepareResult.Failed(v.reason)
            is BackupValidation.Ok -> Unit
        }

        val prefsFile = File(extracted, ConfigBackupService.ENTRY_PREFS)
        if (!prefsFile.isFile) {
            return PrepareResult.Failed("Missing prefs.json")
        }
        val prefsJson = try {
            JSONObject(prefsFile.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            return PrepareResult.Failed("Invalid prefs.json: ${e.message}")
        }

        val secretsFile = File(extracted, ConfigBackupService.ENTRY_SECRETS)
        val secretsJson = when {
            !manifest.includeSecrets -> null
            !secretsFile.isFile -> {
                return PrepareResult.Failed("Backup claims secrets but secrets.enc missing")
            }
            passphrase.isNullOrEmpty() -> {
                return PrepareResult.Failed("Passphrase required to restore secrets")
            }
            else -> {
                try {
                    val plain = BackupPassphraseCrypto.decrypt(
                        secretsFile.readText(Charsets.UTF_8),
                        passphrase,
                    )
                    JSONObject(plain)
                } catch (_: Exception) {
                    return PrepareResult.Failed("Wrong passphrase or corrupt secrets")
                }
            }
        }

        val dbFile = File(extracted, ConfigBackupService.ENTRY_DB)
        if (!dbFile.isFile) {
            return PrepareResult.Failed("Missing ftpmusic.db")
        }
        when (
            val dbCheck = BackupDatabaseValidator.validate(
                dbFile = dbFile,
                expectedUserVersion = manifest.roomDbVersion,
                maxUserVersion = AppDatabase.VERSION,
            )
        ) {
            is BackupDatabaseValidator.Result.Failed ->
                return PrepareResult.Failed(dbCheck.message)
            is BackupDatabaseValidator.Result.Ok -> Unit
        }
        val eqFile = File(extracted, BackupKeys.ENTRY_EQUALIZER)
        val equalizerJson = if (eqFile.isFile) {
            try {
                JSONObject(eqFile.readText(Charsets.UTF_8))
            } catch (e: Exception) {
                return PrepareResult.Failed("Invalid equalizer.json: ${e.message}")
            }
        } else {
            null
        }
        return PrepareResult.Ready(manifest, prefsJson, secretsJson, dbFile, equalizerJson)
    }

    private data class PrefsSnapshot(
        val prefs: Map<String, String?>,
        val secrets: Map<String, String?>,
        val castFromPhone: Boolean,
        val castUseHttp: Boolean,
        val equalizer: JSONObject,
    )

    private fun snapshotPrefs(): PrefsSnapshot {
        val prefs = BackupKeys.PREF_KEYS.associateWith { storage.get(it) }
        val secrets = BackupKeys.SECRET_KEYS.associateWith { storage.get(it) }
        return PrefsSnapshot(
            prefs = prefs,
            secrets = secrets,
            castFromPhone = castPreferences.castFromPhone,
            castUseHttp = castPreferences.useHttpForCast,
            equalizer = EqualizerPrefsBackup.snapshot(context),
        )
    }

    private fun restoreSnapshot(snapshot: PrefsSnapshot) {
        try {
            val prefMap = mutableMapOf<String, String>()
            for ((key, value) in snapshot.prefs) {
                if (value == null) storage.remove(key) else prefMap[key] = value
            }
            if (prefMap.isNotEmpty()) storage.putAll(prefMap)
            for (key in BackupKeys.PREF_KEYS) {
                if (snapshot.prefs[key] == null) storage.remove(key)
            }

            val secretMap = mutableMapOf<String, String>()
            for ((key, value) in snapshot.secrets) {
                if (value == null) storage.remove(key) else secretMap[key] = value
            }
            if (secretMap.isNotEmpty()) storage.putAll(secretMap)
            for (key in BackupKeys.SECRET_KEYS) {
                if (snapshot.secrets[key] == null) storage.remove(key)
            }

            castPreferences.castFromPhone = snapshot.castFromPhone
            castPreferences.useHttpForCast = snapshot.castUseHttp
            EqualizerPrefsBackup.restoreSnapshot(context, snapshot.equalizer)
            serverConfigStore.initialize(force = true)
        } catch (e: Exception) {
            Log.w(TAG, "snapshot restore failed: ${e.message}")
        }
    }

    private fun applyPrefs(json: JSONObject) {
        val map = mutableMapOf<String, String>()
        val presentPrefKeys = mutableSetOf<String>()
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
                else -> if (key in BackupKeys.PREF_KEYS) {
                    presentPrefKeys.add(key)
                    map[key] = value
                }
            }
        }
        if (map.isNotEmpty()) storage.putAll(map)
        // Mirror secrets omit semantics: destination prefs not in the backup are cleared.
        for (key in BackupKeys.PREF_KEYS) {
            if (key !in presentPrefKeys) {
                storage.remove(key)
            }
        }
    }

    private fun applySecrets(json: JSONObject) {
        val map = mutableMapOf<String, String>()
        for (key in BackupKeys.SECRET_KEYS) {
            if (!json.has(key)) {
                storage.remove(key)
                continue
            }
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

    /** When backup omits secrets, drop device secrets so URL/user cannot keep a stale password. */
    private fun clearSecretKeys() {
        for (key in BackupKeys.SECRET_KEYS) {
            storage.remove(key)
        }
        val url = storage.get(SecureStorage.KEY_URL).orEmpty()
        val user = storage.get(SecureStorage.KEY_USERNAME).orEmpty()
        serverConfigStore.set(url, user, "")
    }

    private fun restoreCovers(fromDir: File) {
        if (!fromDir.isDirectory) return
        val destRoot = File(context.filesDir, CollectionCoverStore.DIR)
        destRoot.mkdirs()
        fromDir.walkTopDown().filter { it.isFile }.forEach { file ->
            val rel = file.relativeTo(fromDir).path
            val dest = File(destRoot, rel)
            val destCanonical = dest.canonicalFile
            val rootCanonical = destRoot.canonicalFile
            if (destCanonical.path != rootCanonical.path &&
                !destCanonical.path.startsWith(rootCanonical.path + File.separator)
            ) {
                Log.w(TAG, "skip cover outside root: $rel")
                return@forEach
            }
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
        File(target.path + "-wal").delete()
        File(target.path + "-shm").delete()
        File(target.path + "-journal").delete()
        sourceDb.copyTo(target, overwrite = true)
    }

    companion object {
        private const val TAG = "ftpmusic-backup"
    }
}
