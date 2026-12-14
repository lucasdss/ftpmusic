package com.lucasdss.ftpmusic.app.party

import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import io.mockk.every
import io.mockk.mockk
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PartyApiClientFetchSessionTest {
    private lateinit var server: MockWebServer
    private val storage: SecureStorage = mockk()
    private lateinit var client: PartyApiClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        DynamicBaseUrl.url = server.url("/").toString().trimEnd('/')
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "host"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "secret"
        client = PartyApiClient(storage, SubsonicAuthHelper())
    }

    @After
    fun tearDown() {
        DynamicBaseUrl.url = ""
        server.shutdown()
    }

    @Test
    fun blankBaseIsTransientWithoutNetwork() {
        DynamicBaseUrl.url = ""
        assertSame(PartySessionFetch.Transient, client.fetchSession("sid", "tok"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun softEnded410IsGone() {
        server.enqueue(MockResponse().setResponseCode(410).setBody("""{"error":"session ended"}"""))
        assertSame(PartySessionFetch.Gone, client.fetchSession("sid", "tok"))
        val rec = server.takeRequest()
        assertEquals("GET", rec.method)
        assertTrue(rec.path!!.startsWith("/rest/ext/party/sessions/sid"))
        assertEquals("Bearer tok", rec.getHeader("Authorization"))
    }

    @Test
    fun deleted404IsGone() {
        server.enqueue(MockResponse().setResponseCode(404))
        assertSame(PartySessionFetch.Gone, client.fetchSession("sid", "tok"))
    }

    @Test
    fun unauthorized401IsGone() {
        server.enqueue(MockResponse().setResponseCode(401))
        assertSame(PartySessionFetch.Gone, client.fetchSession("sid", "tok"))
    }

    @Test
    fun okParsesSession() {
        server.enqueue(
            MockResponse().setBody(
                """{"id":"sid","joinCode":"deadbeef01","revision":3,"queue":[],"transport":{"state":"stopped"}}""",
            ),
        )
        val fetch = client.fetchSession("sid", "tok")
        assertTrue(fetch is PartySessionFetch.Ok)
        assertEquals("sid", (fetch as PartySessionFetch.Ok).session.id)
        assertEquals(3L, fetch.session.revision)
    }

    @Test
    fun okWithUnparseableBodyIsTransient() {
        server.enqueue(MockResponse().setBody("not-json"))
        assertSame(PartySessionFetch.Transient, client.fetchSession("sid", "tok"))
    }

    @Test
    fun okMissingIdIsTransient() {
        server.enqueue(MockResponse().setBody("""{"joinCode":"x","revision":1,"queue":[],"transport":{}}"""))
        assertSame(PartySessionFetch.Transient, client.fetchSession("sid", "tok"))
    }

    @Test
    fun serverErrorIsTransient() {
        server.enqueue(MockResponse().setResponseCode(503))
        assertSame(PartySessionFetch.Transient, client.fetchSession("sid", "tok"))
    }

    @Test
    fun rateLimitedIsTransient() {
        server.enqueue(MockResponse().setResponseCode(429))
        assertSame(PartySessionFetch.Transient, client.fetchSession("sid", "tok"))
    }

    @Test
    fun getSessionNullOnGone() {
        server.enqueue(MockResponse().setResponseCode(410))
        assertEquals(null, client.getSession("sid", "tok"))
    }

    @Test
    fun getSessionReturnsDocOnOk() {
        server.enqueue(
            MockResponse().setBody(
                """{"id":"sid","joinCode":"c","revision":1,"queue":[],"transport":{"state":"paused"}}""",
            ),
        )
        assertEquals("sid", client.getSession("sid", "tok")?.id)
    }
}
