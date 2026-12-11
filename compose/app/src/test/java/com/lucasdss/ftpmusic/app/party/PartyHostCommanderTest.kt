package com.lucasdss.ftpmusic.app.party

import android.os.SystemClock
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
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
        Dispatchers.setMain(UnconfinedTestDispatcher())
        clockMs = 1_000L
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } answers { clockMs }
        PlayerHolder.lastTransportAction = null
    }

    @After
    fun tearDown() {
        unmockkStatic(SystemClock::class)
        PlayerHolder.lastTransportAction = null
        Dispatchers.resetMain()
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
        } answers {
            // The inbox can drop the row while the request is in flight.
            mirror.removeSuggestion("sug-1")
            PartyCasResult.Err("transport failed")
        }

        val ok = resolveAndAwait(commander, "sug-1", PartySuggestionAction.PlayNow)

        assertFalse(ok)
        verify(exactly = 1) {
            api.resolveSuggestion("s1", "token", "sug-1", PartySuggestionAction.PlayNow, 1)
        }
        assertEquals(listOf("sug-1"), mirror.pendingSuggestions.value.map { it.id })
        assertTrue(mirror.resolvedSuggestions.value.none { it.id == "sug-1" })
    }

    @Test
    fun resolveSuggestion_marksAcceptedOnSuccess() {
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

        val ok = resolveAndAwait(commander, "sug-2", PartySuggestionAction.Add)

        assertTrue(ok)
        verify(exactly = 1) {
            api.resolveSuggestion("s1", "token", "sug-2", PartySuggestionAction.Add, 1)
        }
        assertTrue(mirror.pendingSuggestions.value.none { it.id == "sug-2" })
        val resolved = mirror.resolvedSuggestions.value.first { it.id == "sug-2" }
        assertEquals("accepted", resolved.status)
        assertEquals("add", resolved.action)
    }

    @Test
    fun resolveSuggestion_playNow_acceptsTrackSuggestion() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        mirror.offerSuggestion(
            PartySuggestion(
                id = "sug-d",
                trackId = "t9",
                artist = "Artist Name",
                status = "pending",
                suggestedByMemberId = "g1",
            ),
        )
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        every {
            api.resolveSuggestion("s1", "token", "sug-d", PartySuggestionAction.PlayNow, 1)
        } returns PartyCasResult.Ok(session(2))

        val ok = resolveAndAwait(commander, "sug-d", PartySuggestionAction.PlayNow)

        assertTrue(ok)
        verify(exactly = 1) {
            api.resolveSuggestion("s1", "token", "sug-d", PartySuggestionAction.PlayNow, 1)
        }
        assertTrue(mirror.pendingSuggestions.value.none { it.id == "sug-d" })
        val resolved = mirror.resolvedSuggestions.value.first { it.id == "sug-d" }
        assertEquals("accepted", resolved.status)
        assertEquals("play_now", resolved.action)
    }

    @Test
    fun resolveSuggestion_playNow_acceptsAlbumSuggestion() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        mirror.offerSuggestion(
            PartySuggestion(
                id = "sug-album",
                trackId = "",
                kind = "album",
                albumId = "alb-1",
                artist = "Album Artist",
                title = "Album",
                status = "pending",
                suggestedByMemberId = "g1",
            ),
        )
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        every {
            api.resolveSuggestion("s1", "token", "sug-album", PartySuggestionAction.PlayNow, 1)
        } returns PartyCasResult.Ok(session(2))

        val ok = resolveAndAwait(commander, "sug-album", PartySuggestionAction.PlayNow)

        assertTrue(ok)
        verify(exactly = 1) {
            api.resolveSuggestion("s1", "token", "sug-album", PartySuggestionAction.PlayNow, 1)
        }
        val resolved = mirror.resolvedSuggestions.value.first { it.id == "sug-album" }
        assertEquals("accepted", resolved.status)
        assertEquals("play_now", resolved.action)
        assertEquals("alb-1", resolved.albumId)
    }

    @Test
    fun resolveSuggestion_decline_marksDeclinedAndSkipsApplier() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        mirror.offerSuggestion(
            PartySuggestion(
                id = "sug-dec",
                trackId = "t9",
                artist = "Artist Name",
                status = "pending",
                suggestedByMemberId = "g1",
            ),
        )
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        every {
            api.resolveSuggestion("s1", "token", "sug-dec", PartySuggestionAction.Decline, 1)
        } returns PartyCasResult.Ok(session(2))
        var applied = 0
        commander.localTransportApplier = { applied++ }

        val ok = resolveAndAwait(commander, "sug-dec", PartySuggestionAction.Decline)

        assertTrue(ok)
        assertEquals(0, applied)
        verify(exactly = 1) {
            api.resolveSuggestion("s1", "token", "sug-dec", PartySuggestionAction.Decline, 1)
        }
        assertTrue(mirror.pendingSuggestions.value.none { it.id == "sug-dec" })
        val resolved = mirror.resolvedSuggestions.value.first { it.id == "sug-dec" }
        assertEquals("declined", resolved.status)
        assertEquals("decline", resolved.action)
    }

    @Test
    fun resolveSuggestion_retriesConflictThenAccepts() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        mirror.offerSuggestion(
            PartySuggestion(
                id = "sug-c",
                trackId = "t9",
                status = "pending",
                suggestedByMemberId = "g1",
            ),
        )
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        every {
            api.resolveSuggestion("s1", "token", "sug-c", PartySuggestionAction.PlayNow, 1)
        } returns PartyCasResult.Conflict(session(2))
        every {
            api.resolveSuggestion("s1", "token", "sug-c", PartySuggestionAction.PlayNow, 2)
        } returns PartyCasResult.Ok(session(3))

        val ok = resolveAndAwait(commander, "sug-c", PartySuggestionAction.PlayNow)

        assertTrue(ok)
        assertEquals(3L, mirror.revision())
        verify(exactly = 1) {
            api.resolveSuggestion("s1", "token", "sug-c", PartySuggestionAction.PlayNow, 1)
        }
        verify(exactly = 1) {
            api.resolveSuggestion("s1", "token", "sug-c", PartySuggestionAction.PlayNow, 2)
        }
        val resolved = mirror.resolvedSuggestions.value.first { it.id == "sug-c" }
        assertEquals("accepted", resolved.status)
        assertEquals("play_now", resolved.action)
    }

    @Test
    fun queueAdd_onOk_invokesLocalTransportApplier() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        val next = session(
            2,
            queue = listOf(
                PartyQueueEntry("e1", "t1"),
                PartyQueueEntry("e2", "t2"),
                PartyQueueEntry("e3", "t3"),
            ),
        )
        every {
            api.queueOp(
                "s1", "token", "add", 1,
                trackId = "t3", entryId = null, toIndex = null, band = "PRIORITY", clientTag = any(),
            )
        } returns PartyCasResult.Ok(next)
        val applied = mutableListOf<PartySessionDocument>()
        commander.localTransportApplier = { applied += it }

        commander.queueAdd("t3", band = "PRIORITY")
        awaitVerify {
            assertEquals(1, applied.size)
            assertEquals(2L, applied.first().revision)
            assertEquals(listOf("t1", "t2", "t3"), applied.first().queue.map { it.trackId })
        }
    }

    @Test
    fun queueMove_onOk_invokesLocalTransportApplier() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        val next = session(
            2,
            queue = listOf(
                PartyQueueEntry("e2", "t2"),
                PartyQueueEntry("e1", "t1"),
            ),
        )
        every {
            api.queueOp(
                "s1", "token", "move", 1,
                trackId = null, entryId = "e2", toIndex = 0, band = null, clientTag = any(),
            )
        } returns PartyCasResult.Ok(next)
        val applied = mutableListOf<PartySessionDocument>()
        commander.localTransportApplier = { applied += it }

        commander.queueMove("e2", toIndex = 0)
        awaitVerify {
            assertEquals(1, applied.size)
            assertEquals(listOf("t2", "t1"), applied.first().queue.map { it.trackId })
        }
    }

    @Test
    fun queueRemove_onOk_invokesLocalTransportApplier() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        val next = session(2, queue = listOf(PartyQueueEntry("e1", "t1")))
        every {
            api.queueOp(
                "s1", "token", "remove", 1,
                trackId = null, entryId = "e2", toIndex = null, band = null, clientTag = any(),
            )
        } returns PartyCasResult.Ok(next)
        val applied = mutableListOf<PartySessionDocument>()
        commander.localTransportApplier = { applied += it }

        commander.queueRemove("e2")
        awaitVerify {
            assertEquals(1, applied.size)
            assertEquals(listOf("t1"), applied.first().queue.map { it.trackId })
        }
    }

    @Test
    fun queueAdd_onConflictThenOk_applierSeesFinalSession() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        every {
            api.queueOp(
                "s1", "token", "add", 1,
                trackId = "t3", entryId = null, toIndex = null, band = "CONTEXT", clientTag = any(),
            )
        } returns PartyCasResult.Conflict(session(2))
        val final = session(
            3,
            queue = listOf(
                PartyQueueEntry("e1", "t1"),
                PartyQueueEntry("e2", "t2"),
                PartyQueueEntry("e9", "t9"),
                PartyQueueEntry("e3", "t3"),
            ),
        )
        every {
            api.queueOp(
                "s1", "token", "add", 2,
                trackId = "t3", entryId = null, toIndex = null, band = "CONTEXT", clientTag = any(),
            )
        } returns PartyCasResult.Ok(final)
        val applied = mutableListOf<PartySessionDocument>()
        commander.localTransportApplier = { applied += it }

        commander.queueAdd("t3", band = "CONTEXT")
        awaitVerify {
            assertEquals(1, applied.size)
            assertEquals(3L, applied.first().revision)
            assertEquals(listOf("t1", "t2", "t9", "t3"), applied.first().queue.map { it.trackId })
        }
    }

    @Test
    fun queueAdd_onErr_doesNotInvokeApplier() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        every {
            api.queueOp(any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns PartyCasResult.Err("boom")
        var applied = 0
        commander.localTransportApplier = { applied++ }

        commander.queueAdd("t3")
        awaitVerify { assertEquals(1L, mirror.revision()) }
        Thread.sleep(100)
        assertEquals(0, applied)
    }

    @Test
    fun resolveSuggestion_playNext_invokesApplier() {
        val api = mockk<PartyApiClient>()
        val mirror = PartySessionMirror()
        mirror.setCreds("s1", "token")
        mirror.updateSession(session(1))
        mirror.offerSuggestion(
            PartySuggestion(
                id = "sug-3",
                trackId = "t9",
                status = "pending",
                suggestedByMemberId = "g1",
            ),
        )
        val fence = PartyActiveFence().also { it.setActive(true) }
        val commander = PartyHostCommander(api, mirror, fence)
        val next = session(
            2,
            queue = listOf(
                PartyQueueEntry("e1", "t1"),
                PartyQueueEntry("e9", "t9"),
                PartyQueueEntry("e2", "t2"),
            ),
        )
        every {
            api.resolveSuggestion("s1", "token", "sug-3", PartySuggestionAction.PlayNext, 1)
        } returns PartyCasResult.Ok(next)
        val applied = mutableListOf<PartySessionDocument>()
        commander.localTransportApplier = { applied += it }

        val ok = resolveAndAwait(commander, "sug-3", PartySuggestionAction.PlayNext)

        assertTrue(ok)
        verify(exactly = 1) {
            api.resolveSuggestion("s1", "token", "sug-3", PartySuggestionAction.PlayNext, 1)
        }
        assertEquals(1, applied.size)
        assertEquals(listOf("t1", "t9", "t2"), applied.first().queue.map { it.trackId })
        assertTrue(mirror.pendingSuggestions.value.none { it.id == "sug-3" })
        val resolved = mirror.resolvedSuggestions.value.first { it.id == "sug-3" }
        assertEquals("accepted", resolved.status)
        assertEquals("play_next", resolved.action)
    }

    private fun resolveAndAwait(
        commander: PartyHostCommander,
        suggestionId: String,
        action: PartySuggestionAction,
    ): Boolean {
        val latch = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        commander.resolveSuggestion(suggestionId, action) { result ->
            ok.set(result)
            latch.countDown()
        }
        assertTrue("resolve did not finish", latch.await(2, TimeUnit.SECONDS))
        return ok.get()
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
