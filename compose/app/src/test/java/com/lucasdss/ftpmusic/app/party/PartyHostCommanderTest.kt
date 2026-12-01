package com.lucasdss.ftpmusic.app.party

import android.os.SystemClock
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PartyHostCommanderTest {
    private fun session(
        rev: Long,
        entryId: String = "e1",
        trackId: String = "t1",
        queue: List<PartyQueueEntry> = listOf(
            PartyQueueEntry("e1", "t1"),
            PartyQueueEntry("e2", "t2"),
        ),
    ) = PartySessionDocument(
        id = "s1",
        joinCode = "c",
        revision = rev,
        queue = queue,
        transport = PartyTransport("playing", trackId, entryId, 0),
    )

    private var clockMs = 1_000L

    @Before
    fun setUp() {
        clockMs = 1_000L
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } answers { clockMs }
        PlayerHolder.lastTransportAction = null
    }

    @After
    fun tearDown() {
        unmockkStatic(SystemClock::class)
        PlayerHolder.lastTransportAction = null
    }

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
        assertEquals(4L, mirror.revision())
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

    @Test
    fun onLocalAutoAdvance_casPlayEntryWhenAutoDiverged() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1, entryId = "e1", trackId = "t1"))
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        val advanced = session(2, entryId = "e2", trackId = "t2")
        every {
            api.transportOp(
                "s1", "token", "playEntry", 1,
                positionMs = 0L, entryId = "e2", volume = null, clientTag = any(),
            )
        } returns PartyCasResult.Ok(advanced)

        commander.onLocalAutoAdvance(
            dualTrackIds = listOf("t1", "t2"),
            index = 1,
            transitionReason = PartyAutoAdvance.REASON_AUTO,
        )
        awaitVerify {
            verify(exactly = 1) {
                api.transportOp(
                    "s1", "token", "playEntry", 1,
                    positionMs = 0L, entryId = "e2", volume = null, clientTag = any(),
                )
            }
        }
        assertEquals("PARTY_AUTO_ADVANCE", PlayerHolder.lastTransportAction)
    }

    @Test
    fun onLocalAutoAdvance_skipsWhenNodeApplying() {
        val api = mockk<PartyApiClient>(relaxed = true)
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1, entryId = "e1"))
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)

        fence.runAsNode {
            commander.onLocalAutoAdvance(
                dualTrackIds = listOf("t1", "t2"),
                index = 1,
                transitionReason = PartyAutoAdvance.REASON_AUTO,
            )
        }
        Thread.sleep(150)
        verify(exactly = 0) {
            api.transportOp(any(), any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun onLocalAutoAdvance_skipsWhenSessionAlreadyOnEntry() {
        val api = mockk<PartyApiClient>(relaxed = true)
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1, entryId = "e2", trackId = "t2"))
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)

        commander.onLocalAutoAdvance(
            dualTrackIds = listOf("t1", "t2"),
            index = 1,
            transitionReason = PartyAutoAdvance.REASON_AUTO,
        )
        Thread.sleep(150)
        verify(exactly = 0) {
            api.transportOp(any(), any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun onLocalAutoAdvance_skipsNonAutoReason() {
        val api = mockk<PartyApiClient>(relaxed = true)
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1, entryId = "e1"))
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)

        commander.onLocalAutoAdvance(listOf("t1", "t2"), 1, transitionReason = 2) // SEEK
        commander.onLocalAutoAdvance(listOf("t1", "t2"), 1, transitionReason = 3) // PLAYLIST
        Thread.sleep(150)
        verify(exactly = 0) {
            api.transportOp(any(), any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun onLocalAutoAdvance_debouncesRapidDuplicate() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        // Keep transport on e1 so each CAS attempt still looks diverged.
        mirror.updateSession(session(1, entryId = "e1", trackId = "t1"))
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        every {
            api.transportOp(
                "s1", "token", "playEntry", 1,
                positionMs = 0L, entryId = "e2", volume = null, clientTag = any(),
            )
        } returns PartyCasResult.Ok(session(1, entryId = "e1", trackId = "t1"))

        commander.onLocalAutoAdvance(listOf("t1", "t2"), 1, PartyAutoAdvance.REASON_AUTO)
        awaitVerify {
            verify(exactly = 1) {
                api.transportOp(
                    "s1", "token", "playEntry", 1,
                    positionMs = 0L, entryId = "e2", volume = null, clientTag = any(),
                )
            }
        }

        clockMs += 50L
        commander.onLocalAutoAdvance(listOf("t1", "t2"), 1, PartyAutoAdvance.REASON_AUTO)
        Thread.sleep(100)
        verify(exactly = 1) {
            api.transportOp(
                "s1", "token", "playEntry", 1,
                positionMs = 0L, entryId = "e2", volume = null, clientTag = any(),
            )
        }

        clockMs += 400L
        commander.onLocalAutoAdvance(listOf("t1", "t2"), 1, PartyAutoAdvance.REASON_AUTO)
        awaitVerify {
            verify(exactly = 2) {
                api.transportOp(
                    "s1", "token", "playEntry", 1,
                    positionMs = 0L, entryId = "e2", volume = null, clientTag = any(),
                )
            }
        }
    }

    @Test
    fun pauseThenSkip_useDistinctClientTags() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        val tags = mutableListOf<String?>()
        every {
            api.transportOp(any(), any(), any(), any(), any(), any(), any(), any())
        } answers {
            tags += arg<String?>(7)
            val op = arg<String>(2)
            val rev = arg<Long>(3)
            when (op) {
                "pause" -> PartyCasResult.Ok(
                    session(rev + 1).copy(
                        transport = PartyTransport("paused", "t1", "e1", 1_000L),
                    ),
                )
                else -> PartyCasResult.Ok(
                    session(rev + 1, entryId = "e2", trackId = "t2"),
                )
            }
        }

        commander.pause(1_000L)
        awaitVerify { assertEquals(1, tags.size) }
        commander.skip()
        awaitVerify { assertEquals(2, tags.size) }

        assertTrue(tags[0].orEmpty().isNotBlank())
        assertTrue(tags[1].orEmpty().isNotBlank())
        assertNotEquals(tags[0], tags[1])
        assertFalse(tags.any { it == "android-host" })
    }

    @Test
    fun skip_reusesSameClientTagAcrossConflictRetries() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        val tags = mutableListOf<String?>()
        every {
            api.transportOp("s1", "token", "skip", 1, any(), any(), any(), any())
        } answers {
            tags += arg<String?>(7)
            PartyCasResult.Conflict(session(2))
        }
        every {
            api.transportOp("s1", "token", "skip", 2, any(), any(), any(), any())
        } answers {
            tags += arg<String?>(7)
            PartyCasResult.Ok(session(3, entryId = "e2", trackId = "t2"))
        }

        commander.skip()
        awaitVerify { assertEquals(2, tags.size) }
        assertEquals(tags[0], tags[1])
        assertTrue(tags[0].orEmpty().isNotBlank())
        assertNotEquals("android-host", tags[0])
    }

    @Test
    fun isIdempotentClientTagNoop_detectsUnchangedRevisionTransport() {
        val before = session(4)
        assertTrue(
            PartyHostCommander.isIdempotentClientTagNoop(
                before = before,
                expectedRev = 4,
                after = before,
            ),
        )
        assertFalse(
            PartyHostCommander.isIdempotentClientTagNoop(
                before = before,
                expectedRev = 4,
                after = session(5).copy(
                    transport = PartyTransport("paused", "t1", "e1", 0),
                ),
            ),
        )
    }

    @Test
    fun resolveSuggestion_restoresPendingOnCasFailure() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        val suggestion = PartySuggestion(
            id = "sug-1",
            trackId = "t9",
            title = "Suggested",
            suggestedByMemberId = "g1",
            status = "pending",
        )
        mirror.offerSuggestion(suggestion)
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        every {
            api.resolveSuggestion("s1", "token", "sug-1", PartySuggestionAction.PlayNow, 1)
        } returns PartyCasResult.Err("transport failed")

        commander.resolveSuggestion("sug-1", PartySuggestionAction.PlayNow)
        awaitVerify {
            assertEquals(1, mirror.pendingSuggestions.value.size)
            assertEquals("sug-1", mirror.pendingSuggestions.value.first().id)
        }
    }

    @Test
    fun resolveSuggestion_removesPendingOnSuccess() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        mirror.offerSuggestion(
            PartySuggestion(
                id = "sug-2",
                trackId = "t9",
                status = "pending",
                suggestedByMemberId = "g1",
            ),
        )
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        every {
            api.resolveSuggestion("s1", "token", "sug-2", PartySuggestionAction.Add, 1)
        } returns PartyCasResult.Ok(session(2))

        commander.resolveSuggestion("sug-2", PartySuggestionAction.Add)
        awaitVerify {
            assertTrue(mirror.pendingSuggestions.value.none { it.id == "sug-2" })
        }
    }

    private fun awaitVerify(timeoutMs: Long = 2_000L, block: () -> Unit) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        var last: Throwable? = null
        while (System.nanoTime() < deadline) {
            try {
                block()
                return
            } catch (t: Throwable) {
                last = t
                Thread.sleep(25)
            }
        }
        throw AssertionError("verify timed out", last)
    }
}
