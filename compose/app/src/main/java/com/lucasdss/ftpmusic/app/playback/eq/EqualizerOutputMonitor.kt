package com.lucasdss.ftpmusic.app.playback.eq

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.common.util.UnstableApi

/**
 * Reloads EQ profile when the active audio output changes (Symfonium per-output).
 */
@UnstableApi
class EqualizerOutputMonitor(
    private val context: Context,
    private val audioManager: AudioManager,
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
) {
    private var registered = false

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            refresh()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            refresh()
        }
    }

    fun start() {
        if (registered) return
        try {
            audioManager.registerAudioDeviceCallback(callback, mainHandler)
            registered = true
            refresh()
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-eq", "EQ output monitor register failed: ${e.message}")
        }
    }

    fun stop() {
        if (!registered) return
        try {
            audioManager.unregisterAudioDeviceCallback(callback)
        } catch (_: Exception) {
        }
        registered = false
    }

    fun refresh() {
        val key = resolveActiveOutputKey(audioManager)
        EqualizerController.onOutputChanged(context, key)
    }

    companion object {
        fun resolveActiveOutputKey(audioManager: AudioManager): String {
            val devices = try {
                audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
            } catch (_: Exception) {
                emptyList()
            }
            val sinks = devices.filter { it.isSink }

            // isWiredHeadsetOn is also true for USB headsets on modern Android.
            // Only take the wired shortcut when a wired analog sink is present.
            @Suppress("DEPRECATION")
            if (audioManager.isWiredHeadsetOn) {
                sinks.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                }?.let { return keyFor(it) }
            }
            // Otherwise keep wired > USB > BT > speaker priority. Do not let
            // isBluetoothA2dpOn / communicationDevice outrank USB.
            val preferred = sinks
                .sortedByDescending { priority(it.type) }
                .firstOrNull()
            if (preferred != null) return keyFor(preferred)

            @Suppress("DEPRECATION")
            if (audioManager.isBluetoothA2dpOn) {
                return sinks.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
                }?.let { keyFor(it) } ?: EqualizerController.OUTPUT_SPEAKER
            }
            return EqualizerController.OUTPUT_SPEAKER
        }

        /**
         * Wired plug forces the media route on most devices, so rank it above BT/USB
         * when both appear in [AudioManager.getDevices]. Built-in speaker is last.
         */
        @androidx.annotation.VisibleForTesting
        internal fun priority(type: Int): Int = when (type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            -> 60
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            -> 50
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            -> 40
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> 10
            else -> 5
        }

        private fun keyFor(device: AudioDeviceInfo): String {
            val address = if (Build.VERSION.SDK_INT >= 28) {
                device.address?.takeIf { it.isNotBlank() && it != "00:00:00:00:00:00" }
            } else {
                null
            }
            val name = device.productName?.toString()?.takeIf { it.isNotBlank() }
            return when (device.type) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> EqualizerController.OUTPUT_SPEAKER
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                -> "wired"
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                -> "bt:${address ?: name ?: device.id}"
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                -> "usb:${address ?: name ?: device.id}"
                else -> "out:${device.type}:${device.id}"
            }
        }
    }
}
