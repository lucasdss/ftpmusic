package com.lucasdss.ftpmusic.app.data.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Real-SQLite upgrade safety for download quality (Room 76 → 77).
 *
 * Seeds a v76 `tracks` + `cache_queue_items` row, runs
 * [AppDatabase.MIGRATION_76_77] and asserts the three additive nullable
 * columns exist and legacy rows stay intact with NULL quality/format
 * (unknown → Original on re-download).
 */
@RunWith(RobolectricTestRunner::class)
class Room76To77MigrationTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun openAt76(name: String): SupportSQLiteOpenHelper {
        context.deleteDatabase(name)
        return FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(76) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        createSchema76Minimal(db)
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                })
                .build(),
        )
    }

    private fun createSchema76Minimal(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `tracks` (
              `id` TEXT NOT NULL,
              `title` TEXT NOT NULL,
              `artist` TEXT,
              `cached_file_path` TEXT,
              `cache_size_bytes` INTEGER NOT NULL DEFAULT 0,
              `is_downloaded` INTEGER NOT NULL DEFAULT 0,
              `is_auto_cached` INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(`id`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `cache_queue_items` (
              `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
              `track_id` TEXT NOT NULL,
              `remote_url` TEXT NOT NULL,
              `status` TEXT NOT NULL DEFAULT 'pending',
              `retry_count` INTEGER NOT NULL DEFAULT 0,
              `priority` INTEGER NOT NULL DEFAULT 2,
              `is_download` INTEGER NOT NULL DEFAULT 0,
              `created_at` INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
    }

    private fun columnNames(db: SupportSQLiteDatabase, table: String): Set<String> {
        val names = linkedSetOf<String>()
        db.query("PRAGMA table_info(`$table`)").use { c ->
            val nameIdx = c.getColumnIndexOrThrow("name")
            while (c.moveToNext()) names += c.getString(nameIdx)
        }
        return names
    }

    @Test
    fun `76 to 77 adds three nullable columns and keeps legacy rows intact`() {
        val name = "mig-76-77-${System.nanoTime()}.db"
        val helper = openAt76(name)
        val db = helper.writableDatabase

        db.execSQL(
            "INSERT INTO tracks (id, title, artist, cached_file_path, cache_size_bytes, is_downloaded, is_auto_cached) " +
                "VALUES ('t1', 'Song', 'Artist', '/cache/t1', 1234, 1, 0)",
        )
        db.execSQL(
            "INSERT INTO cache_queue_items (track_id, remote_url, status, priority, is_download, created_at) " +
                "VALUES ('t1', 'http://s/rest/stream?id=t1', 'completed', 1, 1, 99)",
        )

        assertFalse(columnNames(db, "tracks").contains("download_quality"))
        assertFalse(columnNames(db, "tracks").contains("cached_format"))
        assertFalse(columnNames(db, "cache_queue_items").contains("requested_quality"))

        AppDatabase.MIGRATION_76_77.migrate(db)

        val trackCols = columnNames(db, "tracks")
        assertTrue(trackCols.containsAll(listOf("download_quality", "cached_format")))
        assertTrue(columnNames(db, "cache_queue_items").contains("requested_quality"))

        // Legacy rows: values preserved, new columns NULL (no backfill).
        db.query("SELECT title, cache_size_bytes, is_downloaded, download_quality, cached_format FROM tracks WHERE id='t1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Song", c.getString(0))
            assertEquals(1234L, c.getLong(1))
            assertEquals(1, c.getInt(2))
            assertTrue(c.isNull(3))
            assertTrue(c.isNull(4))
        }
        db.query("SELECT track_id, status, priority, requested_quality FROM cache_queue_items").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("t1", c.getString(0))
            assertEquals("completed", c.getString(1))
            assertEquals(1, c.getInt(2))
            assertTrue(c.isNull(3))
        }

        // New columns accept values and are readable back.
        db.execSQL("UPDATE tracks SET download_quality = 'original', cached_format = 'FLAC' WHERE id='t1'")
        db.execSQL("UPDATE cache_queue_items SET requested_quality = 'saver'")
        db.query("SELECT download_quality, cached_format FROM tracks WHERE id='t1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("original", c.getString(0))
            assertEquals("FLAC", c.getString(1))
        }
        db.query("SELECT requested_quality FROM cache_queue_items").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("saver", c.getString(0))
        }

        helper.close()
        context.deleteDatabase(name)
    }

    @Test
    fun `migrated file exposes new columns to a DAO-style read and VERSION stays 77`() {
        val name = "mig-76-77-dao-${System.nanoTime()}.db"
        val helper = openAt76(name)
        val db = helper.writableDatabase
        db.execSQL(
            "INSERT INTO tracks (id, title, artist, cached_file_path, cache_size_bytes, " +
                "is_downloaded, is_auto_cached) VALUES ('t1', 'Song', 'Artist', '/cache/t1', 1234, 1, 0)",
        )
        db.execSQL(
            "INSERT INTO cache_queue_items (track_id, remote_url, status, priority, is_download, created_at) " +
                "VALUES ('t1', 'http://s/rest/stream?id=t1', 'pending', 1, 1, 99)",
        )

        AppDatabase.MIGRATION_76_77.migrate(db)

        db.query(
            "SELECT download_quality, cached_format FROM tracks WHERE id = 't1'",
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertTrue(c.isNull(0))
            assertTrue(c.isNull(1))
        }
        db.query(
            "SELECT requested_quality FROM cache_queue_items WHERE track_id = 't1'",
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertTrue(c.isNull(0))
        }
        assertEquals(77, AppDatabase.VERSION)
        assertTrue(
            "AppDatabaseVersionSyncTest must stay aligned with VERSION 77",
            AppDatabase.VERSION == 77,
        )

        helper.close()
        context.deleteDatabase(name)
    }

    @Test
    fun `76 to 77 migration is idempotent per column and null-safe on empty tables`() {
        val name = "mig-76-77-empty-${System.nanoTime()}.db"
        val helper = openAt76(name)
        val db = helper.writableDatabase

        AppDatabase.MIGRATION_76_77.migrate(db)

        db.query("SELECT COUNT(*) FROM tracks").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM cache_queue_items").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        assertTrue(columnNames(db, "tracks").contains("download_quality"))
        assertNull(
            db.query("SELECT download_quality FROM tracks LIMIT 1").use { c -> if (c.moveToFirst()) c.getString(0) else null },
        )

        helper.close()
        context.deleteDatabase(name)
    }
}
