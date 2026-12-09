package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.Player

/**
 * Local party resume after a car STOP left Exo idle.
 *
 * [Player.play] on [Player.STATE_IDLE] only sets play-when-ready. Prepare when
 * the queue is still seated. Casting and a ready or buffering player are left
 * alone so a live track is not reloaded.
 */
internal fun Player.prepareIfLocalIdle(casting: Boolean) {
    if (casting) return
    if (playbackState == Player.STATE_IDLE && mediaItemCount > 0) {
        prepare()
    }
}

/**
 * Local play/pause follows the speaker, which is what the Play/Pause icon
 * shows. Cast keeps session-first: a lagging Cast player must not flip a
 * live receiver.
 *
 * Do not use [Player.playWhenReady]. After stop(), Media3 can leave it true
 * while the player is idle, and buffering is not yet the Pause icon.
 */
internal fun shouldPausePartyPlayPause(
    casting: Boolean,
    sessionPlaying: Boolean?,
    playerIsPlaying: Boolean,
): Boolean = if (casting) {
    sessionPlaying ?: playerIsPlaying
} else {
    playerIsPlaying
}
