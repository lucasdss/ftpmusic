package com.lucasdss.ftpmusic.app.data.cache

import com.lucasdss.ftpmusic.app.data.db.CacheQueueDao
import com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * ADR-0197: promote-vs-refetch matrix for [DownloadManager.requestDownload],
 * re-download primitive ([DownloadManager.redownloadAll]), path classifier and
 * metric lines (no URLs/titles).
 */
class DownloadQualityFlowTest {

    private val dao: CacheQueueDao = mockk(relaxed = true)
    private val cacheService: CacheService = mockk(relaxed = true)
    private val trackDao: TrackDao = mockk(relaxed = true)
    private val storage: SecureStorage = mockk(relaxed = true)
    private val context: android.content.Context = mockk(relaxed = true)

    private lateinit var manager: DownloadManager

    @Before
    fun setUp() {
        DiagnosticLog.clear()
        every { storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "original"
        coEvery { dao.getByTrackId(any()) } returns null
        coEvery { trackDao.getTrack(any()) } returns null
        manager = DownloadManager(
            dao,
            cacheService,
            mockk<OfflineModeManager>(relaxed = true),
            context,
            trackDao,
            storage,
            SubsonicAuthHelper(),
        )
    }

    private fun snap() = DiagnosticLog.snapshot(context, offline = false, reachable = true)

    // ── requestDownload matrix ─────────────────────────────────────────────

    @Test
    fun `completed playable download is a no-op already promoted`() = runTest {
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1", title = "T", isDownloaded = true, downloadQuality = "saver",
        )
        coEvery { cacheService.isPlayableCached("t1") } returns true

        val result = manager.requestDownload("t1", "http://s/rest/stream?id=t1&maxBitRate=96", DownloadQuality.SAVER)

        assertEquals(DownloadManager.RequestResult.PROMOTED, result)
        coVerify(exactly = 0) { dao.insertIgnore(any()) }
        coVerify(exactly = 0) { dao.resetForDownload(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { cacheService.promoteToDownload(any(), any()) }
        val log = snap()
        assertTrue(log.contains("metric=download_promote trackId=t1 stored=saver requested=saver result=already"))
        assertFalse(log.contains("http"))
    }

    @Test
    fun `completed downloaded row without playable span falls through and re-queues`() = runTest {
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1", title = "T", isDownloaded = true, downloadQuality = "high",
        )
        coEvery { cacheService.isPlayableCached("t1") } returns false
        coEvery { cacheService.promoteToDownload(any(), any()) } returns false
        val queueRow = CacheQueueItemEntity(
            id = 5, trackId = "t1", remoteUrl = "http://old", status = "completed",
            priority = 1, isDownload = true, requestedQuality = "high",
        )
        coEvery { dao.getByTrackId("t1") } returns queueRow
        // Simulate the reset side-effect so the final lookup sees a pending row.
        coEvery { dao.resetForDownload(5, 1, "original", "http://new?id=t1", any()) } answers {
            coEvery { dao.getByTrackId("t1") } returns queueRow.copy(
                status = "pending",
                requestedQuality = "original",
                remoteUrl = "http://new?id=t1",
            )
            Unit
        }

        val result = manager.requestDownload("t1", "http://new?id=t1", DownloadQuality.ORIGINAL)

        // requestDownload allowRefetch path falls straight through to resetForDownload.
        assertEquals(DownloadManager.RequestResult.QUEUED, result)
        coVerify {
            dao.resetForDownload(5, 1, "original", "http://new?id=t1", any())
        }
        coVerify(exactly = 0) { cacheService.promoteToDownload(any(), any()) }
    }

    @Test
    fun `completed download still queued returns QUEUED not PROMOTED`() = runTest {
        // A track flagged downloaded but whose queue row is still pending
        // (e.g. worker in flight / backup intent) must not claim PROMOTED.
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1", title = "T", isDownloaded = true, downloadQuality = "high",
        )
        coEvery { cacheService.isPlayableCached("t1") } returns false
        coEvery { dao.getByTrackId("t1") } returns CacheQueueItemEntity(
            id = 6, trackId = "t1", remoteUrl = "http://old", status = "pending",
            priority = 1, isDownload = true, requestedQuality = "high",
        )

        val result = manager.requestDownload("t1", "http://new?id=t1", DownloadQuality.ORIGINAL)

        assertEquals(DownloadManager.RequestResult.QUEUED, result)
        coVerify { dao.updateRequestedQuality(6, "original") }
        coVerify(exactly = 0) { dao.resetForDownload(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `auto-cache stored high requested standard promotes without enqueue`() = runTest {
        coEvery { trackDao.getTrack("a1") } returns TrackEntity(
            id = "a1", title = "T", isAutoCached = true, downloadQuality = "high",
        )
        coEvery { cacheService.promoteToDownload("a1", level = "standard") } returns true
        coEvery { dao.getByTrackId("a1") } returns CacheQueueItemEntity(
            id = 7, trackId = "a1", remoteUrl = "http://old", status = "completed",
            priority = 2, isDownload = false, requestedQuality = "high",
        )

        val result = manager.requestDownload("a1", "http://s/rest/stream?id=a1&maxBitRate=160", DownloadQuality.STANDARD)

        assertEquals(DownloadManager.RequestResult.PROMOTED, result)
        coVerify { cacheService.promoteToDownload("a1", level = "standard") }
        coVerify { dao.markAsDownload(7) }
        coVerify { dao.updateRequestedQuality(7, "standard") }
        coVerify(exactly = 0) { dao.insertIgnore(any()) }
        coVerify(exactly = 0) { dao.resetForDownload(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { dao.updateStatus(any(), "pending") }
        assertTrue(
            snap().contains("metric=download_promote trackId=a1 stored=high requested=standard result=promoted"),
        )
    }

    @Test
    fun `auto-cache stored high requested original refetches at original`() = runTest {
        coEvery { trackDao.getTrack("a1") } returns TrackEntity(
            id = "a1", title = "T", isAutoCached = true, downloadQuality = "high",
        )
        coEvery { cacheService.promoteToDownload(any(), any()) } returns false
        coEvery { dao.getByTrackId("a1") } returns CacheQueueItemEntity(
            id = 7, trackId = "a1", remoteUrl = "http://old", status = "completed",
            priority = 1, isDownload = false, requestedQuality = "high",
        )

        val url = "http://s/rest/stream?id=a1"
        val result = manager.requestDownload("a1", url, DownloadQuality.ORIGINAL)

        assertEquals(DownloadManager.RequestResult.QUEUED, result)
        coVerify(exactly = 0) { cacheService.promoteToDownload(any(), any()) }
        coVerify { dao.resetForDownload(7, 1, "original", url, any()) }
        coVerify(exactly = 0) { dao.insertIgnore(any()) }
        assertTrue(
            snap().contains("metric=download_promote trackId=a1 stored=high requested=original result=refetch"),
        )
        assertFalse(snap().contains("http"))
    }

    @Test
    fun `auto-cache stored high requested original promotes when promote succeeds`() = runTest {
        // satisfies=false → re-fetch path; promoteToDownload must not be called.
        coEvery { trackDao.getTrack("a1") } returns TrackEntity(
            id = "a1", title = "T", isAutoCached = true, downloadQuality = "high",
        )
        coEvery { cacheService.promoteToDownload(any(), any()) } returns true
        coEvery { dao.getByTrackId("a1") } returns CacheQueueItemEntity(
            id = 8, trackId = "a1", remoteUrl = "u", status = "completed", priority = 1, isDownload = true,
        )

        val result = manager.requestDownload("a1", "http://x", DownloadQuality.ORIGINAL)

        assertEquals(DownloadManager.RequestResult.QUEUED, result)
        coVerify(exactly = 0) { cacheService.promoteToDownload(any(), any()) }
        coVerify { dao.resetForDownload(8, 1, "original", "http://x", any()) }
    }

    @Test
    fun `auto-cache stored null requested original refetches even when promote would succeed`() = runTest {
        coEvery { trackDao.getTrack("a1") } returns TrackEntity(
            id = "a1", title = "T", isAutoCached = true, downloadQuality = null,
        )
        // Null/unknown stored level is the stream baseline High (rank 3), which
        // does NOT satisfy Original (rank 4). Promote must not be attempted.
        coEvery { cacheService.promoteToDownload(any(), any()) } returns true
        coEvery { cacheService.isPlayableCached(any()) } returns true
        val queueRow = CacheQueueItemEntity(
            id = 9, trackId = "a1", remoteUrl = "u", status = "completed", priority = 1, isDownload = false,
        )
        coEvery { dao.getByTrackId("a1") } returns queueRow
        coEvery { dao.resetForDownload(9, 1, "original", "http://x", any()) } answers {
            coEvery { dao.getByTrackId("a1") } returns queueRow.copy(status = "pending", isDownload = true)
            Unit
        }

        val result = manager.requestDownload("a1", "http://x", DownloadQuality.ORIGINAL)

        assertEquals(DownloadManager.RequestResult.QUEUED, result)
        coVerify(exactly = 0) { cacheService.promoteToDownload(any(), any()) }
        coVerify { dao.resetForDownload(9, 1, "original", "http://x", any()) }
        coVerify(exactly = 0) { dao.insertIgnore(any()) }
        assertTrue(
            snap().contains("metric=download_promote trackId=a1 stored=unknown requested=original result=refetch"),
        )
        assertFalse(snap().contains("http"))
    }

    @Test
    fun `auto-cache stored invalid key requested original refetches`() = runTest {
        coEvery { trackDao.getTrack("a1") } returns TrackEntity(
            id = "a1", title = "T", isAutoCached = true, downloadQuality = "bogus",
        )
        coEvery { cacheService.promoteToDownload(any(), any()) } returns true
        coEvery { dao.getByTrackId("a1") } returns CacheQueueItemEntity(
            id = 9, trackId = "a1", remoteUrl = "u", status = "completed", priority = 1, isDownload = false,
        )

        val result = manager.requestDownload("a1", "http://x", DownloadQuality.ORIGINAL)

        assertEquals(DownloadManager.RequestResult.QUEUED, result)
        coVerify(exactly = 0) { cacheService.promoteToDownload(any(), any()) }
        coVerify { dao.resetForDownload(9, 1, "original", "http://x", any()) }
    }

    @Test
    fun `stream-only span with null quality promotes for high and refetches original`() = runTest {
        coEvery { trackDao.getTrack("s1") } returns TrackEntity(
            id = "s1", title = "T", isAutoCached = false, isDownloaded = false, downloadQuality = null,
        )
        coEvery { cacheService.isPlayableCached("s1") } returns true
        coEvery { cacheService.promoteToDownload("s1", level = "high") } returns true
        coEvery { dao.getByTrackId("s1") } returns null

        val high = manager.requestDownload("s1", "http://x&maxBitRate=320", DownloadQuality.HIGH)
        assertEquals(DownloadManager.RequestResult.PROMOTED, high)
        coVerify { cacheService.promoteToDownload("s1", level = "high") }

        coEvery { cacheService.promoteToDownload("s1", level = "original") } returns true
        val original = manager.requestDownload("s1", "http://x", DownloadQuality.ORIGINAL)
        assertEquals(DownloadManager.RequestResult.QUEUED, original)
        coVerify(exactly = 0) { cacheService.promoteToDownload("s1", level = "original") }
    }

    @Test
    fun `auto-cache stored null requested high promotes as stream baseline`() = runTest {
        coEvery { trackDao.getTrack("a1") } returns TrackEntity(
            id = "a1", title = "T", isAutoCached = true, downloadQuality = null,
        )
        coEvery { cacheService.promoteToDownload("a1", level = "high") } returns true
        coEvery { dao.getByTrackId("a1") } returns null

        val result = manager.requestDownload("a1", "http://x", DownloadQuality.HIGH)

        assertEquals(DownloadManager.RequestResult.PROMOTED, result)
        coVerify { cacheService.promoteToDownload("a1", level = "high") }
        coVerify(exactly = 0) { dao.markAsDownload(any()) }
        coVerify(exactly = 0) { dao.insertIgnore(any()) }
        assertTrue(
            snap().contains("metric=download_promote trackId=a1 stored=unknown requested=high result=promoted"),
        )
    }

    @Test
    fun `auto-cache stored legacy unknown key requested saver promotes`() = runTest {
        coEvery { trackDao.getTrack("a1") } returns TrackEntity(
            id = "a1", title = "T", isAutoCached = true, downloadQuality = "bogus",
        )
        coEvery { cacheService.promoteToDownload("a1", level = "saver") } returns true

        val result = manager.requestDownload("a1", "http://x", DownloadQuality.SAVER)

        assertEquals(DownloadManager.RequestResult.PROMOTED, result)
        coVerify { cacheService.promoteToDownload("a1", level = "saver") }
    }

    @Test
    fun `auto-cache stored original requested high promotes`() = runTest {
        coEvery { trackDao.getTrack("a1") } returns TrackEntity(
            id = "a1", title = "T", isAutoCached = true, downloadQuality = "original",
        )
        coEvery { cacheService.promoteToDownload("a1", level = "high") } returns true

        val result = manager.requestDownload("a1", "http://x", DownloadQuality.HIGH)

        assertEquals(DownloadManager.RequestResult.PROMOTED, result)
        coVerify { cacheService.promoteToDownload("a1", level = "high") }
    }

    @Test
    fun `auto-cache promote fails (evicted) falls back to refetch enqueue`() = runTest {
        coEvery { trackDao.getTrack("a1") } returns TrackEntity(
            id = "a1", title = "T", isAutoCached = true, downloadQuality = "original",
        )
        coEvery { cacheService.promoteToDownload("a1", level = "saver") } returns false
        coEvery { dao.getByTrackId("a1") } returns null
        coEvery { dao.insertIgnore(any()) } returns 11

        val result = manager.requestDownload("a1", "http://x", DownloadQuality.SAVER)

        assertEquals(DownloadManager.RequestResult.QUEUED, result)
        coVerify {
            dao.insertIgnore(
                match {
                    it.trackId == "a1" && it.priority == 1 && it.isDownload &&
                        it.requestedQuality == "saver" && it.remoteUrl == "http://x"
                },
            )
        }
        assertTrue(
            snap().contains("metric=download_promote trackId=a1 stored=original requested=saver result=refetch"),
        )
    }

    @Test
    fun `plain miss enqueues priority 1 download at requested quality`() = runTest {
        coEvery { dao.getByTrackId("m1") } returns null
        coEvery { dao.insertIgnore(any()) } returns 1

        val result = manager.requestDownload("m1", "http://s/rest/stream?id=m1&maxBitRate=96", DownloadQuality.SAVER)

        assertEquals(DownloadManager.RequestResult.QUEUED, result)
        coVerify {
            dao.insertIgnore(
                match {
                    it.trackId == "m1" && it.priority == 1 && it.isDownload &&
                        it.requestedQuality == "saver"
                },
            )
        }
        coVerify(exactly = 0) { cacheService.promoteToDownload(any(), any()) }
    }

    @Test
    fun `default quality comes from storage and unknown storage falls back to original`() = runTest {
        every { storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "saver"
        assertEquals(DownloadQuality.SAVER, manager.currentQuality())

        every { storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY) } returns null
        assertEquals(DownloadQuality.ORIGINAL, manager.currentQuality())

        every { storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "nonsense"
        assertEquals(DownloadQuality.ORIGINAL, manager.currentQuality())
    }

    @Test
    fun `enqueue dedup keeps first requested quality for auto-cache prefetch`() = runTest {
        coEvery { dao.getByTrackId("d1") } returns CacheQueueItemEntity(
            id = 3, trackId = "d1", remoteUrl = "http://x", status = "pending",
            priority = 2, isDownload = false, requestedQuality = "high",
        )

        manager.enqueue("d1", "http://x", priority = 2, isDownload = false)

        coVerify(exactly = 0) { dao.updateRequestedQuality(any(), any()) }
    }

    @Test
    fun `enqueue pending row upgraded to download updates requested quality`() = runTest {
        coEvery { dao.getByTrackId("d1") } returns CacheQueueItemEntity(
            id = 3, trackId = "d1", remoteUrl = "http://x", status = "pending",
            priority = 0, isDownload = false, requestedQuality = "high",
        )

        manager.enqueue("d1", "http://x&maxBitRate=96", priority = 0, isDownload = true, requestedQuality = "saver")

        coVerify { dao.markAsDownload(3) }
        coVerify { dao.updateRequestedQuality(3, "saver") }
        coVerify { dao.updateRemoteUrl(3, "http://x&maxBitRate=96") }
    }

    @Test
    fun `enqueue pending download at different quality rewrites URL together`() = runTest {
        coEvery { dao.getByTrackId("d1") } returns CacheQueueItemEntity(
            id = 4, trackId = "d1", remoteUrl = "http://old?id=d1&maxBitRate=320", status = "pending",
            priority = 1, isDownload = true, requestedQuality = "high",
        )

        manager.enqueue("d1", "http://new?id=d1", priority = 1, isDownload = true, requestedQuality = "original")

        coVerify { dao.updateRequestedQuality(4, "original") }
        coVerify { dao.updateRemoteUrl(4, "http://new?id=d1") }
    }

    @Test
    fun `enqueue pending download at same quality does not rewrite requested quality`() = runTest {
        coEvery { dao.getByTrackId("d1") } returns CacheQueueItemEntity(
            id = 3, trackId = "d1", remoteUrl = "http://x", status = "pending",
            priority = 1, isDownload = true, requestedQuality = "saver",
        )

        manager.enqueue("d1", "http://x", priority = 1, isDownload = true, requestedQuality = "saver")

        coVerify(exactly = 0) { dao.updateRequestedQuality(any(), any()) }
        coVerify(exactly = 0) { dao.markAsDownload(any()) }
    }

    @Test
    fun `enqueue inserts auto-cache prefetch with high baseline quality`() = runTest {
        coEvery { dao.getByTrackId("d2") } returns null
        coEvery { dao.insertIgnore(any()) } returns 2

        manager.enqueue("d2", "http://x", priority = 2)

        coVerify {
            dao.insertIgnore(match { it.trackId == "d2" && it.requestedQuality == "high" && !it.isDownload })
        }
    }

    @Test
    fun `enqueue inserts explicit download with storage quality by default`() = runTest {
        every { storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "standard"
        coEvery { dao.getByTrackId("d3") } returns null
        coEvery { dao.insertIgnore(any()) } returns 3

        manager.enqueue("d3", "http://x", priority = 1, isDownload = true)

        coVerify {
            dao.insertIgnore(match { it.trackId == "d3" && it.requestedQuality == "standard" && it.isDownload })
        }
    }

    // ── redownloadAll / redownload ─────────────────────────────────────────

    @Test
    fun `redownloadAll resets existing rows with quality URL and logs started`() = runTest {
        DynamicBaseUrl.url = "https://music.example/"
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "alice"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "secret"
        coEvery { dao.getByTrackId("r1") } returns CacheQueueItemEntity(
            id = 21, trackId = "r1", remoteUrl = "http://old", status = "completed",
            priority = 1, isDownload = true, requestedQuality = "saver", createdAt = 1L,
        )
        coEvery { dao.getByTrackId("r2") } returns null
        val urlSlot = slot<String>()
        coEvery { dao.resetForDownload(21, 1, "original", capture(urlSlot), any()) } returns Unit

        manager.redownloadAll(listOf("r1", "r2"), DownloadQuality.ORIGINAL)

        coVerify(exactly = 1) { dao.resetForDownload(21, 1, "original", any(), any()) }
        val resetUrl = urlSlot.captured
        assertTrue(resetUrl.startsWith("https://music.example/rest/stream?id=r1"))
        assertFalse(resetUrl.contains("maxBitRate"))
        assertFalse(resetUrl.contains("format="))
        assertTrue(resetUrl.contains("u=alice"))

        coVerify {
            dao.insertIgnore(
                match {
                    it.trackId == "r2" && it.priority == 1 && it.isDownload &&
                        it.requestedQuality == "original" &&
                        it.remoteUrl.startsWith("https://music.example/rest/stream?id=r2") &&
                        !it.remoteUrl.contains("maxBitRate")
                },
            )
        }
        // Tracks are never written by the re-download primitive.
        coVerify(exactly = 0) { trackDao.upsert(any()) }
        coVerify(exactly = 0) { trackDao.markCachedAsDownload(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { trackDao.markCachedAsAuto(any(), any(), any(), any(), any(), any()) }

        val log = snap()
        assertTrue(log.contains("metric=download_redownload started=2 requested=original"))
        assertTrue(log.contains("metric=download_redownload trackId=r1 requested=original"))
        assertTrue(log.contains("metric=download_redownload trackId=r2 requested=original"))
        assertFalse(log.contains("https://"))
        assertFalse(log.contains("secret"))
    }

    @Test
    fun `redownloadAll uses maxBitRate for capped levels`() = runTest {
        DynamicBaseUrl.url = "https://music.example"
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "alice"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "secret"
        coEvery { dao.getByTrackId("r1") } returns CacheQueueItemEntity(
            id = 1, trackId = "r1", remoteUrl = "u", status = "completed", priority = 1, isDownload = true,
        )
        val urlSlot = slot<String>()
        coEvery { dao.resetForDownload(1, 1, "saver", capture(urlSlot), any()) } returns Unit

        manager.redownloadAll(listOf("r1"), DownloadQuality.SAVER)

        coVerify(exactly = 1) { dao.resetForDownload(1, 1, "saver", any(), any()) }
        assertTrue(urlSlot.captured.contains("maxBitRate=96"))
    }

    @Test
    fun `redownloadAll is a no-op for empty ids`() = runTest {
        manager.redownloadAll(emptyList(), DownloadQuality.HIGH)
        coVerify(exactly = 0) { dao.resetForDownload(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { dao.insertIgnore(any()) }
        assertFalse(snap().contains("download_redownload"))
    }

    @Test
    fun `redownload missing storage creds still resets with blank auth`() = runTest {
        DynamicBaseUrl.url = "https://music.example"
        every { storage.get(any()) } returns null
        coEvery { dao.getByTrackId("r1") } returns CacheQueueItemEntity(
            id = 2, trackId = "r1", remoteUrl = "u", status = "completed", priority = 1, isDownload = true,
        )
        val urlSlot = slot<String>()
        coEvery { dao.resetForDownload(2, 1, "high", capture(urlSlot), any()) } returns Unit

        manager.redownloadAll(listOf("r1"), DownloadQuality.HIGH)

        coVerify(exactly = 1) { dao.resetForDownload(2, 1, "high", any(), any()) }
        assertTrue(urlSlot.captured.contains("maxBitRate=320"))
        assertTrue(urlSlot.captured.contains("u=&t="))
    }

    // ── classifyDownloadPath ───────────────────────────────────────────────

    @Test
    fun `classifyDownloadPath matrix`() {
        assertEquals("redownload", manager.classifyDownloadPath(isDownload = true, wasDownloaded = true, wasAutoCached = false))
        assertEquals("redownload", manager.classifyDownloadPath(isDownload = true, wasDownloaded = true, wasAutoCached = true))
        assertEquals("refetch", manager.classifyDownloadPath(isDownload = true, wasDownloaded = false, wasAutoCached = true))
        assertEquals("download", manager.classifyDownloadPath(isDownload = true, wasDownloaded = false, wasAutoCached = false))
        assertEquals("download", manager.classifyDownloadPath(isDownload = false, wasDownloaded = false, wasAutoCached = false))
        assertEquals("download", manager.classifyDownloadPath(isDownload = false, wasDownloaded = true, wasAutoCached = false))
        assertEquals("download", manager.classifyDownloadPath(isDownload = false, wasDownloaded = false, wasAutoCached = true))
    }

    @Test
    fun `diagnostic snapshot contains no URL when metric lines are emitted`() = runTest {
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1", title = "Secret Title", isDownloaded = true, downloadQuality = "saver",
        )
        coEvery { cacheService.isPlayableCached("t1") } returns true
        manager.requestDownload("t1", "https://user:pass@music.example/rest/stream?id=t1", DownloadQuality.SAVER)
        manager.requestDownload("t2", "https://user:pass@music.example/rest/stream?id=t2", DownloadQuality.SAVER)

        val log = snap()
        assertTrue(log.contains("ftpmusic-download"))
        assertFalse(log.contains("http"))
        assertFalse(log.contains("Secret Title"))
        assertFalse(log.contains("pass@"))
        verify(exactly = 0) { context.getSharedPreferences("ftpmusic_sync", any()) }
    }

    @Test
    fun `failed re-download with playable old file re-queues without dropping the pin`() = runTest {
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1", title = "T", isDownloaded = true, downloadQuality = "high",
        )
        coEvery { cacheService.isPlayableCached("t1") } returns true
        coEvery { dao.getByTrackId("t1") } returns CacheQueueItemEntity(
            id = 31, trackId = "t1", remoteUrl = "http://old", status = "failed",
            priority = 1, isDownload = true, requestedQuality = "original", retryCount = 3,
        )

        val result = manager.requestDownload("t1", "http://new?id=t1", DownloadQuality.ORIGINAL)

        assertEquals(DownloadManager.RequestResult.QUEUED, result)
        coVerify { dao.updateStatus(31, "pending") }
        coVerify { dao.updateRetryCount(31, 0) }
        coVerify { dao.updateRemoteUrl(31, "http://new?id=t1") }
        coVerify(exactly = 0) { cacheService.promoteToDownload(any(), any()) }
        coVerify(exactly = 0) { trackDao.clearCacheState(any()) }
        coVerify(exactly = 0) { trackDao.markCachedAsDownload(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `failed_ct re-download with playable old file also re-queues`() = runTest {
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1", title = "T", isDownloaded = true, downloadQuality = "saver",
        )
        coEvery { cacheService.isPlayableCached("t1") } returns true
        coEvery { dao.getByTrackId("t1") } returns CacheQueueItemEntity(
            id = 32, trackId = "t1", remoteUrl = "http://old", status = "failed_ct",
            priority = 1, isDownload = true, requestedQuality = "saver",
        )

        val result = manager.requestDownload(
            "t1",
            "http://s/rest/stream?id=t1&maxBitRate=96",
            DownloadQuality.SAVER,
        )

        assertEquals(DownloadManager.RequestResult.QUEUED, result)
        coVerify { dao.updateStatus(32, "pending") }
        coVerify { dao.updateRetryCount(32, 0) }
        coVerify { dao.updateRemoteUrl(32, "http://s/rest/stream?id=t1&maxBitRate=96") }
        coVerify(exactly = 0) { cacheService.promoteToDownload(any(), any()) }
        coVerify(exactly = 0) { trackDao.clearCacheState(any()) }
        coVerify(exactly = 0) { trackDao.markCachedAsDownload(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `redownload insert race resets the winning row quality and URL`() = runTest {
        coEvery { dao.getByTrackId("r9") } returnsMany listOf(
            null,
            CacheQueueItemEntity(
                id = 40, trackId = "r9", remoteUrl = "http://prefetch", status = "pending",
                priority = 2, isDownload = false, requestedQuality = "high",
            ),
        )
        coEvery { dao.insertIgnore(any()) } returns -1L

        manager.redownload("r9", "http://s/rest/stream?id=r9", DownloadQuality.ORIGINAL)

        coVerify {
            dao.resetForDownload(40, 1, "original", "http://s/rest/stream?id=r9", any())
        }
        coVerify { dao.markAsDownload(40) }
    }

    // ── prefetch must never downgrade a download without a queue row ──────

    @Test
    fun `prefetch enqueue skips downloaded track with healthy span and no queue row`() = runTest {
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1", title = "T", isDownloaded = true, downloadQuality = "original",
        )
        coEvery { cacheService.hasHealthySpan("t1") } returns true

        manager.enqueue(
            "t1",
            "http://s/rest/stream?id=t1&maxBitRate=320",
            priority = 0,
            isDownload = false,
            requestedQuality = "high",
        )

        coVerify(exactly = 0) { dao.insertIgnore(any()) }
        coVerify(exactly = 0) { dao.updateStatus(any(), any()) }
        assertTrue(snap().contains("result=download_preserved"))
    }

    @Test
    fun `prefetch still queues when downloaded span is missing or poison`() = runTest {
        coEvery { trackDao.getTrack("t2") } returns TrackEntity(
            id = "t2", title = "T", isDownloaded = true, downloadQuality = "original",
        )
        coEvery { cacheService.hasHealthySpan("t2") } returns false
        coEvery { dao.insertIgnore(any()) } returns 1L

        manager.enqueue(
            "t2",
            "http://s/rest/stream?id=t2&maxBitRate=320",
            priority = 2,
            isDownload = false,
            requestedQuality = "high",
        )

        coVerify(exactly = 1) { dao.insertIgnore(any()) }
    }

}
