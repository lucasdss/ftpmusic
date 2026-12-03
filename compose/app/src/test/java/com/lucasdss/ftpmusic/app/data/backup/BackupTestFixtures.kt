package com.lucasdss.ftpmusic.app.data.backup

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object BackupTestFixtures {
    fun writeSqliteDb(
        file: File,
        userVersion: Int,
        downloadedIds: List<String> = emptyList(),
    ) {
        file.parentFile?.mkdirs()
        if (file.exists()) file.delete()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            db.version = userVersion
            if (downloadedIds.isNotEmpty()) {
                db.execSQL(
                    "CREATE TABLE tracks (id TEXT PRIMARY KEY NOT NULL, is_downloaded INTEGER NOT NULL DEFAULT 0)",
                )
                for (id in downloadedIds) {
                    db.execSQL(
                        "INSERT INTO tracks (id, is_downloaded) VALUES (?, 1)",
                        arrayOf(id),
                    )
                }
            }
        } finally {
            db.close()
        }
    }

    fun writeBackupZip(
        dest: File,
        includeSecrets: Boolean,
        secretsEnc: String?,
        prefs: String,
        downloadIds: List<String> = emptyList(),
        roomDbVersion: Int = 1,
        dbFile: File? = null,
        extraEntries: Map<String, ByteArray> = emptyMap(),
    ): File {
        val manifest = BackupManifest(
            schemaVersion = 1,
            appVersion = "test",
            roomDbVersion = roomDbVersion,
            createdAt = 1L,
            includeSecrets = includeSecrets,
            downloadedTrackIds = downloadIds,
        ).toJson().toString()
        val sqlite = dbFile ?: File(dest.parentFile, "fixture-${System.currentTimeMillis()}.db").also {
            writeSqliteDb(it, userVersion = roomDbVersion)
        }
        ZipOutputStream(dest.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry(ConfigBackupService.ENTRY_MANIFEST))
            zip.write(manifest.toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(ConfigBackupService.ENTRY_PREFS))
            zip.write(prefs.toByteArray())
            zip.closeEntry()
            if (secretsEnc != null) {
                zip.putNextEntry(ZipEntry(ConfigBackupService.ENTRY_SECRETS))
                zip.write(secretsEnc.toByteArray())
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry(ConfigBackupService.ENTRY_DB))
            sqlite.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
            for ((name, bytes) in extraEntries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        if (dbFile == null) sqlite.delete()
        return dest
    }
}
