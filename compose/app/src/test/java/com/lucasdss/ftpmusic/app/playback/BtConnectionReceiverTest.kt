package com.lucasdss.ftpmusic.app.playback

import android.content.Context
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BtConnectionReceiverTest {

    @Before
    fun setUp() {
        BtConnectionReceiver.debounceMap.clear()
        BtResumeEvents.resetForTests()
        BtAutoplayTip.resetPendingForTests()
        A2dpSpeakerHold.resetForTests()
    }

    @After
    fun tearDown() {
        BtConnectionReceiver.debounceMap.clear()
        BtResumeEvents.resetForTests()
        BtAutoplayTip.resetPendingForTests()
        A2dpSpeakerHold.resetForTests()
    }

    /** Tip already shown so discoverability path does not touch unstubbed keys. */
    private fun stubBtKeys(
        storage: SecureStorage,
        enabled: String?,
        mode: String?,
        macs: String? = null,
    ) {
        every { storage.get(SecureStorage.KEY_BT_AUTOPLAY_TIP_SHOWN) } returns "true"
        every { storage.get(SecureStorage.KEY_BT_RESUME_ENABLED) } returns enabled
        every { storage.get(SecureStorage.KEY_BT_RESUME_MODE) } returns mode
        every { storage.get(SecureStorage.KEY_BT_DEVICE_MACS) } returns macs
        every { storage.get(SecureStorage.KEY_CAR_BT_RESUME_ENABLED) } returns null
        every { storage.get(SecureStorage.KEY_CAR_BT_DEVICE_MACS) } returns null
    }

    @Test
    fun `isConnectEvent A2DP only — ACL rejected`() {
        assertTrue(
            BtConnectionReceiver.isConnectEvent(
                BtConnectionReceiver.ACTION_A2DP_CONNECTION_STATE_CHANGED,
                BtConnectionReceiver.STATE_CONNECTED,
            ),
        )
        assertFalse(
            BtConnectionReceiver.isConnectEvent(
                BtConnectionReceiver.ACTION_A2DP_CONNECTION_STATE_CHANGED,
                0,
            ),
        )
        assertFalse(
            BtConnectionReceiver.isConnectEvent(
                "android.bluetooth.device.action.ACL_CONNECTED",
                -1,
            ),
        )
        assertFalse(BtConnectionReceiver.isConnectEvent(null, 2))
    }

    @Test
    fun `dispatch allow clears unplug hold before start`() {
        A2dpSpeakerHold.hold()
        val storage = mockk<SecureStorage>()
        stubBtKeys(storage, enabled = "true", mode = "any")
        val starter = mockk<(Context) -> BtAutoplayStarter.StartResult>()
        every { starter.invoke(any()) } returns BtAutoplayStarter.StartResult.Started
        assertTrue(
            BtConnectionReceiver.dispatchBtConnect(
                context = mockk(relaxed = true),
                storage = storage,
                deviceMac = "AA:BB:CC:DD:EE:FF",
                casting = false,
                nowMs = 60_000,
                starter = starter,
                source = BtConnectionReceiver.SOURCE_WARM,
            ),
        )
        assertFalse(A2dpSpeakerHold.held)
        verify(exactly = 1) { starter.invoke(any()) }
    }

    @Test
    fun `dispatch skip leaves unplug hold`() {
        A2dpSpeakerHold.hold()
        val storage = mockk<SecureStorage>()
        stubBtKeys(storage, enabled = "false", mode = "any")
        val starter = mockk<(Context) -> BtAutoplayStarter.StartResult>(relaxed = true)
        assertFalse(
            BtConnectionReceiver.dispatchBtConnect(
                context = mockk(relaxed = true),
                storage = storage,
                deviceMac = "AA:BB:CC:DD:EE:FF",
                casting = false,
                nowMs = 70_000,
                starter = starter,
            ),
        )
        assertTrue(A2dpSpeakerHold.held)
        verify(exactly = 0) { starter.invoke(any()) }
    }

    @Test
    fun `dispatch mode any starts without allowlist`() {
        val storage = mockk<SecureStorage>()
        stubBtKeys(storage, enabled = "true", mode = "any")
        val starter = mockk<(Context) -> BtAutoplayStarter.StartResult>()
        every { starter.invoke(any()) } returns BtAutoplayStarter.StartResult.Started
        assertTrue(
            BtConnectionReceiver.dispatchBtConnect(
                context = mockk(relaxed = true),
                storage = storage,
                deviceMac = "AA:BB:CC:DD:EE:FF",
                casting = false,
                nowMs = 50_000,
                starter = starter,
            ),
        )
        verify(exactly = 1) { starter.invoke(any()) }
        assertFalse(A2dpSpeakerHold.held)
        val events = BtResumeEvents.recent().joinToString("\n")
        assertTrue(events.contains("allow"))
        assertTrue(events.contains("Started"))
        assertTrue(events.contains("source=cold"))
    }

    @Test
    fun `dispatch records source=warm when warm path`() {
        val storage = mockk<SecureStorage>()
        stubBtKeys(storage, enabled = "true", mode = "any")
        val starter = mockk<(Context) -> BtAutoplayStarter.StartResult>()
        every { starter.invoke(any()) } returns BtAutoplayStarter.StartResult.Started
        assertTrue(
            BtConnectionReceiver.dispatchBtConnect(
                context = mockk(relaxed = true),
                storage = storage,
                deviceMac = "AA:BB:CC:DD:EE:01",
                casting = false,
                nowMs = 90_000,
                starter = starter,
                source = BtConnectionReceiver.SOURCE_WARM,
            ),
        )
        assertTrue(BtResumeEvents.recent().any { it.contains("source=warm") })
    }

    @Test
    fun `dispatch mode selected skips unknown mac`() {
        val storage = mockk<SecureStorage>()
        stubBtKeys(
            storage,
            enabled = "true",
            mode = "selected",
            macs = """["11:22:33:44:55:66"]""",
        )
        val starter = mockk<(Context) -> BtAutoplayStarter.StartResult>(relaxed = true)
        assertFalse(
            BtConnectionReceiver.dispatchBtConnect(
                context = mockk(relaxed = true),
                storage = storage,
                deviceMac = "AA:BB:CC:DD:EE:FF",
                casting = false,
                starter = starter,
            ),
        )
        verify(exactly = 0) { starter.invoke(any()) }
        assertTrue(BtResumeEvents.recent().any { it.contains("skip") })
    }

    @Test
    fun `dispatch returns true on notification fallback result`() {
        val storage = mockk<SecureStorage>()
        stubBtKeys(storage, enabled = "true", mode = "any")
        val starter = mockk<(Context) -> BtAutoplayStarter.StartResult>()
        every { starter.invoke(any()) } returns BtAutoplayStarter.StartResult.NotificationFallback
        assertTrue(
            BtConnectionReceiver.dispatchBtConnect(
                context = mockk(relaxed = true),
                storage = storage,
                deviceMac = "AA:BB:CC:DD:EE:FF",
                casting = false,
                starter = starter,
                sdkInt = 36,
            ),
        )
        verify(exactly = 1) { starter.invoke(any()) }
        assertTrue(BtResumeEvents.recent().any { it.contains("NotificationFallback") })
    }

    @Test
    fun `selected_null_mac Resume notif debounced to one post`() {
        val storage = mockk<SecureStorage>()
        stubBtKeys(
            storage,
            enabled = "true",
            mode = "selected",
            macs = """["11:22:33:44:55:66"]""",
        )
        val starter = mockk<(Context) -> BtAutoplayStarter.StartResult>(relaxed = true)
        val postNotif = mockk<(Context) -> Unit>(relaxed = true)
        val ctx = mockk<Context>(relaxed = true)
        repeat(3) {
            BtConnectionReceiver.dispatchBtConnect(
                context = ctx,
                storage = storage,
                deviceMac = null,
                casting = false,
                nowMs = 50_000L + it,
                starter = starter,
                postSelectedNullMacNotif = postNotif,
                routeReassert = {},
            )
        }
        verify(exactly = 1) { postNotif.invoke(ctx) }
        verify(exactly = 0) { starter.invoke(any()) }
        assertTrue(BtResumeEvents.recent().any { it.contains("selected_null_mac") })
        assertTrue(BtResumeEvents.recent().any { it.contains("selected_null_mac_debounced") })
    }

    @Test
    fun `policy skip invokes routeReassert without starter`() {
        val storage = mockk<SecureStorage>()
        stubBtKeys(storage, enabled = "false", mode = "any")
        val starter = mockk<(Context) -> BtAutoplayStarter.StartResult>(relaxed = true)
        val routeReassert = mockk<() -> Unit>(relaxed = true)
        assertFalse(
            BtConnectionReceiver.dispatchBtConnect(
                context = mockk(relaxed = true),
                storage = storage,
                deviceMac = "AA:BB:CC:DD:EE:FF",
                casting = false,
                nowMs = 50_000,
                starter = starter,
                source = BtConnectionReceiver.SOURCE_WARM,
                routeReassert = routeReassert,
            ),
        )
        verify(exactly = 0) { starter.invoke(any()) }
        verify(exactly = 1) { routeReassert.invoke() }
        assertTrue(BtResumeEvents.recent().any { it.contains("skip") })
    }

    @Test
    fun `selected_null_mac invokes routeReassert after Resume notif`() {
        val storage = mockk<SecureStorage>()
        stubBtKeys(
            storage,
            enabled = "true",
            mode = "selected",
            macs = """["11:22:33:44:55:66"]""",
        )
        val starter = mockk<(Context) -> BtAutoplayStarter.StartResult>(relaxed = true)
        val postNotif = mockk<(Context) -> Unit>(relaxed = true)
        val routeReassert = mockk<() -> Unit>(relaxed = true)
        assertTrue(
            BtConnectionReceiver.dispatchBtConnect(
                context = mockk(relaxed = true),
                storage = storage,
                deviceMac = null,
                casting = false,
                nowMs = 80_000,
                starter = starter,
                postSelectedNullMacNotif = postNotif,
                routeReassert = routeReassert,
            ),
        )
        verify(exactly = 1) { postNotif.invoke(any()) }
        verify(exactly = 0) { starter.invoke(any()) }
        verify(exactly = 1) { routeReassert.invoke() }
    }
}
