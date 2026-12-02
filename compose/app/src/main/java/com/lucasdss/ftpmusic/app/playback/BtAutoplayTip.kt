package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One-shot tip to enable/configure Bluetooth auto play (discoverability only).
 * Shown at most once when autoplay is still OFF: first post-setup home, or first
 * A2DP connect while using the app.
 */
object BtAutoplayTip {
    private val pendingInternal = MutableStateFlow(false)
    val pending: StateFlow<Boolean> = pendingInternal.asStateFlow()

    fun isShown(storage: SecureStorage): Boolean =
        storage.get(SecureStorage.KEY_BT_AUTOPLAY_TIP_SHOWN)?.toBooleanStrictOrNull() == true

    fun markShown(storage: SecureStorage) {
        storage.put(SecureStorage.KEY_BT_AUTOPLAY_TIP_SHOWN, "true")
        pendingInternal.value = false
    }

    /**
     * Offer the tip when eligible. Returns true when [pending] transitions to true.
     * [reason] is recorded as a crumb (`setup`, `a2dp_cold`, `a2dp_warm`).
     */
    fun maybeOffer(storage: SecureStorage, reason: String): Boolean {
        if (isShown(storage)) return false
        if (BtResumeStorage.isEnabled(storage)) return false
        if (pendingInternal.value) return false
        pendingInternal.value = true
        BtResumeEvents.record("tip_pending", "reason=${reason.take(24)}")
        return true
    }

    /** Test helper — reset in-memory pending without touching storage. */
    fun resetPendingForTests() {
        pendingInternal.value = false
    }
}
