package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class PartySessionFetchClassifyGoneTest(
    private val code: Int,
) {
    @Test
    fun mapsToGone() {
        assertSame(PartySessionFetch.Gone, PartyApiClient.classifySessionGetStatus(code))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "HTTP {0}")
        fun codes() = listOf(401, 403, 404, 410)
    }
}

@RunWith(Parameterized::class)
class PartySessionFetchClassifySuccessTest(
    private val code: Int,
) {
    @Test
    fun defersToBodyParse() {
        assertNull(PartyApiClient.classifySessionGetStatus(code))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "HTTP {0}")
        fun codes() = listOf(200, 201, 204, 299)
    }
}

@RunWith(Parameterized::class)
class PartySessionFetchClassifyTransientTest(
    private val code: Int,
) {
    @Test
    fun mapsToTransient() {
        assertSame(PartySessionFetch.Transient, PartyApiClient.classifySessionGetStatus(code))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "HTTP {0}")
        fun codes() =
            listOf(
                0,
                100,
                301,
                302,
                400,
                402,
                405,
                408,
                409,
                418,
                429,
                500,
                502,
                503,
            )
    }
}

class PartySessionFetchClassifyEdgeTest {
    @Test
    fun softEndedDistinctFromConflictAndRateLimit() {
        assertEquals(PartySessionFetch.Gone, PartyApiClient.classifySessionGetStatus(410))
        assertEquals(PartySessionFetch.Transient, PartyApiClient.classifySessionGetStatus(409))
        assertEquals(PartySessionFetch.Transient, PartyApiClient.classifySessionGetStatus(429))
    }

    @Test
    fun forbiddenIsGoneNotTransient() {
        // Create session-limit is 403 on POST; GET 403 still means abandon restore.
        assertSame(PartySessionFetch.Gone, PartyApiClient.classifySessionGetStatus(403))
    }

    @Test
    fun messageImpliesGoneFromRegisterError() {
        assertTrue(PartyApiClient.messageImpliesGoneSession("register node 410: session ended"))
        assertTrue(PartyApiClient.messageImpliesGoneSession("register node 404: not found"))
        assertTrue(PartyApiClient.messageImpliesGoneSession("register node 401: unauthorized"))
        assertTrue(PartyApiClient.messageImpliesGoneSession("register node 403: forbidden"))
    }

    @Test
    fun messageDoesNotTreat4100AsGone() {
        assertFalse(PartyApiClient.messageImpliesGoneSession("connection timed out after 4100ms"))
        assertFalse(PartyApiClient.messageImpliesGoneSession("register node 500: upstream"))
        assertFalse(PartyApiClient.messageImpliesGoneSession(""))
    }
}
