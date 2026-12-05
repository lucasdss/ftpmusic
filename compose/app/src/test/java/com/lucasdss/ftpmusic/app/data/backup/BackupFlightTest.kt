package com.lucasdss.ftpmusic.app.data.backup

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.db.AppDatabase
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.ServerConfigStore
import com.lucasdss.ftpmusic.app.playback.CastPreferences
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackupFlightTest {
    private lateinit var context: Application
    private val storage: SecureStorage = mockk(relaxed = true)
    private val restarter: BackupProcessRestarter = mockk(relaxed = true)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun secondCallerGetsNull() = runBlocking {
        val flight = BackupFlight()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = async(Dispatchers.Default) {
            flight.tryWithLock {
                entered.complete(Unit)
                release.await()
                "export"
            }
        }
        try {
            withTimeout(5_000) {
                entered.await()
                var ran = false
                val second = flight.tryWithLock {
                    ran = true
                    "blocked"
                }
                assertNull(second)
                assertFalse(ran)

                val restore = restoreService(flight)
                val result = restore.restoreFromUri(Uri.parse("content://ftpmusic/backup-held"), null)
                assertEquals(BackupRestoreResult.Failed(ConfigBackupService.MSG_BUSY), result)
                verify(exactly = 0) { storage.putAll(any()) }
                verify(exactly = 0) { storage.remove(any()) }
                verify(exactly = 0) { restarter.restart(any()) }
                verify(exactly = 0) { restarter.forceExitAfterDbSwap() }

                val dest = File(context.cacheDir, "flight-held.zip")
                dest.delete()
                val exportResult = exportService(flight).exportToFile(
                    dest = dest,
                    includeSecrets = false,
                    passphrase = null,
                )
                assertEquals(BackupExportResult.Busy, exportResult)
                assertFalse(dest.exists())

                release.complete(Unit)
                assertEquals("export", holder.await())
            }
        } finally {
            if (!release.isCompleted) release.complete(Unit)
            runCatching { holder.join() }
        }
    }

    private fun restoreService(flight: BackupFlight) = ConfigRestoreService(
        context = context,
        storage = storage,
        castPreferences = mockk(relaxed = true),
        db = mockk<AppDatabase>(relaxed = true),
        trackDao = mockk<TrackDao>(relaxed = true),
        pendingStore = mockk(relaxed = true),
        downloadManager = mockk<DownloadManager>(relaxed = true),
        authHelper = mockk<SubsonicAuthHelper>(relaxed = true),
        serverConfigStore = mockk<ServerConfigStore>(relaxed = true),
        processRestarter = restarter,
        flight = flight,
    )

    private fun exportService(flight: BackupFlight) = ConfigBackupService(
        context = context,
        storage = storage,
        castPreferences = mockk<CastPreferences>(relaxed = true),
        db = mockk(relaxed = true),
        flight = flight,
    )
}
