package com.lucasdss.ftpmusic.app.ui.library

import com.lucasdss.ftpmusic.app.data.db.SyncStatus
import org.junit.Assert.assertEquals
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
    fun `running maps albums and tracks`() {
        val mapped = SyncStatus(
            isRunning = true,
            phase = "albums",
            albums = 12,
            albumsTotal = 100,
            trackCount = 40,
        ).toFirstSyncBanner(active = true)
        assertEquals(FirstSyncBannerState.Running(albums = 12, albumsTotal = 100, tracks = 40), mapped)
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
}
