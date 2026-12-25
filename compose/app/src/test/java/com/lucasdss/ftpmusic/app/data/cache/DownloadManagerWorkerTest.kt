package com.lucasdss.ftpmusic.app.data.cache

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import com.lucasdss.ftpmusic.app.data.db.CacheQueueDao
import com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity
import com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Exercises the real worker execution path (workerLoop → downloadItem →
 * handleRetry) against a real local HTTP server — the core materialization
 * path for offline availability. The DownloadManager's OkHttp client is real;
 * only the cache write and DAO are mocked.
 */
class DownloadManagerWorkerTest {

    private val dao: CacheQueueDao = mockk(relaxed = true)
    private val cacheService: CacheService = mockk(relaxed = true)
    private val context: Context = mockk(relaxed = true)
    private val offline = mockk<OfflineModeManager>(relaxed = true)

    private val tmpDir: File = File(System.getProperty("java.io.tmpdir"), "ftpmusic-dlw-${System.nanoTime()}").apply {
        mkdirs()
    }

    // workerLoop refreshes process-wide transport every tick; CT reject marks the registry.
    @Before
    fun resetLeakedDownloadState() {
        NetworkPolicyState.resetForTests()
        StickyUnplayableRegistry.clearForTests()
        // The diagnostics ring is process-wide; start each worker test from an
        // empty ring so ADR-0197 metric assertions only see this test's lines.
        DiagnosticLog.clear()
    }

    @After
    fun clearLeakedDownloadState() {
        // Worker coroutines launched by this test may still be finishing an
        // in-flight item after stop() (stop() only cancels the scope; an item
        // blocked on a mocked DAO returns immediately, a real HTTP body may
        // still be draining). Let them settle so they cannot append a
        // DiagnosticLog line into the next test's ring.
        Thread.sleep(300)
        NetworkPolicyState.resetForTests()
        StickyUnplayableRegistry.clearForTests()
    }


