package com.lucasdss.ftpmusic.app.playback

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BtRouteReassertTest {

    private val debounce = mutableMapOf<String, Long>()
    private var playCount = 0

    @Before
    fun setUp() {
        debounce.clear()
        playCount = 0
        BtResumeEvents.clear()
    }

    @After
    fun tearDown() {
        debounce.clear()
        BtResumeEvents.clear()
    }

    private fun reassert(
        casting: Boolean = false,
        isPlaying: Boolean = false,
        playWhenReady: Boolean = false,
        hasPlayer: Boolean = true,
        nowMs: Long = 50_000L,
    ): BtRouteReassert.Outcome = BtRouteReassert.reassertIfPlaying(
        casting = casting,
        isPlaying = isPlaying,
        playWhenReady = playWhenReady,
        hasPlayer = hasPlayer,
        nowMs = nowMs,
        lastAcceptedAtMsByKey = debounce,
        play = { playCount++ },
        sdkInt = 36,
        source = BtConnectionReceiver.SOURCE_WARM,
    )

    @Test
    fun `casting skips without play`() {
        assertEquals(BtRouteReassert.Outcome.SKIP_CASTING, reassert(casting = true, isPlaying = true))
        assertEquals(0, playCount)
        assertTrue(BtResumeEvents.recent().any { it.contains("route_skip_casting") })
    }

    @Test
    fun `no player skips without play`() {
        assertEquals(
            BtRouteReassert.Outcome.SKIP_NO_PLAYER,
            reassert(hasPlayer = false, isPlaying = true),
        )
        assertEquals(0, playCount)
        assertTrue(BtResumeEvents.recent().any { it.contains("route_skip_no_player") })
    }

    @Test
    fun `paused skips without play`() {
        assertEquals(
            BtRouteReassert.Outcome.SKIP_NOT_PLAYING,
            reassert(isPlaying = false, playWhenReady = false),
        )
        assertEquals(0, playCount)
        assertTrue(BtResumeEvents.recent().any { it.contains("route_skip_paused") })
        assertFalse(BtResumeEvents.recent().any { it.contains("route_rebind") && !it.contains("skip") })
    }

    @Test
    fun `playing rebounds once`() {
        assertEquals(BtRouteReassert.Outcome.REBOUND, reassert(isPlaying = true, playWhenReady = true))
        assertEquals(1, playCount)
        assertTrue(BtResumeEvents.recent().any { it.contains("route_rebind") && it.contains("isPlaying=true") })
    }

    @Test
    fun `second call within debounce is skipped`() {
        assertEquals(BtRouteReassert.Outcome.REBOUND, reassert(isPlaying = true, nowMs = 50_000L))
        assertEquals(
            BtRouteReassert.Outcome.SKIP_DEBOUNCED,
            reassert(isPlaying = true, nowMs = 50_000L + 1_000L),
        )
        assertEquals(1, playCount)
        assertTrue(BtResumeEvents.recent().any { it.contains("route_rebind_debounced") })
    }

    @Test
    fun `rebounds again after debounce window`() {
        assertEquals(BtRouteReassert.Outcome.REBOUND, reassert(isPlaying = true, nowMs = 50_000L))
        assertEquals(
            BtRouteReassert.Outcome.REBOUND,
            reassert(isPlaying = true, nowMs = 50_000L + BtResumePolicy.DEBOUNCE_MS),
        )
        assertEquals(2, playCount)
    }
}
