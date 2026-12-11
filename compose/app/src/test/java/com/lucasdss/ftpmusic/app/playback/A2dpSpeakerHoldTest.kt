package com.lucasdss.ftpmusic.app.playback

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class A2dpSpeakerHoldTest {

    @After
    fun tearDown() {
        A2dpSpeakerHold.resetForTests()
        BtResumeEvents.resetForTests()
    }

    @Test
    fun keepSessionWhenQueueSeatedIncludingPaused() {
        assertTrue(shouldKeepSessionOnTaskRemoved(1))
        assertTrue(shouldKeepSessionOnTaskRemoved(40))
        assertFalse(shouldKeepSessionOnTaskRemoved(0))
        assertFalse(shouldKeepSessionOnTaskRemoved(null))
    }

    @Test
    fun blockSpeakerResumeOnlyWhileUnpluggedAndNotUserOrCast() {
        assertTrue(
            shouldBlockAutomaticPlay(
                unplugHeld = true,
                a2dpOutputActive = false,
                userInitiated = false,
            ),
        )
        assertFalse(
            shouldBlockAutomaticPlay(
                unplugHeld = true,
                a2dpOutputActive = false,
                userInitiated = true,
            ),
        )
        assertFalse(
            shouldBlockAutomaticPlay(
                unplugHeld = true,
                a2dpOutputActive = true,
                userInitiated = false,
            ),
        )
        assertFalse(
            shouldBlockAutomaticPlay(
                unplugHeld = true,
                a2dpOutputActive = false,
                userInitiated = false,
                casting = true,
            ),
        )
        // Tesla warm connect: latch clear, route not on A2DP yet.
        assertFalse(
            shouldBlockAutomaticPlay(
                unplugHeld = false,
                a2dpOutputActive = false,
                userInitiated = false,
            ),
        )
    }

    @Test
    fun noteRemovedHoldsAndPauses() {
        var paused = 0
        A2dpSpeakerHold.noteRemoved(casting = false) { paused++ }
        assertTrue(A2dpSpeakerHold.held)
        assertEquals(1, paused)
        assertTrue(BtResumeEvents.recent().any { it.contains("a2dp_removed") })
    }

    @Test
    fun noteRemovedWhileCastingDoesNothing() {
        var paused = 0
        A2dpSpeakerHold.noteRemoved(casting = true) { paused++ }
        assertFalse(A2dpSpeakerHold.held)
        assertEquals(0, paused)
        assertTrue(BtResumeEvents.recent().none { it.contains("a2dp_removed") })
    }
}