    private fun startHttpServer(
        status: Int = 200,
        body: ByteArray = ByteArray(8192) {
            7
        },
    ): Pair<MockWebServer, String> {
        val server = MockWebServer()
        if (status == 200) {
            server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(body)))
        } else {
            server.enqueue(MockResponse().setResponseCode(status).setBody("error"))
        }
        server.start()
        return server to server.url("/stream").toString()
    }

    private fun managerWithPicks(
        pick0: CacheQueueItemEntity?,
        pick1: CacheQueueItemEntity?,
        pick0Times: Int = 1,
    ): DownloadManager {
        var p0 = pick0
        var p1 = pick1
        var p0Left = pick0Times
        coEvery { dao.getNextPendingByPriority(0) } answers {
            // Production re-reads the row on each poll — retryCount advances.
            val current = p0
            if (current != null &&
                p0Left > 0
            ) {
                p0Left--
                p0 = current.copy(retryCount = pick0Times - p0Left - 1)
                p0
            } else {
                null
            }
        }
        coEvery { dao.getNextPendingByPriority(1) } answers {
            val current = p1
            if (current != null &&
                p0Left > 0
            ) {
                p0Left--
                p1 = current.copy(retryCount = pick0Times - p0Left - 1)
                p1
            } else {
                null
            }
        }
        coEvery { dao.getNextPendingByPriority(2) } returns null
        coEvery { dao.updateStatus(any(), any()) } just runs
        coEvery { dao.updateRetryCount(any(), any()) } just runs
        every { cacheService.tempDirectory } returns tmpDir
        return DownloadManager(dao, cacheService, offline, context, mockk<com.lucasdss.ftpmusic.app.data.db.TrackDao>(relaxed = true), mockk<com.lucasdss.ftpmusic.app.data.security.SecureStorage>(relaxed = true), com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper(),)
    }

    @Test
    fun `successful download writes the cache and marks the row completed`() {
        val (server, url) = startHttpServer()
        try {
            val item = CacheQueueItemEntity(id = 1, trackId = "t1", remoteUrl = url, priority = 0)
            coEvery { dao.getByTrackId("t1") } returns null
            coEvery { cacheService.writeCachedTrackFromFileDetailed(eq("t1"), any(), isDownload = any(), any()) } returns
                CacheWriteOutcome.OK
            val mgr = managerWithPicks(item, null)
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(item.id, "completed") }
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `http 200 json content type fails terminal without retry`() {
        val poison = subsonicErrorJsonBytes()
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(okio.Buffer().write(poison)),
        )
        server.start()
        val url = server.url("/stream").toString()
        try {
            val item = CacheQueueItemEntity(id = 20, trackId = "poison", remoteUrl = url, priority = 0)
            coEvery { dao.getByTrackId("poison") } returns null
            every { cacheService.tempDirectory } returns tmpDir
            val manager = managerWithPicks(item, null)
            try {
                manager.start()
                // ADR-0117: non-audio CT is sticky — mark failed_ct immediately.
                coVerify(timeout = 5000) {
                    dao.updateStatus(item.id, DownloadManager.STATUS_FAILED_CT)
                }
                coVerify(exactly = 0) { dao.updateRetryCount(any(), any()) }
                coVerify(exactly = 0) { dao.updateStatus(item.id, "completed") }
                coVerify(exactly = 0) {
                    cacheService.writeCachedTrackFromFileDetailed(any(), any(), isDownload = any(), any())
                }
            } finally {
                manager.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `server 500 retries with backoff`() {
        val (server, url) = startHttpServer(status = 500)
        try {
            val item = CacheQueueItemEntity(id = 2, trackId = "t2", remoteUrl = url, priority = 0)
            coEvery { dao.getByTrackId("t2") } returns null
            val mgr = managerWithPicks(item, null)
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(item.id, "processing") }
                coVerify(timeout = 5000) { dao.updateRetryCount(item.id, 1) }
                coVerify(timeout = 5000) { dao.updateStatus(item.id, "pending") }
                // A failed fetch must never be marked completed
                coVerify(exactly = 0) { dao.updateStatus(item.id, "completed") }
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `cache write failure retries`() {
        val (server, url) = startHttpServer()
        try {
            val item = CacheQueueItemEntity(id = 3, trackId = "t3", remoteUrl = url, priority = 0)
            coEvery { dao.getByTrackId("t3") } returns null
            coEvery { cacheService.writeCachedTrackFromFileDetailed(eq("t3"), any(), isDownload = any(), any()) } returns
                CacheWriteOutcome.IO
            val mgr = managerWithPicks(item, null)
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(item.id, "processing") }
                coVerify(timeout = 5000) { dao.updateStatus(item.id, "pending") }
                coVerify(exactly = 0) { dao.updateStatus(item.id, "completed") }
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `downloaded bytes written to the temp file match the served body`() {
        val body = ByteArray(64 * 1024) { it.toByte() }
        val (server, url) = startHttpServer(body = body)
        try {
            val item = CacheQueueItemEntity(id = 4, trackId = "t4", remoteUrl = url, priority = 0)
            coEvery { dao.getByTrackId("t4") } returns null
            // The worker deletes the temp file after the handoff — capture the
            // bytes inside the stub, while the file still exists.
            val capturedBytes = java.util.concurrent.atomic.AtomicReference<ByteArray>()
            coEvery { cacheService.writeCachedTrackFromFileDetailed(eq("t4"), any(), isDownload = any(), any()) } answers {
                capturedBytes.set(secondArg<File>().readBytes())
                CacheWriteOutcome.OK
            }
            val mgr = managerWithPicks(item, null)
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(item.id, "completed") }
                assertEquals(body.size, capturedBytes.get().size)
                assertEquals(body[0], capturedBytes.get()[0])
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `priority-1 download is gated by constraints when battery is low and not charging`() {
        val conn = mockk<ConnectivityManager>(relaxed = true)
        val net = mockk<Network>()
        val caps = mockk<NetworkCapabilities>(relaxed = true)
        every { context.getSystemService(Context.CONNECTIVITY_SERVICE) } returns conn
        every { conn.activeNetwork } returns net
        every { conn.getNetworkCapabilities(net) } returns caps
        every { caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) } returns true
        every { caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } returns true
        val bm = mockk<BatteryManager>(relaxed = true)
        every { context.getSystemService(Context.BATTERY_SERVICE) } returns bm
        every { bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) } returns 15
        every { bm.isCharging } returns false

        val item = CacheQueueItemEntity(id = 5, trackId = "t5", remoteUrl = "http://127.0.0.1:1/x", priority = 1)
        val mgr = managerWithPicks(null, item)
        try {
            mgr.start()
            Thread.sleep(700)
            coVerify(exactly = 0) { dao.updateStatus(item.id, "processing") }
        } finally {
            mgr.stop()
        }
    }

    @Test
    fun `priority-1 download runs when battery is low but charging`() {
        val conn = mockk<ConnectivityManager>(relaxed = true)
        val net = mockk<Network>()
        val caps = mockk<NetworkCapabilities>(relaxed = true)
        every { context.getSystemService(Context.CONNECTIVITY_SERVICE) } returns conn
        every { conn.activeNetwork } returns net
        every { conn.getNetworkCapabilities(net) } returns caps
        every { caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) } returns true
        every { caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } returns true
        val bm = mockk<BatteryManager>(relaxed = true)
        every { context.getSystemService(Context.BATTERY_SERVICE) } returns bm
        every { bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) } returns 15
        every { bm.isCharging } returns true

        val (server, url) = startHttpServer()
        try {
            val item = CacheQueueItemEntity(id = 6, trackId = "t6", remoteUrl = url, priority = 0)
            coEvery { dao.getByTrackId("t6") } returns null
            coEvery { cacheService.writeCachedTrackFromFileDetailed(eq("t6"), any(), isDownload = any(), any()) } returns
                CacheWriteOutcome.OK
            val mgr = managerWithPicks(item, null)
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(item.id, "completed") }
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test(timeout = 30_000)
    fun `worker busy then locked exhausts without sticky ct`() {
        every { offline.isOfflineEnabled() } returns false
        val conn = mockk<ConnectivityManager>(relaxed = true)
        val net = mockk<Network>(relaxed = true)
        val caps = mockk<NetworkCapabilities>(relaxed = true)
        every { context.getSystemService(Context.CONNECTIVITY_SERVICE) } returns conn
        every { conn.activeNetwork } returns net
        every { conn.getNetworkCapabilities(net) } returns caps
        every { caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) } returns true
        every { caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } returns true
        every { cacheService.tempDirectory } returns tmpDir

        val trackId = "b-locked"
        val state = AtomicReference(
            CacheQueueItemEntity(
                id = 70,
                trackId = trackId,
                remoteUrl = "placeholder",
                priority = 0,
                status = "pending",
                isDownload = false,
                retryCount = 0,
            ),
        )
        val statuses = CopyOnWriteArrayList<String>()
        val retries = CopyOnWriteArrayList<Int>()
        val imports = AtomicInteger()

        coEvery { dao.getNextPendingByPriority(0) } coAnswers {
            state.get()?.takeIf { it.priority == 0 && it.status == "pending" }
        }
        coEvery { dao.getNextPendingByPriority(1) } returns null
        coEvery { dao.getNextPendingByPriority(2) } returns null
        coEvery { dao.resetProcessingToPending() } just runs
        coEvery { dao.updateProgress(any(), any(), any()) } just runs
        coEvery { dao.getByTrackId(any()) } coAnswers {
            state.get()?.takeIf { it.trackId == firstArg<String>() }
        }
        coEvery { dao.updateRetryCount(any(), any()) } coAnswers {
            val id = firstArg<Int>()
            val count = secondArg<Int>()
            retries.add(count)
            state.updateAndGet { row ->
                if (row != null && row.id == id) row.copy(retryCount = count) else row
            }
            Unit
        }
        coEvery { dao.updateStatus(any(), any()) } coAnswers {
            val id = firstArg<Int>()
            val status = secondArg<String>()
            statuses.add(status)
            state.updateAndGet { row ->
                if (row != null && row.id == id) row.copy(status = status) else row
            }
            Unit
        }
        coEvery {
            cacheService.writeCachedTrackFromFileDetailed(eq(trackId), any(), isDownload = any(), any())
        } coAnswers {
            when (val n = imports.getAndIncrement()) {
                0 -> CacheWriteOutcome.BUSY
                1 -> CacheWriteOutcome.LOCKED
                2 -> CacheWriteOutcome.LOCKED
                else -> error("unexpected cache import #$n")
            }
        }

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "audio/mpeg")
                    .setBody(okio.Buffer().write(ByteArray(8192) { 7 }))
        }
        server.start()
        state.set(state.get()!!.copy(remoteUrl = server.url("/stream").toString()))
        val mgr = DownloadManager(dao, cacheService, offline, context, mockk<com.lucasdss.ftpmusic.app.data.db.TrackDao>(relaxed = true), mockk<com.lucasdss.ftpmusic.app.data.security.SecureStorage>(relaxed = true), com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper(),)
        try {
            mgr.start()
            val exhausted = waitUntil(15_000) {
                val row = state.get()
                row?.status == DownloadManager.STATUS_FAILED && row.retryCount >= DownloadManager.MAX_RETRIES
            }
            assertTrue(
                "status=${state.get()?.status} retry=${state.get()?.retryCount} " +
                    "statuses=$statuses retries=$retries imports=${imports.get()}",
                exhausted,
            )
            assertEquals(listOf(1, 2, 3), retries.toList())
            assertEquals(
                listOf(
                    "processing",
                    "pending",
                    "processing",
                    "pending",
                    "processing",
                    DownloadManager.STATUS_FAILED,
                ),
                statuses.toList(),
            )
            assertFalse(statuses.contains(DownloadManager.STATUS_FAILED_CT))
            assertEquals(3, imports.get())
            assertFalse(StickyUnplayableRegistry.contains(trackId))
            assertFalse(runBlocking { mgr.isStickyCt(trackId) })
            assertFalse(runBlocking { mgr.isTerminalFailed(trackId) })
        } finally {
            mgr.stop()
            server.shutdown()
        }
    }

    // ── ADR-0197: requested level + completed metric ────────────────────────

    private fun managerWithPicksAnd(
        pick0: CacheQueueItemEntity?,
        pick1: CacheQueueItemEntity?,
        trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao,
        storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage,
    ): DownloadManager {
        var p0 = pick0
        var p1 = pick1
        var p0Left = 1
        coEvery { dao.getNextPendingByPriority(0) } answers {
            val current = p0
            if (current != null && p0Left > 0) {
                p0Left--
                p0 = null
                current
            } else {
                null
            }
        }
        coEvery { dao.getNextPendingByPriority(1) } answers {
            val current = p1
            if (current != null && p0Left > 0) {
                p0Left--
                p1 = null
                current
            } else {
                null
            }
        }
        coEvery { dao.getNextPendingByPriority(2) } returns null
        coEvery { dao.updateStatus(any(), any()) } just runs
        coEvery { dao.updateRetryCount(any(), any()) } just runs
        coEvery { dao.updateProgress(any(), any(), any()) } just runs
        coEvery { dao.getByTrackId(any()) } returns null
        every { cacheService.tempDirectory } returns tmpDir
        return DownloadManager(
            dao,
            cacheService,
            offline,
            context,
            trackDao,
            storage,
            com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper(),
        )
    }

    @Test
    fun `completed download passes requested level to cache and logs metric without url`() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "audio/flac")
                .setBody(okio.Buffer().write(ByteArray(8192) { 0x7F })),
        )
        server.start()
        try {
            val url = server.url("/rest/stream?id=t9&maxBitRate=96").toString()
            val item = CacheQueueItemEntity(
                id = 9,
                trackId = "t9",
                remoteUrl = url,
                priority = 0,
                isDownload = true,
                requestedQuality = "saver",
            )
            val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao = mockk(relaxed = true)
            coEvery { trackDao.getTrack("t9") } returns com.lucasdss.ftpmusic.app.data.db.TrackEntity(
                id = "t9",
                title = "T",
                isDownloaded = false,
                isAutoCached = false,
            )
            val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
            every { storage.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "original"
            coEvery {
                cacheService.writeCachedTrackFromFileDetailed(eq("t9"), any(), isDownload = true, requestedQuality = "saver")
            } returns CacheWriteOutcome.OK
            val mgr = managerWithPicksAnd(item, null, trackDao, storage)
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(9, "completed") }
                coVerify {
                    cacheService.writeCachedTrackFromFileDetailed(
                        eq("t9"),
                        any(),
                        isDownload = true,
                        requestedQuality = "saver",
                    )
                }
                awaitDiagnostic(
                    "metric=download_completed trackId=t9 requested=saver stored=",
                    " path=download",
                )
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
        val log = DiagnosticLog.snapshot(context, offline = false, reachable = true)
        assertTrue(
            "missing completed metric in:\n$log",
            log.contains("metric=download_completed trackId=t9 requested=saver stored=") &&
                log.contains(" path=download"),
        )
        assertFalse("metric must not leak URLs: $log", log.contains("127.0.0.1") || log.contains("id=t9"))
    }

    @Test
    fun `item without requested level records High baseline for download`() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "audio/mpeg")
                .setBody(okio.Buffer().write(ByteArray(8192) { 0x7F })),
        )
        server.start()
        try {
            val item = CacheQueueItemEntity(
                id = 10,
                trackId = "t10",
                remoteUrl = server.url("/rest/stream?id=t10").toString(),
                priority = 0,
                isDownload = true,
                requestedQuality = null,
            )
            val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao = mockk(relaxed = true)
            coEvery { trackDao.getTrack("t10") } returns null
            val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
            // 2.10.2 in-flight downloads used the 320 ceiling; null quality is High.
            every { storage.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "standard"
            coEvery {
                cacheService.writeCachedTrackFromFileDetailed(eq("t10"), any(), isDownload = true, requestedQuality = "high")
            } returns CacheWriteOutcome.OK
            val mgr = managerWithPicksAnd(item, null, trackDao, storage)
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(10, "completed") }
                awaitDiagnostic("metric=download_completed trackId=t10 requested=high")
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
        val log = DiagnosticLog.snapshot(context, offline = false, reachable = true)
        assertTrue(
            "legacy download row must use High baseline:\n$log",
            log.contains("metric=download_completed trackId=t10 requested=high"),
        )
    }

    @Test
    fun `stream item without requested level records HIGH baseline`() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "audio/mpeg")
                .setBody(okio.Buffer().write(ByteArray(8192) { 0x7F })),
        )
        server.start()
        try {
            val item = CacheQueueItemEntity(
                id = 11,
                trackId = "t11",
                remoteUrl = server.url("/rest/stream?id=t11").toString(),
                priority = 0,
                isDownload = false,
                requestedQuality = null,
            )
            val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao = mockk(relaxed = true)
            coEvery { trackDao.getTrack("t11") } returns null
            val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
            every { storage.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "saver"
            coEvery {
                cacheService.writeCachedTrackFromFileDetailed(eq("t11"), any(), isDownload = false, requestedQuality = "high")
            } returns CacheWriteOutcome.OK
            val mgr = managerWithPicksAnd(item, null, trackDao, storage)
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(11, "completed") }
                awaitDiagnostic("metric=download_completed trackId=t11 requested=high")
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
        val log = DiagnosticLog.snapshot(context, offline = false, reachable = true)
        assertTrue(
            "stream row must use stream baseline:\n$log",
            log.contains("metric=download_completed trackId=t11 requested=high"),
        )
    }

    @Test
    fun `completed metric classifies refetch and redownload paths`() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "audio/mpeg")
                .setBody(okio.Buffer().write(ByteArray(8192) { 0x7F })),
        )
        server.start()
        try {
            val item = CacheQueueItemEntity(
                id = 12,
                trackId = "t12",
                remoteUrl = server.url("/rest/stream?id=t12").toString(),
                priority = 0,
                isDownload = true,
                requestedQuality = "original",
            )
            val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao = mockk(relaxed = true)
            // Previously downloaded → the terminal metric is a redownload.
            coEvery { trackDao.getTrack("t12") } returns com.lucasdss.ftpmusic.app.data.db.TrackEntity(
                id = "t12",
                title = "T",
                isDownloaded = true,
                isAutoCached = false,
                downloadQuality = "high",
            )
            val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
            coEvery {
                cacheService.writeCachedTrackFromFileDetailed(eq("t12"), any(), isDownload = true, requestedQuality = "original")
            } returns CacheWriteOutcome.OK
            val mgr = managerWithPicksAnd(item, null, trackDao, storage)
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(12, "completed") }
                awaitDiagnostic(
                    "metric=download_completed trackId=t12 requested=original",
                    " path=redownload",
                )
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
        val log = DiagnosticLog.snapshot(context, offline = false, reachable = true)
        assertTrue(
            "downloaded row must classify as redownload:\n$log",
            log.contains("metric=download_completed trackId=t12 requested=original") &&
                log.contains(" path=redownload"),
        )
    }

    @Test
    fun `completed metric classifies refetch for auto-cached track`() {
        DiagnosticLog.clear()
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "audio/mpeg")
                .setBody(okio.Buffer().write(ByteArray(8192) { 0x7F })),
        )
        server.start()
        try {
            val item = CacheQueueItemEntity(
                id = 13,
                trackId = "t13",
                remoteUrl = server.url("/rest/stream?id=t13").toString(),
                priority = 0,
                isDownload = true,
                requestedQuality = "original",
            )
            val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao = mockk(relaxed = true)
            // Auto-cached only (not a download): a promoted download that had to
            // re-fetch is a refetch, not a redownload.
            coEvery { trackDao.getTrack("t13") } returns com.lucasdss.ftpmusic.app.data.db.TrackEntity(
                id = "t13",
                title = "T",
                isDownloaded = false,
                isAutoCached = true,
                downloadQuality = "saver",
            )
            val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
            coEvery {
                cacheService.writeCachedTrackFromFileDetailed(eq("t13"), any(), isDownload = true, requestedQuality = "original")
            } returns CacheWriteOutcome.OK
            val mgr = managerWithPicksAnd(item, null, trackDao, storage)
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(13, "completed") }
                awaitDiagnostic(
                    "metric=download_completed trackId=t13 requested=original",
                    " path=refetch",
                )
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
        val log = DiagnosticLog.snapshot(context, offline = false, reachable = true)
        assertTrue(
            "auto-cached row must classify as refetch:\n$log",
            log.contains("metric=download_completed trackId=t13 requested=original") &&
                log.contains(" path=refetch"),
        )
    }

    @Test
    fun `worker retargeted mid-flight discards old transfer and requeues without importing`() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "audio/mpeg")
                .setBody(okio.Buffer().write(ByteArray(8192) { 0x7F })),
        )
        server.start()
        try {
            val oldUrl = server.url("/rest/stream?id=t14&maxBitRate=320").toString()
            val newUrl = server.url("/rest/stream?id=t14").toString()
            val item = CacheQueueItemEntity(
                id = 14,
                trackId = "t14",
                remoteUrl = oldUrl,
                priority = 0,
                isDownload = true,
                requestedQuality = "high",
            )
            val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao = mockk(relaxed = true)
            coEvery { trackDao.getTrack("t14") } returns com.lucasdss.ftpmusic.app.data.db.TrackEntity(
                id = "t14", title = "T", isDownloaded = false, isAutoCached = false,
            )
            val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
            val mgr = managerWithPicksAnd(item, null, trackDao, storage)
            coEvery { dao.getByTrackId("t14") } returns CacheQueueItemEntity(
                id = 14,
                trackId = "t14",
                remoteUrl = newUrl,
                priority = 1,
                isDownload = true,
                requestedQuality = "original",
                status = "processing",
            )
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(14, "pending") }
                coVerify(exactly = 0) {
                    cacheService.writeCachedTrackFromFileDetailed(any(), any(), isDownload = any(), any())
                }
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `worker re-pin then HTTP 404 requeues instead of failing the new request`() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(404).setBody("missing"))
        server.start()
        try {
            val oldUrl = server.url("/rest/stream?id=t17&maxBitRate=320").toString()
            val newUrl = server.url("/rest/stream?id=t17").toString()
            val item = CacheQueueItemEntity(
                id = 17, trackId = "t17", remoteUrl = oldUrl, priority = 0,
                isDownload = true, requestedQuality = "high",
            )
            val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao = mockk(relaxed = true)
            val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
            val mgr = managerWithPicksAnd(item, null, trackDao, storage)
            coEvery { dao.getByTrackId("t17") } returns CacheQueueItemEntity(
                id = 17, trackId = "t17", remoteUrl = newUrl, priority = 1,
                isDownload = true, requestedQuality = "original", status = "processing",
            )
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(17, "pending") }
                coVerify(exactly = 0) { dao.updateRetryCount(17, any()) }
                coVerify(exactly = 0) { dao.updateStatus(17, "failed") }
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `worker re-pin then JSON content type requeues instead of sticky fail`() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"subsonic-response":{"status":"failed"}}"""),
        )
        server.start()
        try {
            val oldUrl = server.url("/rest/stream?id=t18&maxBitRate=320").toString()
            val newUrl = server.url("/rest/stream?id=t18").toString()
            val item = CacheQueueItemEntity(
                id = 18, trackId = "t18", remoteUrl = oldUrl, priority = 0,
                isDownload = true, requestedQuality = "high",
            )
            val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao = mockk(relaxed = true)
            val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
            val mgr = managerWithPicksAnd(item, null, trackDao, storage)
            coEvery { dao.getByTrackId("t18") } returns CacheQueueItemEntity(
                id = 18, trackId = "t18", remoteUrl = newUrl, priority = 1,
                isDownload = true, requestedQuality = "original", status = "processing",
            )
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(18, "pending") }
                coVerify(exactly = 0) { dao.updateStatus(18, DownloadManager.STATUS_FAILED_CT) }
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `worker re-pin then IO failure requeues instead of retrying the stale transfer`() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_START),
        )
        server.start()
        try {
            val oldUrl = server.url("/rest/stream?id=t19&maxBitRate=320").toString()
            val newUrl = server.url("/rest/stream?id=t19").toString()
            val item = CacheQueueItemEntity(
                id = 19, trackId = "t19", remoteUrl = oldUrl, priority = 0,
                isDownload = true, requestedQuality = "high",
            )
            val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao = mockk(relaxed = true)
            val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
            val mgr = managerWithPicksAnd(item, null, trackDao, storage)
            coEvery { dao.getByTrackId("t19") } returns CacheQueueItemEntity(
                id = 19, trackId = "t19", remoteUrl = newUrl, priority = 1,
                isDownload = true, requestedQuality = "original", status = "processing",
            )
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(19, "pending") }
                coVerify(exactly = 0) { dao.updateRetryCount(19, any()) }
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `after-import re-pin does not mark the new request completed`() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "audio/mpeg")
                .setBody(okio.Buffer().write(ByteArray(8192) { 0x7F })),
        )
        server.start()
        try {
            val oldUrl = server.url("/rest/stream?id=t20&maxBitRate=320").toString()
            val newUrl = server.url("/rest/stream?id=t20").toString()
            val item = CacheQueueItemEntity(
                id = 20, trackId = "t20", remoteUrl = oldUrl, priority = 0,
                isDownload = true, requestedQuality = "high",
            )
            val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao = mockk(relaxed = true)
            coEvery { trackDao.getTrack("t20") } returns com.lucasdss.ftpmusic.app.data.db.TrackEntity(
                id = "t20", title = "T", isDownloaded = true,
            )
            val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
            coEvery {
                cacheService.writeCachedTrackFromFileDetailed(
                    eq("t20"),
                    any(),
                    isDownload = true,
                    requestedQuality = "high",
                )
            } returns CacheWriteOutcome.OK
            val mgr = managerWithPicksAnd(item, null, trackDao, storage)
            val reads = AtomicInteger(0)
            coEvery { dao.getByTrackId("t20") } answers {
                if (reads.getAndIncrement() == 0) {
                    item.copy(status = "processing")
                } else {
                    item.copy(
                        remoteUrl = newUrl,
                        requestedQuality = "original",
                        status = "processing",
                    )
                }
            }
            try {
                mgr.start()
                coVerify(timeout = 5000) { dao.updateStatus(20, "pending") }
                coVerify(exactly = 0) { dao.updateStatus(20, "completed") }
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `terminal content type failure logs resolved level and redownload path`() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"subsonic-response":{"status":"failed","error":{"code":40,"message":"bad"}}}"""),
        )
        server.start()
        try {
            val item = CacheQueueItemEntity(
                id = 15,
                trackId = "t15",
                remoteUrl = server.url("/rest/stream?id=t15").toString(),
                priority = 0,
                isDownload = true,
                requestedQuality = null,
            )
            val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao = mockk(relaxed = true)
            coEvery { trackDao.getTrack("t15") } returns com.lucasdss.ftpmusic.app.data.db.TrackEntity(
                id = "t15", title = "T", isDownloaded = true, downloadQuality = "saver",
            )
            val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
            every { storage.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "saver"
            val mgr = managerWithPicksAnd(item, null, trackDao, storage)
            try {
                mgr.start()
                awaitDiagnostic(
                    "worker terminal trackId=t15",
                    "requested=high path=redownload reason=non_audio_content_type",
                )
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `retry exhaustion logs resolved level and refetch path`() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(500))
        server.start()
        try {
            val item = CacheQueueItemEntity(
                id = 16,
                trackId = "t16",
                remoteUrl = server.url("/rest/stream?id=t16").toString(),
                priority = 0,
                isDownload = true,
                requestedQuality = null,
                retryCount = 2,
            )
            val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao = mockk(relaxed = true)
            coEvery { trackDao.getTrack("t16") } returns com.lucasdss.ftpmusic.app.data.db.TrackEntity(
                id = "t16", title = "T", isDownloaded = false, isAutoCached = true, downloadQuality = "saver",
            )
            val storage: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
            every { storage.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "standard"
            val mgr = managerWithPicksAnd(item, null, trackDao, storage)
            try {
                mgr.start()
                awaitDiagnostic(
                    "worker terminal trackId=t16",
                    "requested=high path=refetch",
                    "reason=retry_exhausted",
                )
            } finally {
                mgr.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    /**
     * Worker writes the completed metric AFTER `updateStatus("completed")`.
     * Waiting only on the DAO mock can snapshot the diagnostics ring before the
     * log append (or stop() can cancel the worker before it logs). Wait for the
     * actual diagnostic line before stopping the manager.
     */
    private fun awaitDiagnostic(vararg fragments: String, timeoutMs: Long = 5000) {
        fun log() = DiagnosticLog.snapshot(context, offline = false, reachable = true)
        val seen = waitUntil(timeoutMs) {
            val current = log()
            fragments.all { current.contains(it) }
        }
        assertTrue(
            "timed out waiting for diagnostics $fragments in:\n${log()}",
            seen,
        )
    }

    private fun waitUntil(timeoutMs: Long, cond: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (cond()) return true
            Thread.sleep(25)
        }
        return cond()
    }
}
