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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        every { restarter.forceExitAfterDbSwap() } just Runs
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
        val zip = writeZip(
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
        verify(exactly = 0) { restarter.forceExitAfterDbSwap() }
    }

    @Test
    fun `missing secrets file when includeSecrets fails closed`() = runBlocking {
        val zip = writeZip(
            includeSecrets = true,
            secretsEnc = null,
            prefs = """{"server_url":"https://a","server_username":"u"}""",
        )
        val result = service.restoreFromUri(Uri.fromFile(zip), "pass")
        assertTrue(result is BackupRestoreResult.Failed)
        assertTrue((result as BackupRestoreResult.Failed).message.contains("secrets.enc"))
        verify(exactly = 0) { storage.putAll(any()) }
        verify(exactly = 0) { restarter.restart(any()) }
    }

    @Test
    fun `empty passphrase with secrets backup fails closed`() = runBlocking {
        val secrets = BackupPassphraseCrypto.encrypt("""{"server_password":"secret"}""", "right")
        val zip = writeZip(
            includeSecrets = true,
            secretsEnc = secrets,
            prefs = """{"server_url":"https://a"}""",
        )
        val result = service.restoreFromUri(Uri.fromFile(zip), null)
        assertTrue(result is BackupRestoreResult.Failed)
        assertTrue((result as BackupRestoreResult.Failed).message.contains("Passphrase", ignoreCase = true))
        verify(exactly = 0) { storage.putAll(any()) }
    }

    @Test
    fun `corrupt db bytes refused before mutations`() = runBlocking {
        val zip = File(context.cacheDir, "corrupt-${System.currentTimeMillis()}.zip")
        BackupTestFixtures.writeBackupZip(
            dest = zip,
            includeSecrets = false,
            secretsEnc = null,
            prefs = """{"server_url":"https://a"}""",
            roomDbVersion = 1,
            dbFile = File(context.cacheDir, "not-sqlite-${System.currentTimeMillis()}.db").also {
                it.writeBytes(ByteArray(64) { 9 })
            },
        )
        val result = service.restoreFromUri(Uri.fromFile(zip), null)
        assertTrue(result is BackupRestoreResult.Failed)
        assertTrue(
            (result as BackupRestoreResult.Failed).message.contains("SQLite", ignoreCase = true) ||
                result.message.contains("database", ignoreCase = true),
        )
        verify(exactly = 0) { storage.putAll(any()) }
        verify(exactly = 0) { restarter.restart(any()) }
    }

    @Test
    fun `ensureCanRestart failure skips mutations`() = runBlocking {
        every { restarter.ensureCanRestart(any()) } returns "Could not resolve launch intent for restart"
        val zip = writeZip(
            includeSecrets = false,
            secretsEnc = null,
            prefs = """{"server_url":"https://a","server_username":"u"}""",
        )
        val result = service.restoreFromUri(Uri.fromFile(zip), null)
        assertTrue(result is BackupRestoreResult.Failed)
        verify(exactly = 0) { storage.putAll(any()) }
        verify(exactly = 0) { storage.remove(any()) }
        verify(exactly = 0) { restarter.restart(any()) }
        assertFalse(pendingStore.hasPendingHeal())
    }

    @Test
    fun `restore without secrets clears secret keys then restarts`() = runBlocking {
        every { storage.get(SecureStorage.KEY_URL) } returns "https://a"
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "u"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "stale"
        val zip = writeZip(
            includeSecrets = false,
            secretsEnc = null,
            prefs = """{"server_url":"https://a","server_username":"u"}""",
            downloadIds = listOf("t1"),
        )
        val dbPath = context.getDatabasePath(ConfigBackupService.DB_NAME)
        dbPath.parentFile?.mkdirs()

        val result = service.restoreFromUri(Uri.fromFile(zip), null)
        assertTrue("expected Restarting, got $result", result is BackupRestoreResult.Restarting)
        verify { storage.remove(SecureStorage.KEY_PASSWORD) }
        verify { restarter.restart(context) }
        assertTrue(pendingStore.hasPendingHeal())
    }

    @Test
    fun `restore clears destination pref keys absent from backup`() = runBlocking {
        val zip = writeZip(
            includeSecrets = false,
            secretsEnc = null,
            prefs = """{"server_url":"https://a","server_username":"u"}""",
        )
        val dbPath = context.getDatabasePath(ConfigBackupService.DB_NAME)
        dbPath.parentFile?.mkdirs()

        val result = service.restoreFromUri(Uri.fromFile(zip), null)
        assertTrue("expected Restarting, got $result", result is BackupRestoreResult.Restarting)
        verify { storage.remove(SecureStorage.KEY_OFFLINE_MODE) }
        verify { storage.remove(SecureStorage.KEY_TYPO_DENSITY) }
    }

    @Test
    fun `restore applies cover_style_pack classic and anime`() = runBlocking {
        for (packId in listOf("classic", "anime", "noir")) {
            val captured = mutableListOf<Map<String, String>>()
            every { storage.putAll(any()) } answers {
                @Suppress("UNCHECKED_CAST")
                captured += firstArg<Map<String, String>>()
                true
            }
            val zip = writeZip(
                includeSecrets = false,
                secretsEnc = null,
                prefs = """{"server_url":"https://a","server_username":"u","cover_style_pack":"$packId"}""",
            )
            context.getDatabasePath(ConfigBackupService.DB_NAME).parentFile?.mkdirs()

            val result = service.restoreFromUri(Uri.fromFile(zip), null)
            assertTrue("expected Restarting for $packId, got $result", result is BackupRestoreResult.Restarting)
            assertTrue(
                "putAll should include cover_style_pack=$packId",
                captured.any { it[SecureStorage.KEY_COVER_STYLE_PACK] == packId },
            )
        }
    }

    @Test
    fun `prefs apply failure before swap rolls back and skips restart`() = runBlocking {
        every { storage.putAll(any()) } throws IllegalStateException("prefs write failed")
        val zip = writeZip(
            includeSecrets = false,
            secretsEnc = null,
            prefs = """{"server_url":"https://restored"}""",
        )

        val result = service.restoreFromUri(Uri.fromFile(zip), null)
        assertTrue(result is BackupRestoreResult.Failed)
        verify(exactly = 0) { restarter.restart(any()) }
        verify(exactly = 0) { restarter.forceExitAfterDbSwap() }
        assertFalse(pendingStore.hasPendingHeal())
    }

    @Test
    fun `failed restore after EQ apply rolls back equalizer prefs`() = runBlocking {
        val eqPrefs = context.getSharedPreferences(
            BackupKeys.EQUALIZER_PREFS_NAME,
            android.content.Context.MODE_PRIVATE,
        )
        eqPrefs.edit().clear().putFloat("preamp", -4f).putBoolean("enabled", true).commit()
        var initializeCalls = 0
        every { serverConfigStore.initialize(any()) } answers {
            initializeCalls++
            if (initializeCalls == 1) {
                // EQ apply runs before the first server init.
                assertEquals(6f, eqPrefs.getFloat("preamp", 0f), 0.001f)
                throw IllegalStateException("server init failed")
            }
            // Rollback re-inits after restoring the snapshot.
            assertEquals(-4f, eqPrefs.getFloat("preamp", 0f), 0.001f)
            ServerConfig(url = "https://example.com", username = "u", password = "p")
        }
        val zip = writeZip(
            includeSecrets = false,
            secretsEnc = null,
            prefs = """{"server_url":"https://restored"}""",
            extraEntries = mapOf(
                BackupKeys.ENTRY_EQUALIZER to
                    """{"enabled":true,"preamp":6.0,"bands":"1,0,0,0,0,0,0,0,0,0"}"""
                        .toByteArray(),
            ),
        )

        val result = service.restoreFromUri(Uri.fromFile(zip), null)
        assertTrue(result is BackupRestoreResult.Failed)
        verify(exactly = 0) { restarter.restart(any()) }
        assertEquals(-4f, eqPrefs.getFloat("preamp", 0f), 0.001f)
        assertTrue(eqPrefs.getBoolean("enabled", false))
    }

    @Test
    fun `restart failure after swap forces process exit`() = runBlocking {
        every { restarter.restart(any()) } returns "startActivity blocked"
        every { db.close() } just Runs
        val zip = writeZip(
            includeSecrets = false,
            secretsEnc = null,
            prefs = """{"server_url":"https://a"}""",
            downloadIds = listOf("t1"),
        )
        context.getDatabasePath(ConfigBackupService.DB_NAME).parentFile?.mkdirs()

        val result = service.restoreFromUri(Uri.fromFile(zip), null)
        assertTrue(result is BackupRestoreResult.Failed)
        verify { restarter.restart(context) }
        verify { restarter.forceExitAfterDbSwap() }
    }

    @Test
    fun `heal enqueues when configured with password and clears pending`() = runBlocking {
        pendingStore.setPendingDownloadIds(listOf("track-1"))
        every { serverConfigStore.initialize(force = false) } returns ServerConfig(
            url = "https://example.com",
            username = "u",
            password = "secret",
        )
        every {
            authHelper.buildStreamUrl(any(), any(), any(), any(), maxBitRate = any())
        } returns "https://example.com/stream?id=track-1"
        coEvery { downloadManager.requestDownload(any(), any(), any()) } returns DownloadManager.RequestResult.QUEUED
        coEvery { trackDao.markDownloadIntent(any()) } just Runs

        service.healPendingDownloadsAfterInit()

        coVerify { trackDao.markDownloadIntent("track-1") }
        coVerify {
            downloadManager.requestDownload("track-1", "https://example.com/stream?id=track-1", any())
        }
        assertFalse(pendingStore.hasPendingHeal())
    }

    @Test
    fun `heal defers enqueue and retains pending when password blank`() = runBlocking {
        pendingStore.setPendingDownloadIds(listOf("track-2"))
        every { serverConfigStore.initialize(force = false) } returns ServerConfig(
            url = "https://example.com",
            username = "u",
            password = "",
        )
        coEvery { trackDao.markDownloadIntent(any()) } just Runs

        service.healPendingDownloadsAfterInit()

        coVerify { trackDao.markDownloadIntent("track-2") }
        coVerify(exactly = 0) { downloadManager.requestDownload(any(), any(), any()) }
        assertTrue(pendingStore.hasPendingHeal())
        assertTrue(pendingStore.peekPendingDownloadIds() == listOf("track-2"))
    }

    @Test
    fun `heal with Original quality omits maxBitRate and passes level`() = runBlocking {
        pendingStore.setPendingDownloadIds(listOf("track-3"))
        every { storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "original"
        every { serverConfigStore.initialize(force = false) } returns ServerConfig(
            url = "https://example.com",
            username = "u",
            password = "secret",
        )
        every {
            authHelper.buildStreamUrl(any(), any(), any(), any(), maxBitRate = null)
        } returns "https://example.com/rest/stream?id=track-3"
        coEvery { downloadManager.requestDownload(any(), any(), any()) } returns DownloadManager.RequestResult.QUEUED
        coEvery { trackDao.markDownloadIntent(any()) } just Runs

        service.healPendingDownloadsAfterInit()

        verify {
            authHelper.buildStreamUrl(
                "https://example.com",
                "track-3",
                "u",
                "secret",
                maxBitRate = null,
            )
        }
        coVerify {
            downloadManager.requestDownload(
                "track-3",
                "https://example.com/rest/stream?id=track-3",
                com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.ORIGINAL,
            )
        }
        assertFalse(pendingStore.hasPendingHeal())
    }

    @Test
    fun `heal with SAVER quality passes 96 kbps limit`() = runBlocking {
        pendingStore.setPendingDownloadIds(listOf("track-4"))
        every { storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "saver"
        every { serverConfigStore.initialize(force = false) } returns ServerConfig(
            url = "https://example.com",
            username = "u",
            password = "secret",
        )
        every {
            authHelper.buildStreamUrl(any(), any(), any(), any(), maxBitRate = 96)
        } returns "https://example.com/rest/stream?id=track-4&maxBitRate=96"
        coEvery { downloadManager.requestDownload(any(), any(), any()) } returns DownloadManager.RequestResult.QUEUED
        coEvery { trackDao.markDownloadIntent(any()) } just Runs

        service.healPendingDownloadsAfterInit()

        verify {
            authHelper.buildStreamUrl(
                "https://example.com",
                "track-4",
                "u",
                "secret",
                maxBitRate = 96,
            )
        }
        coVerify {
            downloadManager.requestDownload(
                "track-4",
                "https://example.com/rest/stream?id=track-4&maxBitRate=96",
                com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.SAVER,
            )
        }
    }

    private fun writeZip(
        includeSecrets: Boolean,
        secretsEnc: String?,
        prefs: String,
        downloadIds: List<String> = emptyList(),
        extraEntries: Map<String, ByteArray> = emptyMap(),
    ): File {
        val file = File(context.cacheDir, "ut-backup-${System.currentTimeMillis()}.zip")
        return BackupTestFixtures.writeBackupZip(
            dest = file,
            includeSecrets = includeSecrets,
            secretsEnc = secretsEnc,
            prefs = prefs,
            downloadIds = downloadIds,
            roomDbVersion = 1,
            extraEntries = extraEntries,
        )
    }
}
