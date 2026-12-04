package com.lucasdss.ftpmusic.app.ui.player

import android.view.View
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat

/**
 * Performs a policy effect through ViewCompat so SDK fallbacks apply and the
 * system touch-feedback setting stays the platform gate. No flags.
 */
object PlayerHaptics {
    fun fire(view: View, appearanceEnabled: Boolean, kind: PlayerHapticsPolicy.Kind?) {
        if (!PlayerHapticsPolicy.shouldFire(appearanceEnabled, kind) || kind == null) return
        ViewCompat.performHapticFeedback(view, constant(PlayerHapticsPolicy.effect(kind)))
    }

    private fun constant(effect: PlayerHapticsPolicy.Effect): Int = when (effect) {
        PlayerHapticsPolicy.Effect.SegmentFrequentTick ->
            HapticFeedbackConstantsCompat.SEGMENT_FREQUENT_TICK
        PlayerHapticsPolicy.Effect.Confirm ->
            HapticFeedbackConstantsCompat.CONFIRM
        PlayerHapticsPolicy.Effect.GestureThresholdActivate ->
            HapticFeedbackConstantsCompat.GESTURE_THRESHOLD_ACTIVATE
    }
}
