package com.lucasdss.ftpmusic.app.playback.eq

import android.media.AudioDeviceInfo
import androidx.media3.common.util.UnstableApi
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
}
