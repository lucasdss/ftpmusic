package com.lucasdss.ftpmusic.app.data.network

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ServerProbeTest {

    private lateinit var server: MockWebServer
    private val probe = ServerProbe()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun okPingBody() =
        """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""

    @Test
    fun `ping succeeds without custom headers`() = runBlocking {
        server.enqueue(MockResponse().setBody(okPingBody()).addHeader("Content-Type", "application/json"))
        probe.ping(server.url("/").toString().trimEnd('/'), "user", "pass")
        val recorded = server.takeRequest()
        assertTrue(recorded.path!!.contains("ping"))
        assertNull(recorded.getHeader("X-Custom"))
    }

    @Test
    fun `ping sends custom headers`() = runBlocking {
        server.enqueue(MockResponse().setBody(okPingBody()).addHeader("Content-Type", "application/json"))
        probe.ping(
            server.url("/").toString().trimEnd('/'),
            "user",
            "pass",
            listOf("X-Custom" to "token", "CF-Access-Client-Id" to "abc"),
        )
        val recorded = server.takeRequest()
        assertEquals("token", recorded.getHeader("X-Custom"))
        assertEquals("abc", recorded.getHeader("CF-Access-Client-Id"))
    }

    @Test(expected = IllegalStateException::class)
    fun `ping fails on Subsonic auth error`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setBody(
                    """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}""",
                )
                .addHeader("Content-Type", "application/json"),
        )
        probe.ping(server.url("/").toString().trimEnd('/'), "user", "bad")
    }
}
