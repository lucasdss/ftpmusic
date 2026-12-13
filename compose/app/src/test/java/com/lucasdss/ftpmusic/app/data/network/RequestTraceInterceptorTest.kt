package com.lucasdss.ftpmusic.app.data.network

import android.content.Context
import com.lucasdss.ftpmusic.app.BuildConfig
import com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog
import io.mockk.mockk
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RequestTraceInterceptorTest {
    private val context: Context = mockk(relaxed = true)
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        DiagnosticLog.clear()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        DiagnosticLog.clear()
    }

    private fun client(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(RequestTraceInterceptor())
        .build()

    @Test
    fun partyFailureSharesRequestIdAndHidesQuery() {
        server.enqueue(MockResponse().setResponseCode(409))
        client().newCall(
            Request.Builder()
                .url(server.url("/rest/ext/party/sessions/sess-1/transport?p=s3cret&t=tok"))
                .post("{}".toRequestBody())
                .build(),
        ).execute().close()

        val id = server.takeRequest().getHeader(RequestTraceInterceptor.HEADER)
        assertNotNull(id)
        assertEquals(16, id!!.length)
        val snap = DiagnosticLog.snapshot(context, offline = false, reachable = true)
        assertTrue(snap.contains("req=$id"))
        assertTrue(snap.contains("ver=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})"))
        assertTrue(snap.contains("POST /rest/ext/party/sessions/sess-1/transport status=409"))
        assertFalse(snap.contains("s3cret"))
        assertFalse(snap.contains("tok="))
    }

    @Test
    fun successAndOrdinary404AreSilent() {
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(MockResponse().setResponseCode(404))
        val http = client()
        http.newCall(
            Request.Builder()
                .url(server.url("/rest/ext/party/sessions/s/playback-node/heartbeat"))
                .post("{}".toRequestBody())
                .build(),
        ).execute().close()
        val id = server.takeRequest().getHeader(RequestTraceInterceptor.HEADER)
        assertNotNull(id)
        assertEquals(16, id!!.length)
        http.newCall(
            Request.Builder().url(server.url("/rest/getSong.view?id=1&p=s3cret")).build(),
        ).execute().close()
        assertEquals(0, DiagnosticLog.lineCount())
    }

    @Test
    fun gateway502IsLoggedWithoutQuery() {
        server.enqueue(MockResponse().setResponseCode(502))
        client().newCall(
            Request.Builder().url(server.url("/rest/stream.view?id=1&p=s3cret")).build(),
        ).execute().close()
        val snap = DiagnosticLog.snapshot(context, offline = false, reachable = true)
        assertTrue(snap.contains("status=502"))
        assertTrue(snap.contains("GET /rest/stream.view"))
        assertFalse(snap.contains("s3cret"))
    }

    @Test
    fun connectFailureIsLoggedWithoutUrl() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        runCatching {
            client().newCall(
                Request.Builder().url(server.url("/rest/ping.view?p=s3cret")).build(),
            ).execute()
        }
        val snap = DiagnosticLog.snapshot(context, offline = false, reachable = true)
        assertTrue(snap.contains("req="))
        assertTrue(snap.contains("/rest/ping.view"))
        assertFalse(snap.contains("s3cret"))
        assertFalse(snap.contains("127.0.0.1"))
    }

    @Test
    fun statusBoundaries() {
        assertFalse(RequestTraceInterceptor.shouldLogStatus("/rest/ext/party/sessions/s", 399))
        assertFalse(RequestTraceInterceptor.shouldLogStatus("/rest/ext/party/sessions/s", 204))
        assertTrue(RequestTraceInterceptor.shouldLogStatus("/rest/ext/party/sessions/s", 400))
        assertTrue(RequestTraceInterceptor.shouldLogStatus("/rest/ext/library/upload", 401))
        assertFalse(RequestTraceInterceptor.shouldLogStatus("/rest/getSong.view", 401))
        assertFalse(RequestTraceInterceptor.shouldLogStatus("/rest/getSong.view", 499))
        assertTrue(RequestTraceInterceptor.shouldLogStatus("/rest/stream.view", 500))
        assertTrue(RequestTraceInterceptor.shouldLogStatus("/rest/ext/party/health", 503))
    }

    @Test
    fun callTimeoutIsLoggedAndCancelIsNot() {
        assertTrue(RequestTraceInterceptor.shouldLogIOException(SocketTimeoutException("timeout")))
        assertTrue(RequestTraceInterceptor.shouldLogIOException(InterruptedIOException("timeout")))
        assertFalse(RequestTraceInterceptor.shouldLogIOException(InterruptedIOException("Canceled")))
        assertTrue(RequestTraceInterceptor.shouldLogIOException(IOException("connection reset")))

        clientThrowing(InterruptedIOException("timeout")).newCall(ping()).executeCatching()
        val snap = DiagnosticLog.snapshot(context, offline = false, reachable = true)
        assertTrue(snap.contains("err=InterruptedIOException"))
        assertTrue(snap.contains("/rest/ping.view"))

        DiagnosticLog.clear()
        clientThrowing(InterruptedIOException("Canceled")).newCall(ping()).executeCatching()
        assertEquals(0, DiagnosticLog.lineCount())
    }

    private fun ping(): Request = Request.Builder().url(server.url("/rest/ping.view?p=s3cret")).build()

    private fun clientThrowing(error: IOException): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(RequestTraceInterceptor())
        .addInterceptor(Interceptor { throw error })
        .build()

    private fun okhttp3.Call.executeCatching() {
        runCatching { execute() }
    }
}
