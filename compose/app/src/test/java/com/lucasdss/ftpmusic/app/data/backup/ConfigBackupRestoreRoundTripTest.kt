package com.lucasdss.ftpmusic.app.data.backup

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.data.db.AppDatabase
import com.lucasdss.ftpmusic.app.data.security.SecretRead
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.playback.CastPreferences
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
    private var checkpointBusy = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        every { storage.read(any()) } answers {
            when (firstArg<String>()) {
                SecureStorage.KEY_URL -> SecretRead.Ok("https://music.example")
                SecureStorage.KEY_USERNAME -> SecretRead.Ok("alice")
                else -> SecretRead.Missing
            }
        }
        every { castPreferences.castFromPhone } returns true
        every { castPreferences.useHttpForCast } returns false
        val openHelper = mockk<androidx.sqlite.db.SupportSQLiteOpenHelper>(relaxed = true)
        val sqliteDb = mockk<androidx.sqlite.db.SupportSQLiteDatabase>(relaxed = true)
        every { db.openHelper } returns openHelper
        every { openHelper.writableDatabase } returns sqliteDb
        every { sqliteDb.query(any<String>()) } answers {
            val sql = firstArg<String>()
            val cursor = mockk<android.database.Cursor>(relaxed = true)
            if (sql.contains("wal_checkpoint")) {
                every { cursor.moveToFirst() } returns true
                every { cursor.getInt(0) } answers { checkpointBusy }
            }
            cursor
        }
        BackupTestFixtures.writeSqliteDb(
            context.getDatabasePath(ConfigBackupService.DB_NAME),
            userVersion = 1,
            downloadedIds = listOf("id-1", "id-2"),
        )
    }

    private fun service() = ConfigBackupService(
        context = context,
        storage = storage,
        castPreferences = castPreferences,
        db = db,
    )

    @Test
    fun `export zip contains manifest prefs and db then extracts safely`() = runBlocking {
        context.getSharedPreferences(
            BackupKeys.EQUALIZER_PREFS_NAME,
            android.content.Context.MODE_PRIVATE,
        ).edit()
            .clear()
            .putBoolean("enabled", true)
            .putFloat("preamp", -2f)
            .putString("bands", "1,0,0,0,0,0,0,0,0,0")
            .putString("eq_mode", "geq")
            .commit()
        val service = service()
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
            val eqEntry = zip.getEntry(BackupKeys.ENTRY_EQUALIZER)
            assertTrue(eqEntry != null)
            val eqJson = org.json.JSONObject(zip.getInputStream(eqEntry!!).bufferedReader().readText())
            assertTrue(eqJson.getBoolean("enabled"))
            assertEquals(-2.0, eqJson.getDouble("preamp"), 0.001)
            assertEquals("1,0,0,0,0,0,0,0,0,0", eqJson.getString("bands"))
            assertEquals("geq", eqJson.getString("eq_mode"))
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
    fun `export prefs round-trips every cover style pack id`() = runBlocking {
        for (packId in listOf("classic", "anime", "futuristic", "vintage", "watercolor", "noir")) {
            every { storage.read(any()) } answers {
                when (val key = firstArg<String>()) {
                    SecureStorage.KEY_URL -> SecretRead.Ok("https://music.example")
                    SecureStorage.KEY_USERNAME -> SecretRead.Ok("alice")
                    SecureStorage.KEY_COVER_STYLE_PACK -> SecretRead.Ok(packId)
                    else -> SecretRead.Missing
                }
            }
            val service = service()
            val out = File(context.cacheDir, "theme-$packId-${System.currentTimeMillis()}.zip")
            val result = service.exportToUri(
                uri = Uri.fromFile(out),
                includeSecrets = false,
                passphrase = null,
            )
            assertTrue("export failed for $packId: $result", result is BackupExportResult.Ok)

            val staging = File(context.cacheDir, "theme-stage-$packId-${System.currentTimeMillis()}")
            staging.mkdirs()
            val extracted = out.inputStream().use { BackupZipExtractor.extract(it, staging) }
            assertTrue(extracted is BackupZipExtractor.Result.Ok)
            val prefsText = File(
                (extracted as BackupZipExtractor.Result.Ok).root,
                ConfigBackupService.ENTRY_PREFS,
            ).readText()
            val prefs = org.json.JSONObject(prefsText)
            assertEquals(
                "expected cover_style_pack=$packId in prefs",
                packId,
                prefs.optString(SecureStorage.KEY_COVER_STYLE_PACK),
            )
        }
    }

    @Test
    fun `download quality pref round-trips and unknown value falls back to Original`() = runBlocking {
        for (level in com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.entries) {
            every { storage.read(any()) } answers {
                when (firstArg<String>()) {
                    SecureStorage.KEY_URL -> SecretRead.Ok("https://music.example")
                    SecureStorage.KEY_USERNAME -> SecretRead.Ok("alice")
                    SecureStorage.KEY_DOWNLOAD_QUALITY -> SecretRead.Ok(level.key)
                    else -> SecretRead.Missing
                }
            }
            val out = File(context.cacheDir, "dq-${level.key}-${System.currentTimeMillis()}.zip")
            val result = service().exportToUri(Uri.fromFile(out), includeSecrets = false, passphrase = null)
            assertTrue("export failed for ${level.key}: $result", result is BackupExportResult.Ok)
            val staging = File(context.cacheDir, "dq-stage-${level.key}-${System.currentTimeMillis()}")
            staging.mkdirs()
            val extracted = out.inputStream().use { BackupZipExtractor.extract(it, staging) }
            assertTrue(extracted is BackupZipExtractor.Result.Ok)
            val prefs = org.json.JSONObject(
                File((extracted as BackupZipExtractor.Result.Ok).root, ConfigBackupService.ENTRY_PREFS).readText(),
            )
            val key = SecureStorage.KEY_DOWNLOAD_QUALITY
            assertTrue("expected $key in prefs", prefs.has(key))
            assertEquals(level.key, prefs.optString(key))
            assertEquals(level, com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.fromKey(prefs.optString(key)))
        }

        // Unknown / corrupt value in an old backup parses to Original (the default).
        every { storage.read(any()) } answers {
            when (firstArg<String>()) {
                SecureStorage.KEY_URL -> SecretRead.Ok("https://music.example")
                SecureStorage.KEY_USERNAME -> SecretRead.Ok("alice")
                SecureStorage.KEY_DOWNLOAD_QUALITY -> SecretRead.Ok("lossless-2000")
                else -> SecretRead.Missing
            }
        }
        val out = File(context.cacheDir, "dq-unknown-${System.currentTimeMillis()}.zip")
        assertTrue(service().exportToUri(Uri.fromFile(out), includeSecrets = false, passphrase = null) is BackupExportResult.Ok)
        val staging = File(context.cacheDir, "dq-unknown-stage-${System.currentTimeMillis()}")
        staging.mkdirs()
        val extracted = out.inputStream().use { BackupZipExtractor.extract(it, staging) }
        assertTrue(extracted is BackupZipExtractor.Result.Ok)
        val prefs = org.json.JSONObject(
            File((extracted as BackupZipExtractor.Result.Ok).root, ConfigBackupService.ENTRY_PREFS).readText(),
        )
        assertEquals(
            com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.ORIGINAL,
            com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.fromKey(prefs.optString(SecureStorage.KEY_DOWNLOAD_QUALITY)),
        )
        assertEquals(SecureStorage.KEY_DOWNLOAD_QUALITY, "download_quality")
    }

    @Test
    fun `export with secrets writes decryptable secrets blob`() = runBlocking {
        every { storage.read(any()) } answers {
            when (firstArg<String>()) {
                SecureStorage.KEY_URL -> SecretRead.Ok("https://music.example")
                SecureStorage.KEY_USERNAME -> SecretRead.Ok("alice")
                SecureStorage.KEY_PASSWORD -> SecretRead.Ok("s3cret")
                else -> SecretRead.Missing
            }
        }
        val service = service()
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
        val service = service()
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

    @Test
    fun `busy checkpoint does not create a zip`() = runBlocking {
        checkpointBusy = 1
        val out = File(context.cacheDir, "busy-${System.currentTimeMillis()}.zip")
        val result = service().exportToUri(Uri.fromFile(out), includeSecrets = false, passphrase = null)
        assertTrue(result is BackupExportResult.Failed)
        assertEquals(ConfigBackupService.MSG_SNAPSHOT, (result as BackupExportResult.Failed).message)
        assertFalse(out.exists())
    }

    @Test
    fun `keystore failure does not create a zip`() = runBlocking {
        every { storage.read(any()) } returns SecretRead.Failed(IllegalStateException("locked"))
        val out = File(context.cacheDir, "read-fail-${System.currentTimeMillis()}.zip")
        val result = service().exportToUri(Uri.fromFile(out), includeSecrets = false, passphrase = null)
        assertTrue(result is BackupExportResult.Failed)
        assertEquals(ConfigBackupService.MSG_READ, (result as BackupExportResult.Failed).message)
        assertFalse(out.exists())
    }
}
