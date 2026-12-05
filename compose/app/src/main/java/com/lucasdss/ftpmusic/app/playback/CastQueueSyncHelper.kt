package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.Player

/**
 * Map a Cast receiver's `currentItemId` to the LOCAL (full) queue index by
 * matching [queueEntryId] (Cast `setItemId` on queueLoad). Returns null when the
 * item is unknown or `INVALID_ITEM_ID`.
 *
 * @param entryIdHint Dual [queueEntryId] when the receiver assigned a different
 *   itemId on `queueInsertItems` (inserts leave itemId unassigned). Pass
 *   `customData.entryId` from [com.google.android.gms.cast.framework.media.MediaQueue].
 *
 * Fallback: `mediaId.hashCode()` for unstamped pre-0040 items.
 */
internal fun resolveLocalIndexFromReceiverId(
    player: Player,
    receiverItemId: Int,
    entryIdHint: Int? = null,
): Int? {
    if (receiverItemId == com.google.android.gms.cast.MediaQueueItem.INVALID_ITEM_ID) return null
    // Prefer customData.entryId when it differs from the receiver-assigned id —
    // inserts leave itemId unassigned and the new id can collide with another
    // Dual entryId in the same int space.
    val hint = entryIdHint?.takeIf { it > 0 && it != receiverItemId }
    if (hint != null) {
        val byHint = (0 until player.mediaItemCount).firstOrNull { i ->
            player.getMediaItemAt(i).queueEntryId() == hint
        }
        if (byHint != null) return byHint
    }
    val byEntry = (0 until player.mediaItemCount).firstOrNull { i ->
        player.getMediaItemAt(i).queueEntryId() == receiverItemId
    }
    if (byEntry != null) return byEntry
    return (0 until player.mediaItemCount).firstOrNull { i ->
        val item = player.getMediaItemAt(i)
        !item.hasQueueEntryId() && item.mediaId.hashCode() == receiverItemId
    }
}
