package com.lucasdss.ftpmusic.app.playback

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class BtWarmAudioDeviceMonitorPureTest {

    @Test
    fun `isBluetoothA2dp only TYPE_BLUETOOTH_A2DP`() {
        val a2dp = mockk<AudioDeviceInfo>()
        every { a2dp.type } returns AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        assertTrue(BtWarmAudioDeviceMonitor.isBluetoothA2dp(a2dp))

        val speaker = mockk<AudioDeviceInfo>()
        every { speaker.type } returns AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        assertFalse(BtWarmAudioDeviceMonitor.isBluetoothA2dp(speaker))
    }

    @Test
    fun `deviceAddressOrNull blanks and zero`() {
        val blank = mockk<AudioDeviceInfo>()
        every { blank.address } returns ""
        assertNull(BtWarmAudioDeviceMonitor.deviceAddressOrNull(blank))

        val zero = mockk<AudioDeviceInfo>()
        every { zero.address } returns "0"
        assertNull(BtWarmAudioDeviceMonitor.deviceAddressOrNull(zero))

        val mac = mockk<AudioDeviceInfo>()
        every { mac.address } returns "AA:BB:CC:DD:EE:FF"
        org.junit.Assert.assertEquals(
            "AA:BB:CC:DD:EE:FF",
            BtWarmAudioDeviceMonitor.deviceAddressOrNull(mac),
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BtWarmAudioDeviceMonitorTest {

    @Before
    fun setUp() {
        BtResumeEvents.resetForTests()
    }

    @After
    fun tearDown() {
        BtResumeEvents.resetForTests()
    }

    @Test
    fun `start and stop register unregister callback`() {
        val ctx = mockk<Context>(relaxed = true)
        every { ctx.applicationContext } returns ctx
        val storage = mockk<SecureStorage>(relaxed = true)
        val am = mockk<AudioManager>(relaxed = true)
        every { am.getDevices(any()) } returns emptyArray()
        val handler = Handler(Looper.getMainLooper())
        var dispatched = 0
        val monitor = BtWarmAudioDeviceMonitor(
            context = ctx,
            storage = storage,
            audioManager = am,
            mainHandler = handler,
            casting = { false },
            dispatch = { _, _, _, _ ->
                dispatched++
                true
            },
        )
        monitor.start()
        verify(exactly = 1) { am.registerAudioDeviceCallback(any(), handler) }
        monitor.start() // idempotent
        verify(exactly = 1) { am.registerAudioDeviceCallback(any(), handler) }
        monitor.stop()
        verify(exactly = 1) { am.unregisterAudioDeviceCallback(any()) }
        assertTrue(dispatched == 0)
    }

    @Test
    fun addedA2dpDispatchesMacAndCasting() {
        val ctx = mockk<Context>(relaxed = true)
        every { ctx.applicationContext } returns ctx
        val storage = mockk<SecureStorage>(relaxed = true)
        val am = mockk<AudioManager>(relaxed = true)
        every { am.getDevices(any()) } returns emptyArray()
        val callbackSlot = slot<AudioDeviceCallback>()
        every { am.registerAudioDeviceCallback(any(), any()) } answers {
            callbackSlot.captured = firstArg()
        }
        val macs = mutableListOf<String?>()
        val casts = mutableListOf<Boolean>()
        var castingReads = 0
        val monitor = BtWarmAudioDeviceMonitor(
            context = ctx,
            storage = storage,
            audioManager = am,
            mainHandler = Handler(Looper.getMainLooper()),
            casting = {
                castingReads++
                true
            },
            dispatch = { gotCtx, gotStore, mac, casting ->
                assertSame(ctx, gotCtx)
                assertSame(storage, gotStore)
                macs += mac
                casts += casting
                true
            },
        )
        monitor.start()

        val speaker = mockk<AudioDeviceInfo>()
        every { speaker.type } returns AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        every { speaker.address } returns "11:22:33:44:55:66"
        val a2dp = mockk<AudioDeviceInfo>()
        every { a2dp.type } returns AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        every { a2dp.address } returns "AA:BB:CC:DD:EE:FF"
        callbackSlot.captured.onAudioDevicesAdded(arrayOf(speaker, a2dp))

        assertEquals(listOf("AA:BB:CC:DD:EE:FF"), macs)
        assertEquals(listOf(true), casts)
        assertEquals(1, castingReads)
        assertTrue(BtResumeEvents.recent().any { it.contains("warm_a2dp") && it.contains("macPresent=true") })
        assertEquals(1, BtResumeEvents.recent().size)
    }

    @Test
    fun removedA2dpNotifiesAndIgnoresSpeaker() {
        val ctx = mockk<Context>(relaxed = true)
        every { ctx.applicationContext } returns ctx
        val am = mockk<AudioManager>(relaxed = true)
        every { am.getDevices(any()) } returns emptyArray()
        val callbackSlot = slot<AudioDeviceCallback>()
        every { am.registerAudioDeviceCallback(any(), any()) } answers {
            callbackSlot.captured = firstArg()
        }
        var removed = 0
        val monitor = BtWarmAudioDeviceMonitor(
            context = ctx,
            storage = mockk(relaxed = true),
            audioManager = am,
            mainHandler = Handler(Looper.getMainLooper()),
            onA2dpRemoved = { removed++ },
        )
        monitor.start()
        val speaker = mockk<AudioDeviceInfo>()
        every { speaker.type } returns AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val a2dp = mockk<AudioDeviceInfo>()
        every { a2dp.type } returns AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        callbackSlot.captured.onAudioDevicesRemoved(arrayOf(speaker, a2dp))
        assertEquals(1, removed)
    }

    @Test
    fun startDispatchesAlreadyConnectedA2dpAndIgnoresSpeaker() {
        val ctx = mockk<Context>(relaxed = true)
        every { ctx.applicationContext } returns ctx
        val am = mockk<AudioManager>(relaxed = true)
        val speaker = mockk<AudioDeviceInfo>()
        every { speaker.type } returns AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        every { speaker.address } returns "11:22:33:44:55:66"
        val a2dp = mockk<AudioDeviceInfo>()
        every { a2dp.type } returns AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        every { a2dp.address } returns "AA:BB:CC:DD:EE:FF"
        every { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) } returns arrayOf(speaker, a2dp)
        val macs = mutableListOf<String?>()
        val monitor = BtWarmAudioDeviceMonitor(
            context = ctx,
            storage = mockk(relaxed = true),
            audioManager = am,
            mainHandler = Handler(Looper.getMainLooper()),
            dispatch = { _, _, mac, _ ->
                macs += mac
                true
            },
        )
        monitor.start()
        assertEquals(listOf("AA:BB:CC:DD:EE:FF"), macs)
    }
}
