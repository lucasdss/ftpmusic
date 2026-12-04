package com.lucasdss.ftpmusic.app.ui.playlist

import com.lucasdss.ftpmusic.app.ui.components.resolveLazyIndex
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Playlist detail pins Play/Shuffle/⋮ via stickyHeader after the cover item.
 * Tools cluster (Add/Sort/Edit) is an optional third header slot.
 */
class PlaylistDetailStickyActionsTest {

    @Test
    fun `lazy header count is cover plus sticky actions`() {
        assertEquals(2, PLAYLIST_DETAIL_LAZY_HEADER_COUNT)
        assertEquals(2, playlistDetailLazyHeaderCount(showTools = false))
        assertEquals(3, playlistDetailLazyHeaderCount(showTools = true))
    }

    @Test
    fun `first track lazy index sits after cover sticky and tools`() {
        assertEquals(
            3,
            resolveLazyIndex(
                headerCount = playlistDetailLazyHeaderCount(showTools = true),
                trackIndex = 0,
            ),
        )
        assertEquals(
            2,
            resolveLazyIndex(
                headerCount = playlistDetailLazyHeaderCount(showTools = false),
                trackIndex = 0,
            ),
        )
    }
}
