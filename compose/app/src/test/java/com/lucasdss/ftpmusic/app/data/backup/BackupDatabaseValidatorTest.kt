package com.lucasdss.ftpmusic.app.data.backup

import android.app.Application
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackupDatabaseValidatorTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `accepts sqlite matching manifest user_version`() {
        val db = tmp.newFile("ok.db")
        BackupTestFixtures.writeSqliteDb(db, userVersion = 70)
        val result = BackupDatabaseValidator.validate(
            dbFile = db,
            expectedUserVersion = 70,
            maxUserVersion = 74,
        )
        assertTrue(result is BackupDatabaseValidator.Result.Ok)
    }

    @Test
    fun `rejects non sqlite bytes`() {
        val db = tmp.newFile("bad.db")
        db.writeBytes(ByteArray(64) { 1 })
        val result = BackupDatabaseValidator.validate(
            dbFile = db,
            expectedUserVersion = 1,
            maxUserVersion = 74,
        )
        assertTrue(result is BackupDatabaseValidator.Result.Failed)
        assertTrue(
            (result as BackupDatabaseValidator.Result.Failed).message.contains("valid SQLite", ignoreCase = true),
        )
    }

    @Test
    fun `rejects truncated file`() {
        val db = tmp.newFile("tiny.db")
        db.writeBytes(byteArrayOf(1, 2, 3))
        val result = BackupDatabaseValidator.validate(
            dbFile = db,
            expectedUserVersion = 1,
            maxUserVersion = 74,
        )
        assertTrue(result is BackupDatabaseValidator.Result.Failed)
    }

    @Test
    fun `rejects manifest claiming newer than sqlite file`() {
        val db = tmp.newFile("mismatch.db")
        BackupTestFixtures.writeSqliteDb(db, userVersion = 70)
        val result = BackupDatabaseValidator.validate(
            dbFile = db,
            expectedUserVersion = 71,
            maxUserVersion = 74,
        )
        assertTrue(result is BackupDatabaseValidator.Result.Failed)
        assertTrue(
            (result as BackupDatabaseValidator.Result.Failed).message.contains("does not match"),
        )
    }

    @Test
    fun `accepts under-reported manifest roomDbVersion`() {
        val db = tmp.newFile("underreport.db")
        BackupTestFixtures.writeSqliteDb(db, userVersion = 74)
        val result = BackupDatabaseValidator.validate(
            dbFile = db,
            expectedUserVersion = 73,
            maxUserVersion = 74,
        )
        assertTrue(result is BackupDatabaseValidator.Result.Ok)
    }

    @Test
    fun `accepts Room 76 backup against maxUserVersion 77`() {
        val db = tmp.newFile("room76.db")
        BackupTestFixtures.writeSqliteDb(db, userVersion = 76)
        val result = BackupDatabaseValidator.validate(
            dbFile = db,
            expectedUserVersion = 76,
            maxUserVersion = 77,
        )
        assertTrue(result is BackupDatabaseValidator.Result.Ok)
    }

    @Test
    fun `rejects user_version newer than app`() {
        val db = tmp.newFile("newer.db")
        BackupTestFixtures.writeSqliteDb(db, userVersion = 99)
        val result = BackupDatabaseValidator.validate(
            dbFile = db,
            expectedUserVersion = 99,
            maxUserVersion = 74,
        )
        assertTrue(result is BackupDatabaseValidator.Result.Failed)
        assertTrue(
            (result as BackupDatabaseValidator.Result.Failed).message.contains("newer"),
        )
    }
}
