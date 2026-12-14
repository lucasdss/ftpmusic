package com.lucasdss.ftpmusic.app.ui.library

import com.lucasdss.ftpmusic.app.data.db.SyncStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstSyncBannerStateTest {

    @Test
    fun `inactive always hidden`() {
        assertEquals(
            FirstSyncBannerState.Hidden,
            SyncStatus(isRunning = true, albums = 3).toFirstSyncBanner(active = false),
        )
    }

    @Test
    fun `running maps albums tracks phase and drain`() {
        val mapped = SyncStatus(
            isRunning = true,
            phase = "tracks",
            albums = 12,
            albumsTotal = 100,
            trackCount = 40,
            albumTracksProgress = 7,
            albumTracksProgressTotal = 50,
        ).toFirstSyncBanner(active = true)
        assertEquals(
            FirstSyncBannerState.Running(
                albums = 12,
                albumsTotal = 100,
                tracks = 40,
                phase = "tracks",
                albumTracksProgress = 7,
                albumTracksProgressTotal = 50,
            ),
            mapped,
        )
    }

    @Test
    fun `cancelled mid-phase without isRunning is Error not stuck Running`() {
        assertEquals(
            FirstSyncBannerState.Error,
            SyncStatus(
                isRunning = false,
                phase = "albums",
                albums = 0,
                runId = 5L,
            ).toFirstSyncBanner(active = true),
        )
    }

    @Test
    fun `complete maps to done`() {
        val mapped = SyncStatus(
            isRunning = false,
            phase = "complete",
            albums = 50,
            artists = 10,
            trackCount = 400,
            drainComplete = true,
            runId = 2L,
        ).toFirstSyncBanner(active = true)
        assertEquals(
            FirstSyncBannerState.Done(albums = 50, artists = 10, tracks = 400),
            mapped,
        )
    }

    @Test
    fun `error phase maps to error`() {
        assertEquals(
            FirstSyncBannerState.Error,
            SyncStatus(phase = "error", runId = 1L).toFirstSyncBanner(active = true),
        )
        assertEquals(
            FirstSyncBannerState.Error,
            SyncStatus(phase = "failed", runId = 1L).toFirstSyncBanner(active = true),
        )
    }

    @Test
    fun `empty complete run is Done — empty server catalogs are valid`() {
        assertEquals(
            FirstSyncBannerState.Done(albums = 0, artists = 0, tracks = 0),
            SyncStatus(phase = "complete", isRunning = false, runId = 3L).toFirstSyncBanner(active = true),
        )
    }

    @Test
    fun `non-complete empty terminal with runId is error`() {
        assertEquals(
            FirstSyncBannerState.Error,
            SyncStatus(phase = "", isRunning = false, runId = 3L).toFirstSyncBanner(active = true),
        )
    }

    @Test
    fun `paused cellular hardLocal flag`() {
        assertTrue(FirstSyncBannerState.PausedCellular(hardLocal = true).hardLocal)
        assertTrue(!FirstSyncBannerState.PausedCellular(hardLocal = false).hardLocal)
    }

    @Test
    fun `placeholder 0 of 1 is Working not AlbumsOfTotal`() {
        val display = FirstSyncBannerState.Running(
            albums = 0,
            albumsTotal = 1,
            phase = "albums",
        ).toDisplay()
        assertEquals(FirstSyncRunningSubtitle.Working, display.subtitle)
        assertNull(display.barFraction)
    }

    @Test
    fun `albums so far when total unknown`() {
        val display = FirstSyncBannerState.Running(
            albums = 120,
            albumsTotal = 0,
            phase = "albums",
        ).toDisplay()
        assertEquals(FirstSyncRunningSubtitle.AlbumsSoFar(120), display.subtitle)
        assertNull(display.barFraction)
    }

    @Test
    fun `albums of total with real denominator`() {
        val display = FirstSyncBannerState.Running(
            albums = 12,
            albumsTotal = 100,
            phase = "albums",
        ).toDisplay()
        assertEquals(FirstSyncRunningSubtitle.AlbumsOfTotal(12, 100), display.subtitle)
        assertEquals(0.12f, display.barFraction!!, 0.001f)
    }

    @Test
    fun `tracks phase prefers drain over frozen album totals`() {
        val display = FirstSyncBannerState.Running(
            albums = 100,
            albumsTotal = 100,
            tracks = 400,
            phase = "tracks",
            albumTracksProgress = 25,
            albumTracksProgressTotal = 100,
        ).toDisplay()
        assertEquals(FirstSyncRunningSubtitle.TrackDrain(25, 100), display.subtitle)
        assertEquals(0.25f, display.barFraction!!, 0.001f)
    }

    @Test
    fun `tracks phase falls back to corpus count without drain total`() {
        val display = FirstSyncBannerState.Running(
            albums = 50,
            albumsTotal = 50,
            tracks = 900,
            phase = "tracks",
            albumTracksProgress = 0,
            albumTracksProgressTotal = 0,
        ).toDisplay()
        assertEquals(FirstSyncRunningSubtitle.TracksSoFar(900), display.subtitle)
        assertNull(display.barFraction)
    }

    @Test
    fun `other phases show phase label without bar`() {
        val display = FirstSyncBannerState.Running(
            albums = 50,
            albumsTotal = 50,
            phase = "artists",
        ).toDisplay()
        assertEquals(FirstSyncRunningSubtitle.Phase("artists"), display.subtitle)
        assertNull(display.barFraction)
    }
}
