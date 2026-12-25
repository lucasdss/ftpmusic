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
import java.io.File

/**
 * Real-SQLite upgrade safety for Play 2.7.1 (Room 74) → loudness Sprint (75/76).
 *
 * Mock [AppDatabaseMigrationsTest] only checks SQL strings; this suite seeds a
 * v74 `tracks` row, runs [AppDatabase.MIGRATION_74_75] then
 * [AppDatabase.MIGRATION_75_76], and asserts additive nullable ReplayGain /
 * local LUFS columns without data loss.
 */
@RunWith(RobolectricTestRunner::class)
class Room74To76MigrationTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun openAt74(name: String): SupportSQLiteOpenHelper {
        context.deleteDatabase(name)
        return FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(74) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        createSchema74TracksMinimal(db)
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

    /** Minimal v74 `tracks` shape — enough for ALTER ADD COLUMN + row retention. */
    private fun createSchema74TracksMinimal(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `tracks` (
              `id` TEXT NOT NULL,
              `title` TEXT NOT NULL,
              `artist` TEXT,
              `cached_file_path` TEXT,
              `is_downloaded` INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(`id`)
            )
            """.trimIndent(),
        )
    }

    private fun columnNames(db: SupportSQLiteDatabase, table: String): Set<String> {
        val names = linkedSetOf<String>()
        db.query("PRAGMA table_info(`$table`)").use { c ->
            val nameIdx = c.getColumnIndexOrThrow("name")
            while (c.moveToNext()) {
                names += c.getString(nameIdx)
            }
        }
        return names
    }

    private fun queryString(db: SupportSQLiteDatabase, sql: String): String =
        db.query(sql).use { c ->
            assertTrue(c.moveToFirst())
            c.getString(0)
        }

    private fun queryNullableFloat(db: SupportSQLiteDatabase, sql: String): Float? =
        db.query(sql).use { c ->
            assertTrue(c.moveToFirst())
            if (c.isNull(0)) null else c.getFloat(0)
        }

    @Test
    fun `74 to 76 adds six nullable rg columns and keeps existing rows`() {
        val name = "mig-74-76-${System.nanoTime()}.db"
        val helper = openAt74(name)
        val db = helper.writableDatabase

        db.execSQL(
            "INSERT INTO tracks (id, title, artist, cached_file_path, is_downloaded) " +
                "VALUES ('t1', 'Song', 'Artist', '/cache/t1', 1)",
        )

        val before = columnNames(db, "tracks")
        assertFalse(before.contains("rg_track_gain"))
        assertFalse(before.contains("rg_local_gain"))

        AppDatabase.MIGRATION_74_75.migrate(db)
        AppDatabase.MIGRATION_75_76.migrate(db)

        val after = columnNames(db, "tracks")
        assertTrue(after.containsAll(
            listOf(
                "rg_track_gain",
                "rg_album_gain",
                "rg_track_peak",
                "rg_album_peak",
                "rg_local_gain",
                "rg_local_peak",
            ),
        ))

        assertEquals("Song", queryString(db, "SELECT title FROM tracks WHERE id='t1'"))
        assertEquals("/cache/t1", queryString(db, "SELECT cached_file_path FROM tracks WHERE id='t1'"))
        assertNull(queryNullableFloat(db, "SELECT rg_track_gain FROM tracks WHERE id='t1'"))
        assertNull(queryNullableFloat(db, "SELECT rg_album_gain FROM tracks WHERE id='t1'"))
        assertNull(queryNullableFloat(db, "SELECT rg_track_peak FROM tracks WHERE id='t1'"))
        assertNull(queryNullableFloat(db, "SELECT rg_album_peak FROM tracks WHERE id='t1'"))
        assertNull(queryNullableFloat(db, "SELECT rg_local_gain FROM tracks WHERE id='t1'"))
        assertNull(queryNullableFloat(db, "SELECT rg_local_peak FROM tracks WHERE id='t1'"))

        // New columns accept values (worker / sync write path).
        db.execSQL("UPDATE tracks SET rg_local_gain = -3.5, rg_local_peak = 0.8 WHERE id='t1'")
        assertEquals(
            -3.5f,
            queryNullableFloat(db, "SELECT rg_local_gain FROM tracks WHERE id='t1'")!!,
            0.001f,
        )

        helper.close()
        context.deleteDatabase(name)
    }

    @Test
    fun `74 to 75 alone adds four OpenSubsonic columns`() {
        val name = "mig-74-75-${System.nanoTime()}.db"
        val helper = openAt74(name)
        val db = helper.writableDatabase
        db.execSQL("INSERT INTO tracks (id, title) VALUES ('t1', 'A')")

        AppDatabase.MIGRATION_74_75.migrate(db)

        val cols = columnNames(db, "tracks")
        assertTrue(cols.containsAll(
            listOf("rg_track_gain", "rg_album_gain", "rg_track_peak", "rg_album_peak"),
        ))
        assertFalse(cols.contains("rg_local_gain"))
        assertNull(queryNullableFloat(db, "SELECT rg_track_gain FROM tracks WHERE id='t1'"))

        helper.close()
        context.deleteDatabase(name)
    }

    @Test
    fun `ALL_MIGRATIONS_77 matches AppDatabase VERSION and DatabaseModule wiring`() {
        assertEquals(77, AppDatabase.VERSION)
        assertEquals(AppDatabase.VERSION, AppDatabase.ALL_MIGRATIONS_77.last().endVersion)
        assertEquals(76, AppDatabase.MIGRATION_76_77.startVersion)
        assertEquals(77, AppDatabase.MIGRATION_76_77.endVersion)
        assertEquals(74, AppDatabase.MIGRATION_74_75.startVersion)
        assertEquals(75, AppDatabase.MIGRATION_74_75.endVersion)
        assertEquals(75, AppDatabase.MIGRATION_75_76.startVersion)
        assertEquals(76, AppDatabase.MIGRATION_75_76.endVersion)

        // Stale addMigrations(*ALL_MIGRATIONS_74) would leave unit mocks green
        // and crash Play upgrades at launch — pin the DI source.
        val module = File(
            "src/main/java/com/lucasdss/ftpmusic/app/di/DatabaseModule.kt",
        ).takeIf { it.isFile }
            ?: File(
                "../app/src/main/java/com/lucasdss/ftpmusic/app/di/DatabaseModule.kt",
            ).takeIf { it.isFile }
            ?: resolveDatabaseModuleFromCwd()
        val src = module.readText()
        assertTrue(
            "DatabaseModule must register ALL_MIGRATIONS_77 (found in ${module.path})",
            src.contains("ALL_MIGRATIONS_77"),
        )
        assertFalse(
            "DatabaseModule must not call fallbackToDestructiveMigration",
            src.contains(".fallbackToDestructiveMigration"),
        )
    }

    private fun resolveDatabaseModuleFromCwd(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(8) {
            val candidate = File(
                dir,
                "app/src/main/java/com/lucasdss/ftpmusic/app/di/DatabaseModule.kt",
            )
            if (candidate.isFile) return candidate
            val viaCompose = File(
                dir,
                "compose/app/src/main/java/com/lucasdss/ftpmusic/app/di/DatabaseModule.kt",
            )
            if (viaCompose.isFile) return viaCompose
            dir = dir?.parentFile
        }
        return File("DatabaseModule.kt")
    }
}
