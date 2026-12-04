package com.lucasdss.ftpmusic.app.ui.album

import com.lucasdss.ftpmusic.app.ui.components.resolveLazyIndex
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Album detail pins Play/Shuffle/⋮ via stickyHeader after the square cover.
 * Rating (and optional public / soft-error / Desired) sit below sticky.
 */
class AlbumDetailStickyActionsTest {

    @Test
    fun `base sticky header count is cover plus actions`() {
        assertEquals(2, ALBUM_DETAIL_LAZY_HEADER_COUNT)
    }

    @Test
    fun `with tracks rating only counts cover sticky rating`() {
        assertEquals(
            3,
            albumDetailLazyHeaderCount(
                hasTracks = true,
                showPublicRating = false,
                showSoftError = false,
                showDesired = false,
            ),
        )
    }

    @Test
    fun `empty album has cover plus rating without sticky`() {
        assertEquals(
            2,
            albumDetailLazyHeaderCount(
                hasTracks = false,
                showPublicRating = false,
                showSoftError = false,
                showDesired = false,
            ),
        )
    }

    @Test
    fun `first track index skips cover sticky rating and extras`() {
        val headers = albumDetailLazyHeaderCount(
            hasTracks = true,
            showPublicRating = true,
            showSoftError = false,
            showDesired = true,
        )
        assertEquals(5, headers)
        assertEquals(5, resolveLazyIndex(headerCount = headers, trackIndex = 0))
        assertEquals(8, resolveLazyIndex(headerCount = headers, trackIndex = 3))
    }
}
