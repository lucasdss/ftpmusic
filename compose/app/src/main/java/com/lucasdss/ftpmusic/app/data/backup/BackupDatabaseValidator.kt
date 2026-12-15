package com.lucasdss.ftpmusic.app.data.backup

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.RandomAccessFile

/**
 * Pre-swap checks for restored Room DB files.
 * Refuses non-SQLite payloads and mismatched [PRAGMA user_version].
 */
object BackupDatabaseValidator {
    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    sealed class Result {
        data class Ok(val userVersion: Int) : Result()

        data class Failed(val message: String) : Result()
    }

    fun validate(
        dbFile: File,
        expectedUserVersion: Int,
        maxUserVersion: Int,
    ): Result {
        if (!dbFile.isFile || dbFile.length() < SQLITE_MAGIC.size) {
            return Result.Failed("Backup database is missing or truncated")
        }
        if (!hasSqliteHeader(dbFile)) {
            return Result.Failed("Backup database is not a valid SQLite file")
        }
        val userVersion = try {
            readUserVersion(dbFile)
        } catch (e: Exception) {
            return Result.Failed("Could not open backup database: ${e.message}")
        }
        if (userVersion < 1) {
            return Result.Failed("Invalid database user_version ($userVersion)")
        }
        if (userVersion > maxUserVersion) {
            return Result.Failed(
                "Backup database v$userVersion is newer than this app (v$maxUserVersion)",
            )
        }
        // SQLite user_version is authoritative. Allow under-reported manifests
        // (export once wrote AppDatabase.VERSION while Room already bumped).
        if (userVersion != expectedUserVersion) {
            if (expectedUserVersion < 1 || expectedUserVersion > userVersion) {
                return Result.Failed(
                    "Database user_version ($userVersion) does not match manifest roomDbVersion ($expectedUserVersion)",
                )
            }
        }
        return Result.Ok(userVersion)
    }

    private fun hasSqliteHeader(dbFile: File): Boolean {
        RandomAccessFile(dbFile, "r").use { raf ->
            val header = ByteArray(SQLITE_MAGIC.size)
            if (raf.read(header) != header.size) return false
            return header.contentEquals(SQLITE_MAGIC)
        }
    }

    private fun readUserVersion(dbFile: File): Int {
        val db = SQLiteDatabase.openDatabase(
            dbFile.path,
            null,
            SQLiteDatabase.OPEN_READONLY,
        )
        return try {
            db.version
        } finally {
            db.close()
        }
    }
}
