package com.lucasdss.ftpmusic.app.data.cache

import androidx.media3.datasource.cache.SimpleCache
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.repository.WaveformRepository
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.just
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Robolectric required: SimpleCache depends on android.util internals
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class CacheServiceIntegrationTest {

    private val trackDao: TrackDao = mockk(relaxed = true)
    private val tempDir = File(System.getProperty("java.io.tmpdir"), "ftpmusic-test-int-${System.nanoTime()}")

    // Quota sized above one fake-audio payload but below two.
    private val chunk = fakeAudioBytes(6_000)
    private val evictor = AdjustableCacheEvictor { 10_000L }

    @Suppress("DEPRECATION")
    private val simpleCache = SimpleCache(tempDir.apply { mkdirs() }, evictor)
    private val service =
        CacheService(trackDao, mockk<WaveformRepository>(relaxed = true), tempDir, simpleCache, evictor, mockk(relaxed = true))

    @After
    fun tearDown() {
        try {
            simpleCache.release()
        } catch (_: Exception) {
        }
        tempDir.deleteRecursively()
        File(tempDir.parentFile, "${tempDir.name}_tmp").deleteRecursively()
    }

    @Test
    fun `LRU eviction triggered when quota exceeded`() = runTest {
        coEvery { trackDao.getTrack(any()) } returns null
        coEvery { trackDao.upsert(any()) } just Runs

        service.writeCachedTrack("tr-1", chunk)
        service.writeCachedTrack("tr-2", chunk)

        // 12000B > 10000B quota — oldest (tr-1) evicted, newest kept
        assertFalse(service.isStoredInCache("tr-1"))
        assertTrue(service.isStoredInCache("tr-2"))
        assertTrue(service.getTotalBytes() <= 10_000L)
    }

    @Test
    fun `downloads are never evicted`() = runTest {
        coEvery { trackDao.getTrack(any()) } returns null
        coEvery { trackDao.upsert(any()) } just Runs

        service.writeCachedTrack("dl-1", chunk, isDownload = true)
        service.writeCachedTrack("tr-2", chunk)
        service.writeCachedTrack("tr-3", chunk)

        // Pinned download survives even though total exceeds quota
        assertTrue(service.isStoredInCache("dl-1"))
        // Auto-cache LRU still applies to unpinned entries
        assertFalse(service.isStoredInCache("tr-2"))
        assertTrue(service.isStoredInCache("tr-3"))
    }

    @Test
    fun `getDownloadBytes tracks download bytes from unified cache`() = runTest {
        coEvery { trackDao.getTrack(any()) } returns null
        coEvery { trackDao.upsert(any()) } just Runs

        val data = fakeAudioBytes(5_000)
        service.writeCachedTrack("dl-1", data, isDownload = true)
        assertEquals(5_000L, service.getDownloadBytes())
        assertEquals(0L, service.getAutoCacheBytes())
    }

    @Test
    fun `evictor refresh applies a smaller limit immediately`() = runTest {
        coEvery { trackDao.getTrack(any()) } returns null
        coEvery { trackDao.upsert(any()) } just Runs

        var quota = 12_000L
        val localDir = File(System.getProperty("java.io.tmpdir"), "ftpmusic-test-refresh-${System.nanoTime()}")
        val localEvictor = AdjustableCacheEvictor { quota }

        @Suppress("DEPRECATION")
        val localCache = SimpleCache(localDir.apply { mkdirs() }, localEvictor)
        val localService =
            CacheService(trackDao, mockk<WaveformRepository>(relaxed = true), localDir, localCache, localEvictor, mockk(relaxed = true))
        try {
            val piece = fakeAudioBytes(5_000)
            localService.writeCachedTrack("a", piece)
            localService.writeCachedTrack("b", piece)
            assertTrue(localService.isStoredInCache("a"))
            assertTrue(localService.isStoredInCache("b"))

            quota = 5_500L
            localEvictor.refresh()

            // Oldest entry evicted to satisfy the new limit
            assertFalse(localService.isStoredInCache("a"))
            assertTrue(localService.isStoredInCache("b"))
        } finally {
            try {
                localCache.release()
            } catch (_: Exception) {
            }
            localDir.deleteRecursively()
            File(localDir.parentFile, "${localDir.name}_tmp").deleteRecursively()
        }
    }
}
