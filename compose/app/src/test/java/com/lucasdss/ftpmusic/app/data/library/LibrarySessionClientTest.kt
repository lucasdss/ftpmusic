package com.lucasdss.ftpmusic.app.data.library

import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import io.mockk.every
import io.mockk.mockk
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LibrarySessionClientTest {
    private lateinit var server: MockWebServer
    private val storage: SecureStorage = mockk()
    private lateinit var client: LibrarySessionClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        DynamicBaseUrl.url = server.url("/").toString().trimEnd('/')
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "ada"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "secret"
        client = LibrarySessionClient(storage, SubsonicAuthHelper())
    }

    @After
    fun tearDown() {
        DynamicBaseUrl.url = ""
        server.shutdown()
    }

    @Test
    fun startPostsLabelAndParsesCode() {
        server.enqueue(
            MockResponse().setBody(
                """{"id":"sid","code":"ab7k2p9q","expiresIn":180,"pageUrl":"https://host/library"}""",
            ),
        )
        val got = client.start("Pixel 8 Pro")
        assertEquals("AB7K-2P9Q", got.code)
        val rec = server.takeRequest()
        assertEquals("POST", rec.method)
        assertTrue(rec.path!!.startsWith("/rest/ext/library/sessions"))
        assertTrue(rec.path!!.contains("u=ada"))
        assertEquals("Pixel 8 Pro", JSONObject(rec.body.readUtf8()).getString("label"))
    }

    @Test
    fun listGetParsesRows() {
        server.enqueue(MockResponse().setBody("""[{"id":"1","status":"active","label":"Chrome","current":false}]"""))
        val rows = client.list()
        assertEquals(1, rows.size)
        assertEquals("GET", server.takeRequest().method)
    }

    @Test
    fun revokeDeletesId() {
        server.enqueue(MockResponse().setResponseCode(204))
        client.revoke("deadbeef")
        val rec = server.takeRequest()
        assertEquals("DELETE", rec.method)
        assertTrue(rec.path!!.contains("/rest/ext/library/sessions/deadbeef"))
    }

    @Test
    fun stopAllDeletesCollection() {
        server.enqueue(MockResponse().setResponseCode(204))
        client.stopAll()
        val rec = server.takeRequest()
        assertEquals("DELETE", rec.method)
        assertTrue(rec.path!!.startsWith("/rest/ext/library/sessions?"))
    }

    @Test
    fun start409ThrowsSessionLimit() {
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":"sessionLimit"}"""))
        try {
            client.start("Pixel")
            throw AssertionError("expected throw")
        } catch (e: LibrarySessionException) {
            assertEquals(409, e.code)
            assertEquals("sessionLimit", e.error)
        }
    }

    @Test
    fun blankBaseThrows() {
        DynamicBaseUrl.url = ""
        try {
            client.list()
            throw AssertionError("expected throw")
        } catch (e: LibrarySessionException) {
            assertEquals(0, e.code)
        }
    }

    @Test
    fun signedInFollowsUsername() {
        assertTrue(client.signedIn())
        every { storage.get(SecureStorage.KEY_USERNAME) } returns ""
        assertTrue(!client.signedIn())
    }
}
