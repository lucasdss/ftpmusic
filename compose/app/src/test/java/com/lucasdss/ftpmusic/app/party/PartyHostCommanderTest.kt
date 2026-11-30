package com.lucasdss.ftpmusic.app.party

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyHostCommanderTest {
    private fun session(rev: Long) = PartySessionDocument(
        id = "s1",
        joinCode = "c",
        revision = rev,
        queue = listOf(PartyQueueEntry("e1", "t1")),
        transport = PartyTransport("playing", "t1", "e1", 0),
    )

    @Test
    fun casTransport_retriesOnConflictUntilOk() = runTest {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)

        every {
            api.transportOp("s1", "token", "skip", 1, any(), any(), any(), any())
        } returns PartyCasResult.Conflict(session(2))
        every {
            api.transportOp("s1", "token", "skip", 2, any(), any(), any(), any())
        } returns PartyCasResult.Conflict(session(3))
        every {
            api.transportOp("s1", "token", "skip", 3, any(), any(), any(), any())
        } returns PartyCasResult.Ok(session(4))

        val ok = commander.casTransport { rev, sid, token ->
            api.transportOp(sid, token, "skip", rev)
        }
        assertTrue(ok)
        assertEqualsLike(4, mirror.revision())
        verify(exactly = 1) { api.transportOp("s1", "token", "skip", 1, any(), any(), any(), any()) }
        verify(exactly = 1) { api.transportOp("s1", "token", "skip", 2, any(), any(), any(), any()) }
        verify(exactly = 1) { api.transportOp("s1", "token", "skip", 3, any(), any(), any(), any()) }
    }

    @Test
    fun casTransport_failsWithoutCreds() = runTest {
        val api = mockk<PartyApiClient>(relaxed = true)
        val commander = PartyHostCommander(api, PartySessionMirror(), PartyActiveFence())
        assertFalse(
            commander.casTransport { _, _, _ -> PartyCasResult.Ok(session(1)) },
        )
    }

    private fun assertEqualsLike(expected: Long, actual: Long) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}
