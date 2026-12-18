package com.lucasdss.ftpmusic.app.playback.eq

import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.media3.common.util.UnstableApi
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EqualizerOutputMonitorTest {

    @Test
    fun `wired outranks bluetooth and usb for active-output heuristic`() {
        val wired = EqualizerOutputMonitor.priority(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        val usb = EqualizerOutputMonitor.priority(AudioDeviceInfo.TYPE_USB_HEADSET)
        val bt = EqualizerOutputMonitor.priority(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        val speaker = EqualizerOutputMonitor.priority(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        assertTrue(wired > usb)
        assertTrue(usb > bt)
        assertTrue(bt > speaker)
    }

    @Test
    fun `usb headset is not collapsed into wired when isWiredHeadsetOn is true`() {
        val usb = mockk<AudioDeviceInfo>()
        every { usb.isSink } returns true
        every { usb.type } returns AudioDeviceInfo.TYPE_USB_HEADSET
        every { usb.address } returns "usb-dac"
        every { usb.productName } returns "USB DAC"
        every { usb.id } returns 7
        val speaker = mockk<AudioDeviceInfo>()
        every { speaker.isSink } returns true
        every { speaker.type } returns AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        every { speaker.address } returns ""
        every { speaker.productName } returns "Speaker"
        every { speaker.id } returns 1
        val audioManager = mockk<AudioManager>()
        every { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) } returns arrayOf(usb, speaker)
        every { audioManager.isWiredHeadsetOn } returns true
        every { audioManager.isBluetoothA2dpOn } returns false

        val key = EqualizerOutputMonitor.resolveActiveOutputKey(audioManager)
        assertEquals("usb:usb-dac", key)
    }

    @Test
    fun `analog wired headset still wins over usb when isWiredHeadsetOn is true`() {
        val wired = mockk<AudioDeviceInfo>()
        every { wired.isSink } returns true
        every { wired.type } returns AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        every { wired.address } returns ""
        every { wired.productName } returns "Headphones"
        every { wired.id } returns 3
        val usb = mockk<AudioDeviceInfo>()
        every { usb.isSink } returns true
        every { usb.type } returns AudioDeviceInfo.TYPE_USB_HEADSET
        every { usb.address } returns "usb-dac"
        every { usb.productName } returns "USB DAC"
        every { usb.id } returns 7
        val audioManager = mockk<AudioManager>()
        every {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        } returns arrayOf(wired, usb)
        every { audioManager.isWiredHeadsetOn } returns true
        every { audioManager.isBluetoothA2dpOn } returns false

        assertEquals("wired", EqualizerOutputMonitor.resolveActiveOutputKey(audioManager))
    }

    @Test
    fun `usb wins over bluetooth when wired flag is false`() {
        val usb = mockk<AudioDeviceInfo>()
        every { usb.isSink } returns true
        every { usb.type } returns AudioDeviceInfo.TYPE_USB_HEADSET
        every { usb.address } returns "usb-dac"
        every { usb.productName } returns "USB DAC"
        every { usb.id } returns 7
        val bt = mockk<AudioDeviceInfo>()
        every { bt.isSink } returns true
        every { bt.type } returns AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        every { bt.address } returns "bt-addr"
        every { bt.productName } returns "BT"
        every { bt.id } returns 9
        val audioManager = mockk<AudioManager>()
        every {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        } returns arrayOf(bt, usb)
        every { audioManager.isWiredHeadsetOn } returns false
        every { audioManager.isBluetoothA2dpOn } returns true

        assertEquals("usb:usb-dac", EqualizerOutputMonitor.resolveActiveOutputKey(audioManager))
    }
}
