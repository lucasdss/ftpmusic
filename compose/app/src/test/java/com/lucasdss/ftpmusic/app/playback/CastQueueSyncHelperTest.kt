package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.google.android.gms.cast.MediaQueueItem
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Unit tests for mapping a Cast receiver's currentItemId to the local (full)
 * queue index — the fix for the wrong-track-on-disconnect regression.
 */
class CastQueueSyncHelperTest {

    private fun playerWith(vararg ids: String): Player {
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns ids.size
        ids.forEachIndexed { i, id ->
            every { player.getMediaItemAt(i) } returns MediaItem.Builder().setMediaId(id)
                .build().withQueueEntryId(i + 1)
        }
        return player
    }

    @Test
    fun `maps receiver itemId to the local index via queueEntryId`() {
        val player = playerWith("track-a", "track-b", "track-c")

        assertEquals(0, resolveLocalIndexFromReceiverId(player, 1))
        assertEquals(1, resolveLocalIndexFromReceiverId(player, 2))
        assertEquals(2, resolveLocalIndexFromReceiverId(player, 3))
    }

    @Test
    fun `returns null for invalid item id`() {
        val player = playerWith("track-a")

        assertNull(resolveLocalIndexFromReceiverId(player, MediaQueueItem.INVALID_ITEM_ID))
    }

    @Test
    fun `falls back to mediaId hashCode for unstamped items`() {
        val player = mockk<Player>(relaxed = true)
        val raw = MediaItem.Builder().setMediaId("legacy").build()
        every { player.mediaItemCount } returns 1
        every { player.getMediaItemAt(0) } returns raw
        assertEquals(0, resolveLocalIndexFromReceiverId(player, "legacy".hashCode()))
    }

    @Test
    fun `returns null when the item id is not in the queue`() {
        val player = playerWith("track-a", "track-b")

        assertNull(resolveLocalIndexFromReceiverId(player, "ghost-track".hashCode()))
    }

    @Test
    fun `maps correctly even when the receiver trimmed earlier tracks`() {
        // Receiver trimmed tracks 0-2; current item "track-d" should map to
        // the FULL local queue index 3, not the receiver's index 0.
        val player = playerWith("track-a", "track-b", "track-c", "track-d")

        assertEquals(3, resolveLocalIndexFromReceiverId(player, 4))
    }

    @Test
    fun `castRemoteSizeAction reloads only when remote ahead of Dual`() {
        // Party Play Next: Dual already N+1, Exo still N, remote N+1 → sync Exo only.
        assertEquals(
            CastRemoteSizeAction.SyncExoOnly,
            castRemoteSizeAction(remoteCount = 43, exoCount = 42, dualCount = 43),
        )
        // True corruption: receiver grew past Dual.
        assertEquals(
            CastRemoteSizeAction.ReloadReceiver,
            castRemoteSizeAction(remoteCount = 44, exoCount = 42, dualCount = 43),
        )
        // Counts agree.
        assertEquals(
            CastRemoteSizeAction.None,
            castRemoteSizeAction(remoteCount = 42, exoCount = 42, dualCount = 42),
        )
        // Dual empty / unknown — keep legacy reload when remote > exo.
        assertEquals(
            CastRemoteSizeAction.ReloadReceiver,
            castRemoteSizeAction(remoteCount = 5, exoCount = 2, dualCount = 0),
        )
    }

    @Test
    fun `maps insert-assigned receiver itemId via customData entryId hint`() {
        // Play Next / Add leave itemId unassigned; receiver assigns e.g. 900 while
        // Dual keeps entryId=77 in customData.
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns 4
        every { player.getMediaItemAt(0) } returns MediaItem.Builder().setMediaId("a").build().withQueueEntryId(1)
        every { player.getMediaItemAt(1) } returns MediaItem.Builder().setMediaId("n").build().withQueueEntryId(77)
        every { player.getMediaItemAt(2) } returns MediaItem.Builder().setMediaId("b").build().withQueueEntryId(2)
        every { player.getMediaItemAt(3) } returns MediaItem.Builder().setMediaId("c").build().withQueueEntryId(3)

        assertNull(
            "without hint, receiver-assigned id must not match Dual entryIds",
            resolveLocalIndexFromReceiverId(player, 900),
        )
        assertEquals(
            1,
            resolveLocalIndexFromReceiverId(player, 900, entryIdHint = 77),
        )
    }

    @Test
    fun `entryId hint ignored when equal to receiver itemId`() {
        val player = playerWith("track-a", "track-b")
        // Identity path already wins; hint equal to itemId must not change result.
        assertEquals(1, resolveLocalIndexFromReceiverId(player, 2, entryIdHint = 2))
    }

    @Test
    fun `hint preferred when receiver itemId collides with another Dual entryId`() {
        // Receiver assigns 2 for an insert whose customData.entryId is 77, but
        // Dual row 0 already has entryId=2. Identity-first would bind the wrong row.
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns 3
        every { player.getMediaItemAt(0) } returns MediaItem.Builder().setMediaId("a").build().withQueueEntryId(2)
        every { player.getMediaItemAt(1) } returns MediaItem.Builder().setMediaId("n").build().withQueueEntryId(77)
        every { player.getMediaItemAt(2) } returns MediaItem.Builder().setMediaId("b").build().withQueueEntryId(3)

        assertEquals(
            1,
            resolveLocalIndexFromReceiverId(player, 2, entryIdHint = 77),
        )
    }
}
