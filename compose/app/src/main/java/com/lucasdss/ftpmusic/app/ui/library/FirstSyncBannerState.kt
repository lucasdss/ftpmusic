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
        val phase: String = "",
        val albumTracksProgress: Int = 0,
        val albumTracksProgressTotal: Int = 0,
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
    val running = FirstSyncBannerState.Running(
        albums = albums,
        albumsTotal = albumsTotal,
        tracks = trackCount,
        phase = phase,
        albumTracksProgress = albumTracksProgress,
        albumTracksProgressTotal = albumTracksProgressTotal,
    )
    return when {
        // Only isRunning means in-flight. Pre-mutation cancel leaves phase="albums"
        // with isRunning=false — that must be Error (Retry), not a stuck spinner.
        isRunning -> running
        phase == "error" || phase == "failed" -> FirstSyncBannerState.Error
        // Empty server catalogs are valid — complete with zeros is Done, not Error.
        phase == "complete" ->
            FirstSyncBannerState.Done(albums = albums, artists = artists, tracks = trackCount)
        !isRunning && (albums > 0 || trackCount > 0) && drainComplete ->
            FirstSyncBannerState.Done(albums = albums, artists = artists, tracks = trackCount)
        runId > 0L -> FirstSyncBannerState.Error
        else -> running
    }
}

/**
 * SyncingScreen job-start placeholder sets albumsTotal=1 with albums=0.
 * Banner/FGS must not show that as “0 of 1”.
 */
fun isPlaceholderAlbumTotal(albums: Int, albumsTotal: Int): Boolean =
    albumsTotal <= 1 && albums == 0

/** True when albumsTotal is a meaningful denominator for “N of M”. */
fun hasRealAlbumTotal(albums: Int, albumsTotal: Int): Boolean =
    albumsTotal > 0 && !isPlaceholderAlbumTotal(albums, albumsTotal)

sealed class FirstSyncRunningSubtitle {
    data object Working : FirstSyncRunningSubtitle()
    data class AlbumsSoFar(val count: Int) : FirstSyncRunningSubtitle()
    data class AlbumsOfTotal(val current: Int, val total: Int) : FirstSyncRunningSubtitle()
    data class TrackDrain(val current: Int, val total: Int) : FirstSyncRunningSubtitle()
    data class TracksSoFar(val count: Int) : FirstSyncRunningSubtitle()
    data class Phase(val phase: String) : FirstSyncRunningSubtitle()
}

data class FirstSyncRunningDisplay(
    val subtitle: FirstSyncRunningSubtitle,
    /** Null = no determinate bar (spinner only). */
    val barFraction: Float? = null,
)

/** Pure selector for Running banner / FGS copy + optional bar fraction. */
fun FirstSyncBannerState.Running.toDisplay(): FirstSyncRunningDisplay {
    val normalizedPhase = phase.trim().lowercase()
    return when (normalizedPhase) {
        "tracks" -> {
            if (albumTracksProgressTotal > 0) {
                FirstSyncRunningDisplay(
                    subtitle = FirstSyncRunningSubtitle.TrackDrain(
                        current = albumTracksProgress.coerceAtLeast(0),
                        total = albumTracksProgressTotal,
                    ),
                    barFraction = (albumTracksProgress.toFloat() / albumTracksProgressTotal.toFloat())
                        .coerceIn(0f, 1f),
                )
            } else if (tracks > 0) {
                FirstSyncRunningDisplay(FirstSyncRunningSubtitle.TracksSoFar(tracks))
            } else {
                FirstSyncRunningDisplay(FirstSyncRunningSubtitle.Working)
            }
        }
        "albums", "" -> albumListDisplay()
        else -> FirstSyncRunningDisplay(FirstSyncRunningSubtitle.Phase(normalizedPhase))
    }
}

private fun FirstSyncBannerState.Running.albumListDisplay(): FirstSyncRunningDisplay {
    return when {
        hasRealAlbumTotal(albums, albumsTotal) ->
            FirstSyncRunningDisplay(
                subtitle = FirstSyncRunningSubtitle.AlbumsOfTotal(
                    current = albums.coerceAtMost(albumsTotal),
                    total = albumsTotal,
                ),
                barFraction = (albums.toFloat() / albumsTotal.toFloat()).coerceIn(0f, 1f),
            )
        albums > 0 ->
            FirstSyncRunningDisplay(FirstSyncRunningSubtitle.AlbumsSoFar(albums))
        else ->
            FirstSyncRunningDisplay(FirstSyncRunningSubtitle.Working)
    }
}
