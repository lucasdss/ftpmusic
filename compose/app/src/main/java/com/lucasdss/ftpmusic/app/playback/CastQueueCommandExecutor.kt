package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.MediaItem
import com.google.android.gms.cast.MediaQueueItem

sealed class CastQueueAction {
    data class Add(val mediaItem: MediaItem, val beforeEntryId: Int? = null) : CastQueueAction()

    /** One RMC insert for many items — single optimistic revision / castAck (ADR-0111). */
    data class AddAll(val mediaItems: List<MediaItem>, val beforeEntryId: Int? = null) : CastQueueAction()

    /** One RMC remove for many items — receiver autoplay-tail prune (ADR-0053). */
    data class RemoveAll(val entryIds: List<Int>) : CastQueueAction()

    /**
     * CP-7 Cast prune+append as one optimistic revision: remove then insert,
     * with a single final castAck (ADR-0111). Separate RemoveAll→AddAll would
     * commit on the first ack and leave the second unable to roll back.
     */
    data class RemoveThenAddAll(
        val entryIds: List<Int>,
        val mediaItems: List<MediaItem>,
        val beforeEntryId: Int? = null,
    ) : CastQueueAction()

    data class Remove(val entryId: Int) : CastQueueAction()
    data class Move(val entryId: Int, val beforeEntryId: Int?) : CastQueueAction()
    data class JumpTo(val entryId: Int, val positionMs: Long = 0L) : CastQueueAction()
    data class ClearAndPlay(val mediaItems: List<MediaItem>, val startIndex: Int = 0, val startPositionMs: Long = 0L) :
        CastQueueAction()
}

/** Stable diagnostic token — never R8-minified simpleName alone (ADR-0111). */
internal fun castQueueActionDiag(action: CastQueueAction): String = when (action) {
    is CastQueueAction.Add -> "Add"

    is CastQueueAction.AddAll -> "AddAll count=${action.mediaItems.size}"

    is CastQueueAction.RemoveAll -> "RemoveAll count=${action.entryIds.size}"

    is CastQueueAction.RemoveThenAddAll ->
        "RemoveThenAddAll remove=${action.entryIds.size} add=${action.mediaItems.size}"

    is CastQueueAction.Remove -> "Remove"

    is CastQueueAction.Move -> "Move"

    is CastQueueAction.JumpTo -> "JumpTo"

    is CastQueueAction.ClearAndPlay -> "ClearAndPlay count=${action.mediaItems.size}"
}

interface CastQueueReceiver {
    val itemIds: Set<Int>

    /**
     * Map Dual [queueEntryId] → live receiver itemId. Default: identity when
     * the id is still in [itemIds] (queueLoad stamped entryId). Override to
     * also match customData.entryId after inserts that left itemId unassigned.
     */
    fun receiverItemId(entryId: Int): Int? = entryId.takeIf { it in itemIds }

    fun insert(item: MediaQueueItem, beforeItemId: Int)
    fun insertAll(items: Array<MediaQueueItem>, beforeItemId: Int)
    fun remove(itemId: Int)

    /** Batch remove — one RMC revision (CP-7 autoplay-tail prune). */
    fun removeAll(itemIds: IntArray)

    fun move(itemId: Int, beforeItemId: Int)
    fun jumpTo(itemId: Int, positionMs: Long = 0L)

    /** Returns true when CastPlayer accepted the replacement. */
    fun replaceThroughPlayer(items: List<MediaItem>, startIndex: Int, startPositionMs: Long): Boolean

    fun load(items: List<MediaQueueItem>, startIndex: Int, startPositionMs: Long)
}

/**
 * Executes one canonical queue action against one Cast receiver.
 *
 * Entry IDs remain stable across receiver prefix trimming. Load/ClearAndPlay
 * stamp itemId=entryId (ADR-0040). Inserts leave itemId unassigned (Cast
 * rejects pre-assigned insert ids) and resolve later via [CastQueueReceiver.receiverItemId].
 */
class CastQueueCommandExecutor(
    private val toQueueItem: (MediaItem) -> MediaQueueItem,
    private val toInsertQueueItem: (MediaItem) -> MediaQueueItem = toQueueItem,
) {
    fun execute(action: CastQueueAction, receiver: CastQueueReceiver) {
        when (action) {
            is CastQueueAction.Add -> {
                val beforeId = resolve(action.beforeEntryId, receiver)
                receiver.insert(toInsertQueueItem(action.mediaItem), beforeId)
            }

            is CastQueueAction.AddAll -> {
                if (action.mediaItems.isEmpty()) return
                val beforeId = resolve(action.beforeEntryId, receiver)
                receiver.insertAll(action.mediaItems.map(toInsertQueueItem).toTypedArray(), beforeId)
            }

            is CastQueueAction.RemoveAll -> {
                val resolved = action.entryIds.mapNotNull(receiver::receiverItemId).toIntArray()
                // Absent ids mean the receiver already trimmed the prefix; never
                // send INVALID_ITEM_ID as a removal target.
                if (resolved.isNotEmpty()) receiver.removeAll(resolved)
            }

            is CastQueueAction.RemoveThenAddAll -> {
                val resolved = action.entryIds.mapNotNull(receiver::receiverItemId).toIntArray()
                if (resolved.isNotEmpty()) receiver.removeAll(resolved)
                if (action.mediaItems.isEmpty()) return
                val beforeId = resolve(action.beforeEntryId, receiver)
                receiver.insertAll(action.mediaItems.map(toInsertQueueItem).toTypedArray(), beforeId)
            }

            is CastQueueAction.Remove -> {
                receiver.receiverItemId(action.entryId)?.let(receiver::remove)
            }

            is CastQueueAction.Move -> {
                val itemId = receiver.receiverItemId(action.entryId) ?: return
                receiver.move(itemId, resolve(action.beforeEntryId, receiver))
            }

            is CastQueueAction.JumpTo -> {
                receiver.receiverItemId(action.entryId)?.let { id ->
                    receiver.jumpTo(id, action.positionMs.coerceAtLeast(0L))
                }
            }

            is CastQueueAction.ClearAndPlay -> {
                if (action.mediaItems.isEmpty()) return
                if (receiver.replaceThroughPlayer(
                        action.mediaItems,
                        action.startIndex,
                        action.startPositionMs,
                    )
                ) {
                    return
                }
                receiver.load(
                    action.mediaItems.map(toQueueItem),
                    action.startIndex,
                    action.startPositionMs,
                )
            }
        }
    }

    private fun resolve(entryId: Int?, receiver: CastQueueReceiver): Int =
        entryId?.let(receiver::receiverItemId) ?: MediaQueueItem.INVALID_ITEM_ID
}
