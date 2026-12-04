package com.lucasdss.ftpmusic.app.data.backup

/** Device-idle does not mean playback and library sync are quiet. */
internal object BackupRunPolicy {
    fun shouldSkip(isPlaying: Boolean, isBuffering: Boolean, librarySyncRunning: Boolean): Boolean =
        isPlaying || isBuffering || librarySyncRunning
}
