package com.lucasdss.ftpmusic.app.ui.library

import com.lucasdss.ftpmusic.app.data.db.SyncStatus

/**
 * Ambient first-login library sync progress on Home (Substreamer-style banner).
 * Not used for Settings-triggered SyncingScreen resync.
 */
sealed class FirstSyncBannerState {
    data object Hidden : FirstSyncBannerState()

    data class Running(
        val albums: Int = 0,
        val albumsTotal: Int = 0,
        val tracks: Int = 0,
    ) : FirstSyncBannerState()

    data class Done(
        val albums: Int,
        val artists: Int,
        val tracks: Int,
    ) : FirstSyncBannerState()

    data object Error : FirstSyncBannerState()

    /** Waiting for Wi‑Fi (hardLocal) or user confirmation to use cellular. */
    data class PausedCellular(val hardLocal: Boolean) : FirstSyncBannerState()
}

/** Map [MetadataSyncWorker] status into banner state while first-login sync is owned by Home. */
fun SyncStatus.toFirstSyncBanner(active: Boolean): FirstSyncBannerState {
    if (!active) return FirstSyncBannerState.Hidden
    return when {
        // Only isRunning means in-flight. Pre-mutation cancel leaves phase="albums"
        // with isRunning=false — that must be Error (Retry), not a stuck spinner.
        isRunning ->
            FirstSyncBannerState.Running(albums = albums, albumsTotal = albumsTotal, tracks = trackCount)
        phase == "error" || phase == "failed" -> FirstSyncBannerState.Error
        // Empty server catalogs are valid — complete with zeros is Done, not Error.
        phase == "complete" ->
            FirstSyncBannerState.Done(albums = albums, artists = artists, tracks = trackCount)
        !isRunning && (albums > 0 || trackCount > 0) && drainComplete ->
            FirstSyncBannerState.Done(albums = albums, artists = artists, tracks = trackCount)
        runId > 0L -> FirstSyncBannerState.Error
        else -> FirstSyncBannerState.Running(albums = albums, albumsTotal = albumsTotal, tracks = trackCount)
    }
}
