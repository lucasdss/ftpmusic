package com.lucasdss.ftpmusic.app.data.repository

import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.ReachabilityStateHolder
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShareRepositoryTest {

    private val api: SubsonicApi = mockk()
    private val storage: SecureStorage = mockk(relaxed = true)
    private val offlineModeManager: OfflineModeManager = mockk(relaxed = true)
    private val auth = SubsonicAuthHelper()

    private fun repo() = ShareRepository(api, storage, offlineModeManager, auth)

    @Before
    fun setUp() {
        every { offlineModeManager.isQueueEnabled() } returns false
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "u"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "p"
        ReachabilityStateHolder.resetForTests(reachable = true)
    }

    @After
    fun tearDown() {
        ReachabilityStateHolder.resetForTests(reachable = true)
    }

    @Test
    fun `expiry presets compute expected duration`() {
        val now = 1_700_000_000_000L
        assertEquals(now + 86_400_000L, ShareExpiryPreset.ONE_DAY.expiresAtMs(now))
        assertEquals(now + 7 * 86_400_000L, ShareExpiryPreset.SEVEN_DAYS.expiresAtMs(now))
        assertEquals(now + 30 * 86_400_000L, ShareExpiryPreset.THIRTY_DAYS.expiresAtMs(now))
        assertEquals(now + 365 * 86_400_000L, ShareExpiryPreset.ONE_YEAR.expiresAtMs(now))
        assertEquals(ShareExpiryPreset.SEVEN_DAYS, ShareExpiryPreset.DEFAULT)
    }

    @Test
    fun `parseCreateShareResponse reads url from share list`() {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "shares" to mapOf(
                    "share" to listOf(
                        mapOf(
                            "id" to "abc",
                            "url" to "https://music.example/share/abc",
                        ),
                    ),
                ),
            ),
        )
        val result = ShareRepository.parseCreateShareResponse(response, auth)
        assertTrue(result is ShareCreateResult.Success)
        result as ShareCreateResult.Success
        assertEquals("abc", result.link.id)
        assertEquals("https://music.example/share/abc", result.link.url)
    }

    @Test
    fun `parseCreateShareResponse reads url from single share object`() {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "shares" to mapOf(
                    "share" to mapOf(
                        "id" to 12,
                        "url" to "https://music.example/share/12",
                    ),
                ),
            ),
        )
        val result = ShareRepository.parseCreateShareResponse(response, auth)
        assertTrue(result is ShareCreateResult.Success)
        assertEquals("https://music.example/share/12", (result as ShareCreateResult.Success).link.url)
        assertEquals("12", result.link.id)
    }

    @Test
    fun `parseCreateShareResponse maps error 50 to SharingDisabled`() {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "failed",
                "error" to mapOf("code" to 50, "message" to "User is not authorized"),
            ),
        )
        val result = ShareRepository.parseCreateShareResponse(response, auth)
        assertEquals(ShareCreateResult.SharingDisabled, result)
    }

    @Test
    fun `parseCreateShareResponse maps share message to SharingDisabled`() {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "failed",
                "error" to mapOf("code" to 0, "message" to "Sharing is disabled"),
            ),
        )
        val result = ShareRepository.parseCreateShareResponse(response, auth)
        assertEquals(ShareCreateResult.SharingDisabled, result)
    }

    @Test
    fun `parseCreateShareResponse fails when url missing`() {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "shares" to mapOf("share" to listOf(mapOf("id" to "x"))),
            ),
        )
        val result = ShareRepository.parseCreateShareResponse(response, auth)
        assertTrue(result is ShareCreateResult.Failed)
    }

    @Test
    fun `createTrackShare returns Offline when offline mode`() = runTest {
        every { offlineModeManager.isQueueEnabled() } returns true
        val result = repo().createTrackShare("t1", null, System.currentTimeMillis() + 1000)
        assertEquals(ShareCreateResult.Offline, result)
    }

    @Test
    fun `createTrackShare returns Offline when unreachable`() = runTest {
        ReachabilityStateHolder.resetForTests(reachable = false)
        val result = repo().createTrackShare("t1", null, System.currentTimeMillis() + 1000)
        assertEquals(ShareCreateResult.Offline, result)
    }

    @Test
    fun `createTrackShare returns Success on ok response`() = runTest {
        coEvery {
            api.createShare(any(), id = "t1", description = any(), expires = any())
        } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "shares" to mapOf(
                    "share" to listOf(
                        mapOf("id" to "s1", "url" to "https://nd.example/share/s1"),
                    ),
                ),
            ),
        )
        val expires = System.currentTimeMillis() + ShareExpiryPreset.SEVEN_DAYS.durationMs
        val result = repo().createTrackShare("t1", "Song — Artist", expires)
        assertTrue(result is ShareCreateResult.Success)
        assertEquals("https://nd.example/share/s1", (result as ShareCreateResult.Success).link.url)
    }

    @Test
    fun `parseListSharesResponse reads multiple shares`() {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "shares" to mapOf(
                    "share" to listOf(
                        mapOf(
                            "id" to "s1",
                            "url" to "https://nd.example/share/s1",
                            "description" to "Track A",
                            "visitCount" to 3,
                            "expires" to 1_800_000_000_000L,
                        ),
                        mapOf(
                            "id" to "s2",
                            "url" to "https://nd.example/share/s2",
                            "entry" to listOf(mapOf("title" to "From Entry")),
                            "visitCount" to "0",
                        ),
                    ),
                ),
            ),
        )
        val result = ShareRepository.parseListSharesResponse(response, auth)
        assertTrue(result is ShareListResult.Success)
        val shares = (result as ShareListResult.Success).shares
        assertEquals(2, shares.size)
        assertEquals("Track A", shares[0].title)
        assertEquals(3, shares[0].visitCount)
        assertEquals(1_800_000_000_000L, shares[0].expiresAtMs)
        assertEquals("From Entry", shares[1].title)
    }

    @Test
    fun `parseExpiresMs handles epoch ms sec and Navidrome RFC3339`() {
        assertEquals(1_800_000_000_000L, ShareRepository.parseExpiresMs(1_800_000_000_000L))
        assertEquals(1_800_000_000_000L, ShareRepository.parseExpiresMs(1_800_000_000L))
        assertEquals(
            java.time.Instant.parse("2016-03-02T20:30:00Z").toEpochMilli(),
            ShareRepository.parseExpiresMs("2016-03-02T20:30:00Z"),
        )
        assertEquals(
            java.time.Instant.parse("2024-01-15T12:00:00Z").toEpochMilli(),
            ShareRepository.parseExpiresMs("2024-01-15T12:00:00+00:00"),
        )
        assertEquals(null, ShareRepository.parseExpiresMs(null))
        assertEquals(null, ShareRepository.parseExpiresMs(""))
        assertEquals(null, ShareRepository.parseExpiresMs("not-a-date"))
    }

    @Test
    fun `parseListSharesResponse parses Navidrome ISO expires`() {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "shares" to mapOf(
                    "share" to listOf(
                        mapOf(
                            "id" to "s1",
                            "url" to "https://nd.example/share/s1",
                            "description" to "Track A",
                            "visitCount" to 1,
                            "expires" to "2016-03-02T20:30:00Z",
                        ),
                    ),
                ),
            ),
        )
        val result = ShareRepository.parseListSharesResponse(response, auth)
        assertTrue(result is ShareListResult.Success)
        val share = (result as ShareListResult.Success).shares.single()
        assertEquals(
            java.time.Instant.parse("2016-03-02T20:30:00Z").toEpochMilli(),
            share.expiresAtMs,
        )
    }

    @Test
    fun `parseListSharesResponse empty when shares missing`() {
        val response = mapOf("subsonic-response" to mapOf("status" to "ok"))
        val result = ShareRepository.parseListSharesResponse(response, auth)
        assertTrue(result is ShareListResult.Success)
        assertTrue((result as ShareListResult.Success).shares.isEmpty())
    }

    @Test
    fun `parseListSharesResponse maps error 50 to SharingDisabled`() {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "failed",
                "error" to mapOf("code" to 50, "message" to "not authorized"),
            ),
        )
        assertEquals(
            ShareListResult.SharingDisabled,
            ShareRepository.parseListSharesResponse(response, auth),
        )
    }

    @Test
    fun `listShares returns Offline when offline`() = runTest {
        every { offlineModeManager.isQueueEnabled() } returns true
        assertEquals(ShareListResult.Offline, repo().listShares())
    }

    @Test
    fun `deleteShare returns Success on ok`() = runTest {
        coEvery { api.deleteShare(any(), id = "s1") } returns mapOf(
            "subsonic-response" to mapOf("status" to "ok"),
        )
        assertEquals(ShareDeleteResult.Success, repo().deleteShare("s1"))
    }

    @Test
    fun `deleteShare returns Offline when unreachable`() = runTest {
        ReachabilityStateHolder.resetForTests(reachable = false)
        assertEquals(ShareDeleteResult.Offline, repo().deleteShare("s1"))
    }

    @Test
    fun `deleteShare blank id fails`() = runTest {
        val result = repo().deleteShare("  ")
        assertTrue(result is ShareDeleteResult.Failed)
    }

    @Test
    fun `parseDeleteShareResponse maps sharing disabled`() {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "failed",
                "error" to mapOf("code" to 50, "message" to "User is not authorized"),
            ),
        )
        assertEquals(
            ShareDeleteResult.SharingDisabled,
            ShareRepository.parseDeleteShareResponse(response, auth),
        )
    }
}
