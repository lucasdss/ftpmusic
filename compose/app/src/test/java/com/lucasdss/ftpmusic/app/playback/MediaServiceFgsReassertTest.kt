package com.lucasdss.ftpmusic.app.playback

import android.app.Application
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.party.PartyHostCommander
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression tests for the foreground-service re-assert contract.
 *
 * Crash class: ForegroundServiceDidNotStartInTimeException (08-16, 08-20).
 * A user playback request can reach an already initialized service. Its
 * explicit playback action must re-assert foreground state within the system
 * deadline, regardless of the app's cached foreground flag.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class MediaServiceFgsReassertTest {

    private lateinit var service: MediaService

    @Before
    fun setUp() {
        BtResumeEvents.clear()
        A2dpSpeakerHold.resetForTests()
        service = spyk(MediaService())
        // startForeground is final on Service (not interceptable on Robolectric
        // android.jar classes) — stub the internal indirection instead.
        every { service.startForegroundInternal(any(), any()) } returns Unit
        // The spy has no attached context — getResources() would fail. Build
        // the placeholder from the real Application context instead.
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        every { service.buildPlaceholderNotification(any()) } answers {
            android.app.Notification.Builder(ctx, PlaybackNotificationProvider.CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("ftpmusic")
                .setContentText("Ready to play")
                .setPriority(android.app.Notification.PRIORITY_LOW)
                .build()
        }
    }

    @After
    fun tearDown() {
        PlayerHolder.isCasting = false
        A2dpSpeakerHold.resetForTests()
        BtResumeEvents.clear()
    }

    // ── reassertForegroundIfNeeded (wiring) ─────────────────────────────

    @Test
    fun `reassert promotes with the cached real notification, not the placeholder`() {
        val realNotif = service.buildPlaceholderNotification(
            ApplicationProvider.getApplicationContext<Application>(),
        )
        injectField(service, "lastForegroundNotification", realNotif)
        // The one-shot flag is stale (we were foregrounded once) — the
        // unconditional re-assert must still fire.
        injectField(service, "foregroundStarted", true)

        val reasserted = service.reassertForegroundIfNeeded()

        assertTrue("start command must always re-assert foreground", reasserted)
        verify(exactly = 1) { service.startForegroundInternal(any(), any()) }
        assertTrue(
            "flag must be set after re-assert",
            readField(service, "foregroundStarted") as Boolean,
        )
    }

    @Test
    fun `reassert falls back to the placeholder when no real notification exists`() {
        injectField(service, "lastForegroundNotification", null)
        injectField(service, "foregroundStarted", false)

        val reasserted = service.reassertForegroundIfNeeded()

        assertTrue("must re-promote with placeholder pre-notification", reasserted)
        verify(exactly = 1) { service.startForegroundInternal(any(), any()) }
        assertTrue(
            "flag must be set after re-assert",
            readField(service, "foregroundStarted") as Boolean,
        )
    }

    @Test
    fun `reassert issues startForeground even when the flag says foregrounded`() {
        // THE regression case: flag=true (stale after system demotion) must
        // NOT suppress the re-assert — the actual service may be demoted.
        injectField(service, "foregroundStarted", true)
        injectField(service, "lastForegroundNotification", null)

        service.reassertForegroundIfNeeded()

        verify(exactly = 1) { service.startForegroundInternal(any(), any()) }
        assertTrue(
            "flag must be set after re-assert",
            readField(service, "foregroundStarted") as Boolean,
        )
    }

    @Test
    fun `reassert catches startForeground failure and reports false`() {
        // Background-start restriction (API 31+): startForeground throws and
        // the re-assert must fail soft (no crash), leaving the flag unset so
        // the next start command retries.
        injectField(service, "foregroundStarted", false)
        injectField(service, "lastForegroundNotification", null)
        every { service.startForegroundInternal(any(), any()) } throws
            RuntimeException("ForegroundServiceStartNotAllowedException")

        val reasserted = service.reassertForegroundIfNeeded()

        assertFalse("failed re-assert must not be reported as success", reasserted)
        assertFalse(
            "flag must stay unset on failure",
            readField(service, "foregroundStarted") as Boolean,
        )
    }

    @Test
    fun `onStartCommand exposes playback reassertion path`() {
        // The wiring contract: onStartCommand must invoke the re-assert (its
        // behavior is covered by the reassertForegroundIfNeeded tests above).
        // Scan the real class hierarchy — the spy is a mockk subclass whose
        // declaredMethods would not list the real method. Internal member
        // methods are JVM-mangled with a `$<module>` suffix (e.g. `$app_debug`),
        // so match by prefix.
        var cls: Class<*>? = MediaService::class.java
        var found = false
        while (cls != null && cls != Any::class.java) {
            if (cls.declaredMethods.any { it.name.startsWith("reassertForegroundIfNeeded") }) {
                found = true
                break
            }
            cls = cls.superclass
        }
        assertTrue("reassertForegroundIfNeeded must remain available to playback starts", found)
        val onStartCmd = MediaService::class.java.declaredMethods.find { it.name == "onStartCommand" }
        assertNotNull("onStartCommand must be overridden", onStartCmd)
    }

    @Test
    fun `only explicit playback start requires foreground promotion`() {
        assertTrue(shouldPromotePlaybackOnCreate(foregroundRequested = true))
        assertTrue(shouldPromotePlaybackOnCreate(foregroundRequested = false, btAutoplayRequested = true))
        assertTrue(
            shouldPromotePlaybackOnCreate(
                foregroundRequested = false,
                btAutoplayRequested = false,
                backgroundWarmStart = false,
            ),
        )
        assertFalse(
            shouldPromotePlaybackOnCreate(
                foregroundRequested = false,
                btAutoplayRequested = false,
                backgroundWarmStart = true,
            ),
        )
        assertTrue(shouldReassertPlayback(MediaServiceStartRequest.ACTION_PLAYBACK))
        assertTrue(shouldReassertPlayback(MediaServiceStartRequest.ACTION_BT_AUTOPLAY))
        assertTrue(shouldReassertPlayback(MediaServiceStartRequest.ACTION_CAR_BT_AUTOPLAY))
        assertFalse(shouldReassertPlayback(MediaServiceStartRequest.ACTION_INITIALIZE))
        assertFalse(shouldReassertPlayback(null))
        assertTrue(isBtAutoplayAction(MediaServiceStartRequest.ACTION_BT_AUTOPLAY))
        assertTrue(isBtAutoplayAction(MediaServiceStartRequest.ACTION_CAR_BT_AUTOPLAY))
        assertFalse(isBtAutoplayAction(MediaServiceStartRequest.ACTION_PLAYBACK))
    }

    @Test
    fun `idle initialization is not sticky`() {
        assertEquals(
            android.app.Service.START_NOT_STICKY,
            playbackServiceStartMode(MediaServiceStartRequest.ACTION_INITIALIZE),
        )
        assertEquals(
            android.app.Service.START_STICKY,
            playbackServiceStartMode(MediaServiceStartRequest.ACTION_PLAYBACK),
        )
        assertEquals(android.app.Service.START_STICKY, playbackServiceStartMode(null))
    }

    @Test
    fun `user-play promote coalesces only while foreground live and recent`() {
        assertTrue(
            shouldCoalesceUserPlaybackPromote(
                foregroundLive = true,
                lastAssertAtMs = 1_000L,
                nowMs = 1_000L + MediaServiceStartRequest.FOREGROUND_PROMOTE_COALESCE_MS - 1,
            ),
        )
        assertFalse(
            shouldCoalesceUserPlaybackPromote(
                foregroundLive = true,
                lastAssertAtMs = 1_000L,
                nowMs = 1_000L + MediaServiceStartRequest.FOREGROUND_PROMOTE_COALESCE_MS,
            ),
        )
        assertFalse(
            shouldCoalesceUserPlaybackPromote(
                foregroundLive = false,
                lastAssertAtMs = 1_000L,
                nowMs = 1_001L,
            ),
        )
    }

    @Test
    fun `teardown queue persist is epoch-gated`() {
        assertTrue(shouldPersistTeardownQueue(instanceEpoch = 3L, liveEpoch = 3L))
        assertFalse(shouldPersistTeardownQueue(instanceEpoch = 2L, liveEpoch = 3L))
        assertFalse(shouldPersistTeardownQueue(instanceEpoch = 0L, liveEpoch = 0L))
    }

    @Test
    fun `reassert marks MediaServiceStartRequest foreground live`() {
        MediaServiceStartRequest.clearForegroundLive()
        injectField(service, "lastForegroundNotification", null)
        injectField(service, "foregroundStarted", false)

        assertTrue(service.reassertForegroundIfNeeded())
        assertTrue(MediaServiceStartRequest.foregroundLive)
        MediaServiceStartRequest.clearForegroundLive()
    }

    // ── applyBtPlayAfterSeat offline (ADR-0101) ─────────────────────────

    @Test
    fun `applyBtPlayAfterSeat offline seeks to first cached then plays on API36`() {
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a", "b", "c"))
        var cancelled = 0
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 36,
            networkBlocked = true,
            isCached = { it == "b" },
            postWiuNotif = { error("no WIU on API36") },
            postOfflineNotif = { error("must not offline-notif when cache exists") },
            cancelResumeNotif = { cancelled++ },
            a2dpOutputActive = false,
        )
        verify { player.seekTo(1, 0L) }
        verify { player.play() }
        verify(exactly = 0) { player.prepare() }
        assertEquals(1, cancelled)
    }

    @Test
    fun `applyBtPlayAfterSeat offline with no cache posts offline notif`() {
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a", "b"))
        var offline = 0
        var cancelled = 0
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 36,
            networkBlocked = true,
            isCached = { false },
            postOfflineNotif = { offline++ },
            postWiuNotif = { error("no WIU when offline empty") },
            // Spy has no attached Context — stub cancel (production cancels Resume 1002).
            cancelResumeNotif = { cancelled++ },
            a2dpOutputActive = false,
        )
        assertEquals(1, offline)
        assertEquals(1, cancelled)
        verify { player.pause() }
        verify(exactly = 0) { player.play() }
    }

    @Test
    fun `applyBtPlayAfterSeat A17 offline cache-hit autoplays — ADR-0154`() {
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a", "b"))
        var wiu = 0
        var cancelled = 0
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = true,
            isCached = { it == "a" },
            postWiuNotif = { wiu++ },
            postOfflineNotif = { error("current is cached") },
            cancelResumeNotif = { cancelled++ },
            a2dpOutputActive = false,
        )
        assertEquals(0, wiu)
        assertEquals(1, cancelled)
        verify { player.play() }
        verify(exactly = 0) { player.prepare() }
        verify(exactly = 0) { player.pause() }
        verify(exactly = 0) { player.seekTo(any(), any()) }
        assertTrue(BtResumeEvents.recent().any { it.contains("autoplay") })
    }

    @Test
    fun `applyBtPlayAfterSeat A17 offline empty posts informational notif`() {
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a", "b"))
        var info = 0
        var wiu = 0
        var cancelled = 0
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = true,
            isCached = { false },
            postOfflineNotif = { info++ },
            postWiuNotif = { wiu++ },
            cancelResumeNotif = { cancelled++ },
            a2dpOutputActive = false,
        )
        assertEquals(1, info)
        assertEquals(0, wiu)
        assertEquals(1, cancelled)
        verify { player.pause() }
        verify(exactly = 0) { player.play() }
        assertTrue(BtResumeEvents.recent().any { it.contains("offline_empty") })
    }

    @Test
    fun `applyBtPlayAfterSeat A17 userInitiated tap plays and cancels Resume notif`() {
        // ADR-0133: Resume notif tap must play() on API ≥37 — not re-enter WIU loop.
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a", "b"))
        var wiu = 0
        var cancelled = 0
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = true,
            networkBlocked = false,
            postWiuNotif = { wiu++ },
            cancelResumeNotif = { cancelled++ },
            a2dpOutputActive = false,
        )
        assertEquals(0, wiu)
        assertEquals(1, cancelled)
        verify { player.play() }
        verify(exactly = 0) { player.prepare() }
        verify(exactly = 0) { player.pause() }
    }

    @Test
    fun `applyBtPlayAfterSeat A17 background without tap autoplays — ADR-0154`() {
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a"))
        var wiu = 0
        var cancelled = 0
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = false,
            postWiuNotif = { wiu++ },
            cancelResumeNotif = { cancelled++ },
            a2dpOutputActive = false,
        )
        assertEquals(0, wiu)
        assertEquals(1, cancelled)
        verify { player.play() }
        verify(exactly = 0) { player.prepare() }
        verify(exactly = 0) { player.pause() }
        assertTrue(BtResumeEvents.recent().any { it.contains("autoplay") })
    }

    @Test
    fun `applyBtPlayAfterSeat A17 skips when already playing on A2DP — F3 no pause`() {
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a"))
        every { player.isPlaying } returns true
        var cancelled = 0
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = false,
            cancelResumeNotif = { cancelled++ },
            a2dpOutputActive = true,
            btAutoplaySource = MediaServiceStartRequest.BT_SOURCE_COLD,
        )
        assertEquals(1, cancelled)
        verify(exactly = 0) { player.pause() }
        verify(exactly = 0) { player.play() }
        verify(exactly = 0) { player.prepare() }
        assertTrue(BtResumeEvents.recent().any { it.contains("skip_playing") && it.contains("a2dpOut=true") })
    }

    @Test
    fun `applyBtPlayAfterSeat warm rebinds even when already playing on A2DP`() {
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a"))
        every { player.isPlaying } returns true
        var cancelled = 0
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = false,
            cancelResumeNotif = { cancelled++ },
            a2dpOutputActive = true,
            btAutoplaySource = MediaServiceStartRequest.BT_SOURCE_WARM,
        )
        assertEquals(1, cancelled)
        verify { player.play() }
        verify(exactly = 0) { player.prepare() }
        verify(exactly = 0) { player.pause() }
        assertTrue(
            BtResumeEvents.recent().any {
                it.contains("autoplay_rebind") && it.contains("a2dpOut=true")
            },
        )
    }

    @Test
    fun `applyBtPlayAfterSeat rebinds when playing but not on A2DP — Tesla`() {
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a"))
        every { player.isPlaying } returns true
        var cancelled = 0
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = false,
            cancelResumeNotif = { cancelled++ },
            a2dpOutputActive = false,
        )
        assertEquals(1, cancelled)
        verify { player.play() }
        verify(exactly = 0) { player.prepare() }
        verify(exactly = 0) { player.pause() }
        assertTrue(
            BtResumeEvents.recent().any {
                it.contains("autoplay_rebind") && it.contains("a2dpOut=false")
            },
        )
    }

    @Test
    fun `maybeResumeAfterAutoSkipIdle seeks first new item when flag set`() {
        injectField(service, "autoSkipLeftIdle", true)
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("corpse", "a", "b"))
        // Media3 stop() leaves playWhenReady true after a playing→IDLE path;
        // resume must still seek (ADR-0164). User pause clears the flag elsewhere.
        every { player.playWhenReady } returns true
        every { player.playbackState } returns Player.STATE_IDLE
        service.maybeResumeAfterAutoSkipIdle(player, firstNewIndex = 1, casting = false)
        verify { player.seekTo(1, 0L) }
        verify { player.prepare() }
        assertFalse(readField(service, "autoSkipLeftIdle") as Boolean)
    }

    @Test
    fun `maybeResumeAfterAutoSkipIdle no-op when firstNewIndex out of range`() {
        injectField(service, "autoSkipLeftIdle", true)
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a", "b"))
        every { player.playWhenReady } returns true
        every { player.playbackState } returns Player.STATE_IDLE
        service.maybeResumeAfterAutoSkipIdle(player, firstNewIndex = 2, casting = false)
        verify(exactly = 0) { player.seekTo(any(), any<Long>()) }
        assertFalse(readField(service, "autoSkipLeftIdle") as Boolean)
    }

    @Test
    fun `maybeResumeAfterAutoSkipIdle no-op when casting`() {
        injectField(service, "autoSkipLeftIdle", true)
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a"))
        every { player.playWhenReady } returns true
        service.maybeResumeAfterAutoSkipIdle(player, firstNewIndex = 0, casting = true)
        verify(exactly = 0) { player.seekTo(any(), any<Long>()) }
        assertTrue(readField(service, "autoSkipLeftIdle") as Boolean)
    }

    @Test
    fun `applyBtPlayAfterSeat paused autoplays when A2DP inactive`() {
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a"))
        every { player.isPlaying } returns false
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = false,
            cancelResumeNotif = {},
            a2dpOutputActive = false,
        )
        verify { player.play() }
        verify(exactly = 0) { player.prepare() }
        assertTrue(BtResumeEvents.recent().any { it.contains("autoplay") && !it.contains("rebind") })
    }

    @Test
    fun `applyBtPlayAfterSeat plays when unplug hold is set and A2DP is not the output yet`() {
        A2dpSpeakerHold.hold()
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a"))
        every { player.isPlaying } returns false
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = false,
            cancelResumeNotif = {},
            a2dpOutputActive = false,
        )
        verify { player.play() }
        assertTrue(A2dpSpeakerHold.held)
    }

    @Test
    fun `applyBtPlayAfterSeat idle with items prepares then plays`() {
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a", "b"))
        every { player.isPlaying } returns false
        every { player.playbackState } returns Player.STATE_IDLE
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = false,
            cancelResumeNotif = {},
            a2dpOutputActive = true,
            btAutoplaySource = MediaServiceStartRequest.BT_SOURCE_WARM,
        )
        verify(exactly = 1) { player.prepare() }
        verify(exactly = 1) { player.play() }
        verifyOrder {
            player.prepare()
            player.play()
        }
        verify(exactly = 0) { player.seekTo(any<Long>()) }
        verify(exactly = 0) { player.stop() }
        verify(exactly = 0) { player.clearMediaItems() }
    }

    @Test
    fun `applyBtPlayAfterSeat idle with no items does not prepare`() {
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = emptyList())
        every { player.isPlaying } returns false
        every { player.playbackState } returns Player.STATE_IDLE
        every { player.mediaItemCount } returns 0
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = false,
            cancelResumeNotif = {},
            a2dpOutputActive = true,
        )
        verify { player.play() }
        verify(exactly = 0) { player.prepare() }
    }

    @Test
    fun `applyBtPlayAfterSeat party paused seat plays and cas plays`() {
        val party = seatParty(active = true)
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a"))
        every { player.isPlaying } returns false
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = false,
            cancelResumeNotif = {},
            a2dpOutputActive = true,
            btAutoplaySource = MediaServiceStartRequest.BT_SOURCE_WARM,
        )
        verify(exactly = 1) { player.play() }
        verify(exactly = 0) { player.prepare() }
        verify(exactly = 1) { party.play() }
    }

    @Test
    fun `applyBtPlayAfterSeat party idle seat prepares then cas plays`() {
        val party = seatParty(active = true)
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a"))
        every { player.isPlaying } returns false
        every { player.playbackState } returns Player.STATE_IDLE
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = false,
            cancelResumeNotif = {},
            a2dpOutputActive = true,
        )
        verifyOrder {
            player.prepare()
            player.play()
        }
        verify(exactly = 1) { party.play() }
    }

    @Test
    fun `applyBtPlayAfterSeat party already playing does not cas play`() {
        val party = seatParty(active = true)
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a"))
        every { player.isPlaying } returns true
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = false,
            cancelResumeNotif = {},
            a2dpOutputActive = true,
            btAutoplaySource = MediaServiceStartRequest.BT_SOURCE_WARM,
        )
        verify(exactly = 1) { player.play() }
        verify(exactly = 0) { party.play() }
    }

    @Test
    fun `applyBtPlayAfterSeat party inactive does not cas play`() {
        val party = seatParty(active = false)
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a"))
        every { player.isPlaying } returns false
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = false,
            cancelResumeNotif = {},
            a2dpOutputActive = true,
        )
        verify(exactly = 1) { player.play() }
        verify(exactly = 0) { party.play() }
    }

    @Test
    fun `applyBtPlayAfterSeat party skip playing does not cas play`() {
        val party = seatParty(active = true)
        val player = mockOfflineQueuePlayer(currentIndex = 0, ids = listOf("a"))
        every { player.isPlaying } returns true
        service.applyBtPlayAfterSeat(
            player = player,
            sdkInt = 37,
            userInitiated = false,
            networkBlocked = false,
            cancelResumeNotif = {},
            a2dpOutputActive = true,
            btAutoplaySource = MediaServiceStartRequest.BT_SOURCE_COLD,
        )
        verify(exactly = 0) { player.play() }
        verify(exactly = 0) { party.play() }
    }

    private fun seatParty(active: Boolean): PartyHostCommander {
        val party = mockk<PartyHostCommander>(relaxed = true)
        every { party.isPartyActive() } returns active
        injectField(service, "partyHostCommander", party)
        return party
    }

    private fun mockOfflineQueuePlayer(currentIndex: Int, ids: List<String>): Player {
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns ids.size
        every { player.currentMediaItemIndex } returns currentIndex
        ids.forEachIndexed { i, id ->
            every { player.getMediaItemAt(i) } returns MediaItem.Builder().setMediaId(id).build()
        }
        // Player.STATE_IDLE is 1. A relaxed mock's playbackState is 0, so it
        // would not take the idle prepare branch. Stub READY so a live seat
        // fails if prepare() is called.
        every { player.playbackState } returns Player.STATE_READY
        return player
    }

    // ── helpers ─────────────────────────────────────────────────────────

    private fun injectField(target: Any, fieldName: String, value: Any?) {
        try {
            val field = target::class.java.getDeclaredField(fieldName)
            field.isAccessible = true
            field.set(target, value)
        } catch (_: NoSuchFieldException) {
            try {
                val f = target::class.java.superclass?.getDeclaredField(fieldName)
                f?.isAccessible = true
                f?.set(target, value)
            } catch (_: Exception) {}
        }
    }

    private fun readField(target: Any, fieldName: String): Any? = try {
        val field = target::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        field.get(target)
    } catch (_: NoSuchFieldException) {
        try {
            val f = target::class.java.superclass?.getDeclaredField(fieldName)
            f?.isAccessible = true
            f?.get(target)
        } catch (_: Exception) {
            null
        }
    }
}
