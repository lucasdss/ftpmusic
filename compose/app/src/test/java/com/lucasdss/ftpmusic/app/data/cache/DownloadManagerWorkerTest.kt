package com.lucasdss.ftpmusic.app.data.cache

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import com.lucasdss.ftpmusic.app.data.db.CacheQueueDao
import com.lucasdss.ftpmusic.app.data.db.CacheQueueItemEntity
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
    }

    @After
    fun clearLeakedDownloadState() {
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
        return DownloadManager(dao, cacheService, offline, context)
    }

    @Test
    fun `successful download writes the cache and marks the row completed`() {
        val (server, url) = startHttpServer()
        try {
            val item = CacheQueueItemEntity(id = 1, trackId = "t1", remoteUrl = url, priority = 0)
            coEvery { dao.getByTrackId("t1") } returns null
            coEvery { cacheService.writeCachedTrackFromFileDetailed(eq("t1"), any(), isDownload = any()) } returns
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
                    cacheService.writeCachedTrackFromFileDetailed(any(), any(), isDownload = any())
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
            coEvery { cacheService.writeCachedTrackFromFileDetailed(eq("t3"), any(), isDownload = any()) } returns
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
            coEvery { cacheService.writeCachedTrackFromFileDetailed(eq("t4"), any(), isDownload = any()) } answers {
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
            coEvery { cacheService.writeCachedTrackFromFileDetailed(eq("t6"), any(), isDownload = any()) } returns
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
            cacheService.writeCachedTrackFromFileDetailed(eq(trackId), any(), isDownload = any())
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
        val mgr = DownloadManager(dao, cacheService, offline, context)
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

    private fun waitUntil(timeoutMs: Long, cond: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (cond()) return true
            Thread.sleep(25)
        }
        return cond()
    }
}
