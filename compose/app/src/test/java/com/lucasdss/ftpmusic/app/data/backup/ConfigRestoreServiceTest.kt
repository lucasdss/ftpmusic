package com.lucasdss.ftpmusic.app.data.backup

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.db.AppDatabase
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.ServerConfig
import com.lucasdss.ftpmusic.app.di.ServerConfigStore
import com.lucasdss.ftpmusic.app.playback.CastPreferences
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConfigRestoreServiceTest {
    private lateinit var context: Application
    private val storage: SecureStorage = mockk(relaxed = true)
    private val castPreferences: CastPreferences = mockk(relaxed = true)
    private val db: AppDatabase = mockk(relaxed = true)
    private val trackDao: TrackDao = mockk(relaxed = true)
    private lateinit var pendingStore: BackupPendingStore
    private val downloadManager: DownloadManager = mockk(relaxed = true)
    private val authHelper: SubsonicAuthHelper = mockk(relaxed = true)
    private val serverConfigStore: ServerConfigStore = mockk(relaxed = true)
    private val restarter: BackupProcessRestarter = mockk()

    private lateinit var service: ConfigRestoreService

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(BackupPendingStore.PREFS, 0).edit().clear().commit()
        pendingStore = BackupPendingStore(context)
        every { restarter.ensureCanRestart(any()) } returns null
        every { restarter.restart(any()) } returns null
        every { serverConfigStore.initialize(any()) } returns ServerConfig(
            url = "https://example.com",
            username = "u",
            password = "p",
        )
        every { castPreferences.castFromPhone } returns false
        every { castPreferences.useHttpForCast } returns true
        service = ConfigRestoreService(
            context = context,
            storage = storage,
            castPreferences = castPreferences,
            db = db,
            trackDao = trackDao,
            pendingStore = pendingStore,
            downloadManager = downloadManager,
            authHelper = authHelper,
            serverConfigStore = serverConfigStore,
            processRestarter = restarter,
        )
    }

    @Test
    fun `wrong passphrase fails closed without mutating storage`() = runBlocking {
        val secrets = BackupPassphraseCrypto.encrypt("""{"server_password":"secret"}""", "right")
        val zip = writeBackupZip(
            includeSecrets = true,
            secretsEnc = secrets,
            prefs = """{"server_url":"https://a","server_username":"u"}""",
        )
        val result = service.restoreFromUri(Uri.fromFile(zip), "wrong")
        assertTrue(result is BackupRestoreResult.Failed)
        assertTrue((result as BackupRestoreResult.Failed).message.contains("passphrase", ignoreCase = true))
        verify(exactly = 0) { storage.putAll(any()) }
        verify(exactly = 0) { storage.remove(any()) }
        verify(exactly = 0) { restarter.restart(any()) }
    }

    @Test
    fun `restore without secrets clears secret keys then restarts`() = runBlocking {
        every { storage.get(SecureStorage.KEY_URL) } returns "https://a"
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "u"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "stale"
        val zip = writeBackupZip(
            includeSecrets = false,
            secretsEnc = null,
            prefs = """{"server_url":"https://a","server_username":"u"}""",
            downloadIds = listOf("t1"),
        )
        // Ensure DB target path exists for copy
        val dbPath = context.getDatabasePath(ConfigBackupService.DB_NAME)
        dbPath.parentFile?.mkdirs()

        val result = service.restoreFromUri(Uri.fromFile(zip), null)
        assertTrue("expected Restarting, got $result", result is BackupRestoreResult.Restarting)
        verify { storage.remove(SecureStorage.KEY_PASSWORD) }
        verify { restarter.restart(context) }
        assertTrue(pendingStore.hasPendingHeal())
    }

    @Test
    fun `heal enqueues when configured with password`() = runBlocking {
        pendingStore.setPendingDownloadIds(listOf("track-1"))
        every { serverConfigStore.initialize(force = false) } returns ServerConfig(
            url = "https://example.com",
            username = "u",
            password = "secret",
        )
        every {
            authHelper.buildStreamUrl(any(), any(), any(), any())
        } returns "https://example.com/stream?id=track-1"
        coEvery { downloadManager.enqueue(any(), any(), any(), any()) } just Runs
        coEvery { trackDao.markDownloadIntent(any()) } just Runs

        service.healPendingDownloadsAfterInit()

        coVerify { trackDao.markDownloadIntent("track-1") }
        coVerify {
            downloadManager.enqueue("track-1", "https://example.com/stream?id=track-1", 1, true)
        }
    }

    @Test
    fun `heal defers enqueue when password blank`() = runBlocking {
        pendingStore.setPendingDownloadIds(listOf("track-2"))
        every { serverConfigStore.initialize(force = false) } returns ServerConfig(
            url = "https://example.com",
            username = "u",
            password = "",
        )
        coEvery { trackDao.markDownloadIntent(any()) } just Runs

        service.healPendingDownloadsAfterInit()

        coVerify { trackDao.markDownloadIntent("track-2") }
        coVerify(exactly = 0) { downloadManager.enqueue(any(), any(), any(), any()) }
    }

    private fun writeBackupZip(
        includeSecrets: Boolean,
        secretsEnc: String?,
        prefs: String,
        downloadIds: List<String> = emptyList(),
    ): File {
        val manifest = BackupManifest(
            schemaVersion = 1,
            appVersion = "test",
            roomDbVersion = 1,
            createdAt = 1L,
            includeSecrets = includeSecrets,
            downloadedTrackIds = downloadIds,
        ).toJson().toString()
        val dbBytes = ByteArray(16) { 0 }
        val file = File(context.cacheDir, "ut-backup-${System.currentTimeMillis()}.zip")
        ZipOutputStream(file.outputStream()).use { zip ->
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
            zip.write(dbBytes)
            zip.closeEntry()
        }
        return file
    }
}
