package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Documents heartbeat outcome mapping used by PartyPlaybackNode:
 * 2xx → Ok, 409 → NeedsReregister, other → Failed (soft retry, no teardown).
 */
class PartyHeartbeatResultTest {
    @Test
    fun successAndConflictMapping() {
        assertEquals(PartyHeartbeatResult.Ok, mapCode(204))
        assertEquals(PartyHeartbeatResult.Ok, mapCode(200))
        assertEquals(PartyHeartbeatResult.NeedsReregister, mapCode(409))
        val failed = mapCode(500)
        assertTrue(failed is PartyHeartbeatResult.Failed)
        assertEquals(500, (failed as PartyHeartbeatResult.Failed).code)
    }

    private fun mapCode(code: Int): PartyHeartbeatResult = when {
        code in 200..299 -> PartyHeartbeatResult.Ok
        code == 409 -> PartyHeartbeatResult.NeedsReregister
        else -> PartyHeartbeatResult.Failed(code)
    }
}
