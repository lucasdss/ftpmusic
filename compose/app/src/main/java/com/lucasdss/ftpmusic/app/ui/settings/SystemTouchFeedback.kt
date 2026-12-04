package com.lucasdss.ftpmusic.app.ui.settings

import android.content.ContentResolver
import android.provider.Settings

/**
 * Reads the system touch-feedback switch only so Appearance can explain a
 * dead player-haptics toggle. Playback does not mute from this value;
 * [android.view.View.performHapticFeedback] already honors it.
 */
object SystemTouchFeedback {
    fun shouldExplainOnEnable(turningOn: Boolean, stored: Int?): Boolean =
        turningOn && stored == 0

    fun systemOffWhileEnabled(playerEnabled: Boolean, stored: Int?): Boolean =
        playerEnabled && stored == 0

    @Suppress("DEPRECATION")
    fun read(resolver: ContentResolver): Int? = try {
        Settings.System.getInt(resolver, Settings.System.HAPTIC_FEEDBACK_ENABLED)
    } catch (_: Settings.SettingNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
