package com.lucasdss.ftpmusic.app.party

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance from party-host-apply-sse-mutex-followup:
 * concurrent same-rev host+SSE → single apply; stale host after newer skip dropped.
 */
class PartyApplyMutexPolicyTest {
    private fun session(rev: Long, entryId: String, state: String = "playing") =
        PartySessionDocument(
            id = "s1",
            joinCode = "c",
            revision = rev,
            queue = listOf(
                PartyQueueEntry("e1", "t1"),
                PartyQueueEntry("e2", "t2"),
            ),
            transport = PartyTransport(
                state,
                if (entryId == "e2") "t2" else "t1",
                entryId,
                0,
            ),
        )

    @Test
    fun concurrentSameRevision_secondIsNoOp() = runBlocking {
        val mutex = Mutex()
        var last: PartySessionDocument? = null
        var applies = 0

        suspend fun applyHostOrSse(session: PartySessionDocument) = mutex.withLock {
            if (!PartyApplyPolicy.shouldApplyHostCasSession(last, session)) return@withLock
            last = session
            applies++
        }

        val a = session(3, "e1")
        val first = async { applyHostOrSse(a) }
        val second = async {
            delay(5)
            applyHostOrSse(a.copy()) // identical same rev
        }
        first.await()
        second.await()
        assertEquals(1, applies)
    }

    @Test
    fun staleHostPauseAfterNewerSkip_dropped() = runBlocking {
        val mutex = Mutex()
        var last: PartySessionDocument? = null
        val appliedEntryIds = mutableListOf<String>()

        suspend fun apply(session: PartySessionDocument) = mutex.withLock {
            // Simulate wait: re-check after lock (latest-wins).
            if (!PartyApplyPolicy.shouldApplyHostCasSession(last, session)) return@withLock
            last = session
            appliedEntryIds += session.transport.entryId
        }

        val pause = session(4, "e1", state = "paused")
        val skip = session(5, "e2", state = "playing")

        // Newer skip already applied (as if SSE won while host pause waited).
        apply(skip)
        assertEquals(listOf("e2"), appliedEntryIds)
        assertFalse(PartyApplyPolicy.shouldApplyHostCasSession(last, pause))
        apply(pause)
        assertEquals(listOf("e2"), appliedEntryIds)
        assertTrue(last!!.revision == 5L)
    }
}
