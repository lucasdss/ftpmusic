package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog

/**
 * After the car A2DP device disappears, keep playback paused until the user
 * presses play on the phone, or a new A2DP connect is allowed. A stale
 * Bluetooth-on flag must not clear this.
 */
internal object A2dpSpeakerHold {
    @Volatile
    var held: Boolean = false

    fun hold() {
        held = true
    }

    fun clear() {
        held = false
    }

    fun resetForTests() {
        held = false
    }

    fun noteRemoved(casting: Boolean, pause: () -> Unit = { PlayerHolder.player?.pause() }) {
        if (casting) return
        hold()
        pause()
        DiagnosticLog.d("ftpmusic-bt", "a2dp_removed")
        BtResumeEvents.record("a2dp_removed")
    }
}

/** Keep the media session across a recents swipe when a queue is still seated. */
internal fun shouldKeepSessionOnTaskRemoved(mediaItemCount: Int?): Boolean =
    (mediaItemCount ?: 0) > 0

/**
 * Block a focus-gain resume onto the phone speaker.
 * A new A2DP connect clears the hold before Path B calls play, including when
 * [a2dpOutputActive] is still false (Tesla). This gate does not refuse that play.
 */
internal fun shouldBlockAutomaticPlay(
    unplugHeld: Boolean,
    a2dpOutputActive: Boolean,
    userInitiated: Boolean,
    casting: Boolean = false,
): Boolean = unplugHeld && !a2dpOutputActive && !userInitiated && !casting
