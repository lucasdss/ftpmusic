package com.lucasdss.ftpmusic.app.data.backup

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.data.db.AppDatabase
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.playback.CastPreferences
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Export writes a well-formed zip; extract round-trips entries for restore.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConfigBackupRestoreRoundTripTest {
    private lateinit var context: Application
    private val storage: SecureStorage = mockk(relaxed = true)
    private val castPreferences: CastPreferences = mockk(relaxed = true)
    private val db: AppDatabase = mockk(relaxed = true)
    private val trackDao: TrackDao = mockk(relaxed = true)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        every { storage.get(SecureStorage.KEY_URL) } returns "https://music.example"
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "alice"
        every { storage.get(any()) } answers {
            val key = firstArg<String>()
            when (key) {
                SecureStorage.KEY_URL -> "https://music.example"
                SecureStorage.KEY_USERNAME -> "alice"
                else -> null
            }
        }
        every { castPreferences.castFromPhone } returns true
        every { castPreferences.useHttpForCast } returns false
        coEvery { trackDao.getDownloadedTrackIds() } returns listOf("id-1", "id-2")
        val openHelper = mockk<androidx.sqlite.db.SupportSQLiteOpenHelper>(relaxed = true)
        val sqliteDb = mockk<androidx.sqlite.db.SupportSQLiteDatabase>(relaxed = true)
        every { db.openHelper } returns openHelper
        every { openHelper.writableDatabase } returns sqliteDb
        every { sqliteDb.query(any<String>()) } returns mockk(relaxed = true)
        // Empty main DB file for copy
        val dbFile = context.getDatabasePath(ConfigBackupService.DB_NAME)
        dbFile.parentFile?.mkdirs()
        dbFile.writeBytes(ByteArray(32) { 7 })
    }

    @Test
    fun `export zip contains manifest prefs and db then extracts safely`() = runBlocking {
        val service = ConfigBackupService(
            context = context,
            storage = storage,
            castPreferences = castPreferences,
            db = db,
            trackDao = trackDao,
        )
        val out = File(context.cacheDir, "roundtrip-${System.currentTimeMillis()}.zip")
        val result = service.exportToUri(
            uri = Uri.fromFile(out),
            includeSecrets = false,
            passphrase = null,
        )
        assertTrue("export failed: $result", result is BackupExportResult.Ok)
        assertEquals(2, (result as BackupExportResult.Ok).downloadedCount)

        ZipFile(out).use { zip ->
            assertTrue(zip.getEntry(ConfigBackupService.ENTRY_MANIFEST) != null)
            assertTrue(zip.getEntry(ConfigBackupService.ENTRY_PREFS) != null)
            assertTrue(zip.getEntry(ConfigBackupService.ENTRY_DB) != null)
            assertTrue(zip.getEntry(ConfigBackupService.ENTRY_SECRETS) == null)
        }

        val staging = File(context.cacheDir, "roundtrip-stage-${System.currentTimeMillis()}")
        staging.mkdirs()
        val extracted = out.inputStream().use { BackupZipExtractor.extract(it, staging) }
        assertTrue(extracted is BackupZipExtractor.Result.Ok)
        val root = (extracted as BackupZipExtractor.Result.Ok).root
        val manifest = BackupManifest.fromJson(
            File(root, ConfigBackupService.ENTRY_MANIFEST).readText(),
        )
        assertFalse(manifest.includeSecrets)
        assertEquals(listOf("id-1", "id-2"), manifest.downloadedTrackIds)
        assertTrue(File(root, ConfigBackupService.ENTRY_DB).isFile)
    }

    @Test
    fun `export with secrets writes decryptable secrets blob`() = runBlocking {
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "s3cret"
        every { storage.get(any()) } answers {
            when (firstArg<String>()) {
                SecureStorage.KEY_URL -> "https://music.example"
                SecureStorage.KEY_USERNAME -> "alice"
                SecureStorage.KEY_PASSWORD -> "s3cret"
                else -> null
            }
        }
        val service = ConfigBackupService(
            context = context,
            storage = storage,
            castPreferences = castPreferences,
            db = db,
            trackDao = trackDao,
        )
        val out = File(context.cacheDir, "secrets-rt-${System.currentTimeMillis()}.zip")
        val result = service.exportToUri(
            uri = Uri.fromFile(out),
            includeSecrets = true,
            passphrase = "lock",
        )
        assertTrue("export failed: $result", result is BackupExportResult.Ok)
        ZipFile(out).use { zip ->
            val entry = zip.getEntry(ConfigBackupService.ENTRY_SECRETS)
            assertTrue(entry != null)
            val blob = zip.getInputStream(entry).bufferedReader().readText()
            val plain = BackupPassphraseCrypto.decrypt(blob, "lock")
            assertTrue(plain.contains("s3cret"))
        }
    }

    @Test
    fun `export reads download ids from checkpointed db copy when queryable`() = runBlocking {
        val dbFile = context.getDatabasePath(ConfigBackupService.DB_NAME)
        BackupTestFixtures.writeSqliteDb(
            dbFile,
            userVersion = 1,
            downloadedIds = listOf("from-copy-1", "from-copy-2"),
        )
        coEvery { trackDao.getDownloadedTrackIds() } returns listOf("stale-dao-id")
        val service = ConfigBackupService(
            context = context,
            storage = storage,
            castPreferences = castPreferences,
            db = db,
            trackDao = trackDao,
        )
        val out = File(context.cacheDir, "ids-from-copy-${System.currentTimeMillis()}.zip")
        val result = service.exportToUri(Uri.fromFile(out), includeSecrets = false, passphrase = null)
        assertTrue(result is BackupExportResult.Ok)
        assertEquals(2, (result as BackupExportResult.Ok).downloadedCount)
        val staging = File(context.cacheDir, "ids-stage-${System.currentTimeMillis()}")
        staging.mkdirs()
        val extracted = out.inputStream().use { BackupZipExtractor.extract(it, staging) }
        val manifest = BackupManifest.fromJson(
            File((extracted as BackupZipExtractor.Result.Ok).root, ConfigBackupService.ENTRY_MANIFEST)
                .readText(),
        )
        assertEquals(listOf("from-copy-1", "from-copy-2"), manifest.downloadedTrackIds)
    }
}
