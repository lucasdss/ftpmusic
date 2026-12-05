package com.lucasdss.ftpmusic.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-logic regressions for Cast→local handoff (cast-disconnect-handoff-plan). */
class CastDisconnectHandoffTest {

    @Test
    fun `poller while casting persists mapped Dual index not window index`() {
        val target = CastDisconnectHandoff.pollerPersistTarget(
            isCasting = true,
            handoffActive = false,
            mappedDualIndex = 18,
            approxPositionMs = 120_000L,
            localIndex = 3,
            localPositionMs = 0L,
        )
        assertEquals(18 to 120_000L, target)
    }

    @Test
    fun `poller while casting skips write on map miss`() {
        val target = CastDisconnectHandoff.pollerPersistTarget(
            isCasting = true,
            handoffActive = false,
            mappedDualIndex = null,
            approxPositionMs = 50_000L,
            localIndex = 3,
            localPositionMs = 0L,
        )
        assertNull(target)
    }

    @Test
    fun `poller skips entirely during handoff`() {
        val target = CastDisconnectHandoff.pollerPersistTarget(
            isCasting = true,
            handoffActive = true,
            mappedDualIndex = 18,
            approxPositionMs = 120_000L,
            localIndex = null,
            localPositionMs = 0L,
        )
        assertNull(target)
    }

    @Test
    fun `poller local uses Exo index`() {
        val target = CastDisconnectHandoff.pollerPersistTarget(
            isCasting = false,
            handoffActive = false,
            mappedDualIndex = null,
            approxPositionMs = null,
            localIndex = 2,
            localPositionMs = 9_000L,
        )
        assertEquals(2 to 9_000L, target)
    }

    @Test
    fun `handoff active when switching or disconnecting`() {
        assertTrue(CastDisconnectHandoff.isHandoffActive(true, false))
        assertTrue(CastDisconnectHandoff.isHandoffActive(false, true))
        assertFalse(CastDisconnectHandoff.isHandoffActive(false, false))
    }

    @Test
    fun `resolveRestoreSeat prefers snapshot over poisoned Room index`() {
        val snap = CastDisconnectSnapshot(dualIndex = 18, positionMs = 120_000L, currentItemId = 19)
        val seat = CastDisconnectHandoff.resolveRestoreSeat(
            snapshot = snap,
            savedIndex = 3,
            savedPositionMs = 0L,
            mediaItemCount = 46,
        )
        assertEquals(18 to 120_000L, seat)
    }

    @Test
    fun `resolveRestoreSeat falls back to Room when no snapshot`() {
        val seat = CastDisconnectHandoff.resolveRestoreSeat(
            snapshot = null,
            savedIndex = 3,
            savedPositionMs = 500L,
            mediaItemCount = 46,
        )
        assertEquals(3 to 500L, seat)
    }

    @Test
    fun `resolveRestoreSeat after Play-Next keeps inserted Dual index not Room window`() {
        // HITL contract: Cast playing inserted Priority track at Dual idx 1 →
        // disconnect must seat local at 1 even if Room still has poisoned 0.
        val snap = CastDisconnectSnapshot(dualIndex = 1, positionMs = 45_000L, currentItemId = 900)
        val seat = CastDisconnectHandoff.resolveRestoreSeat(
            snapshot = snap,
            savedIndex = 0,
            savedPositionMs = 0L,
            mediaItemCount = 4,
        )
        assertEquals(1 to 45_000L, seat)
    }
}
