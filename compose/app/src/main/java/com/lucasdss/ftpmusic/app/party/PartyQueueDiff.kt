package com.lucasdss.ftpmusic.app.party

/**
 * Pure helpers for party Dual/Exo apply — detect single-item inserts/moves so we
 * can avoid ExoPlayer [Player.setMediaItems] REMOVE discontinuities mid-track.
 */
object PartyQueueDiff {
    /**
     * If [newIds] equals [oldIds] with exactly one inserted element, returns the
     * insert index in [newIds]. Otherwise null (reorder, remove, multi-diff, replace).
     */
    fun singleInsertIndex(oldIds: List<String>, newIds: List<String>): Int? {
        if (newIds.size != oldIds.size + 1) return null
        var oi = 0
        var insertAt = -1
        for (ni in newIds.indices) {
            if (oi < oldIds.size && newIds[ni] == oldIds[oi]) {
                oi++
            } else if (insertAt < 0) {
                insertAt = ni
            } else {
                return null
            }
        }
        if (oi != oldIds.size) return null
        return if (insertAt >= 0) insertAt else newIds.lastIndex
    }

    /**
     * If [newIds] is [oldIds] with exactly one element moved, returns
     * `(fromIndexInOld, toIndexInNew)`. Otherwise null.
     */
    fun singleMove(oldIds: List<String>, newIds: List<String>): Pair<Int, Int>? {
        if (oldIds.size != newIds.size || oldIds.isEmpty()) return null
        if (oldIds == newIds) return null
        if (oldIds.toSet().size != oldIds.size) return null
        if (newIds.toSet().size != newIds.size) return null

        var i = 0
        while (i < oldIds.size && oldIds[i] == newIds[i]) i++
        var j = oldIds.lastIndex
        while (j >= 0 && oldIds[j] == newIds[j]) j--
        if (i > j) return null

        // Moved forward: old[i] lands at new[j]; middle shifts left.
        if (oldIds[i] == newIds[j] &&
            oldIds.subList(i + 1, j + 1) == newIds.subList(i, j)
        ) {
            return i to j
        }
        // Moved backward: old[j] lands at new[i]; middle shifts right.
        if (oldIds[j] == newIds[i] &&
            oldIds.subList(i, j) == newIds.subList(i + 1, j + 1)
        ) {
            return j to i
        }
        return null
    }

    /**
     * Decompose a same-length unique-id permutation into sequential
     * `(from,to)` moves using removeAt+add semantics (matches Exo
     * [Player.moveMediaItem] / Dual.move). Caps at [maxMoves]; returns null
     * when over budget, duplicates, or non-permutation. Identical lists →
     * empty list. Prefer [singleMove] for the one-move case (same result).
     *
     * Cast callers must not emit N [CastQueueAction.Move] for one SSE delta
     * (ADR-0031 / castAck); use local Exo only until a multi-Move ack design.
     */
    fun decomposeMoves(
        oldIds: List<String>,
        newIds: List<String>,
        maxMoves: Int = MAX_DECOMPOSE_MOVES,
    ): List<Pair<Int, Int>>? {
        if (oldIds.size != newIds.size || oldIds.isEmpty()) return null
        if (oldIds == newIds) return emptyList()
        if (oldIds.toSet().size != oldIds.size) return null
        if (newIds.toSet().size != newIds.size) return null
        if (oldIds.toSet() != newIds.toSet()) return null

        singleMove(oldIds, newIds)?.let { return listOf(it) }

        val cur = oldIds.toMutableList()
        val moves = ArrayList<Pair<Int, Int>>(maxMoves)
        for (i in newIds.indices) {
            if (cur[i] == newIds[i]) continue
            val j = cur.indexOf(newIds[i])
            if (j < 0) return null
            val id = cur.removeAt(j)
            cur.add(i, id)
            moves += j to i
            if (moves.size > maxMoves) return null
        }
        if (cur != newIds) return null
        return moves
    }

    const val MAX_DECOMPOSE_MOVES: Int = 3

    /**
     * Prefer live Exo position when the seated track is already playing so
     * stale session [positionMs] does not rewind the playhead on queue rewrite.
     */
    fun seatPositionMs(
        currentMediaId: String?,
        seatTrackId: String?,
        livePositionMs: Long?,
        sessionPositionMs: Long,
    ): Long {
        val live = livePositionMs?.coerceAtLeast(0L)
        return if (
            !currentMediaId.isNullOrBlank() &&
            currentMediaId == seatTrackId &&
            live != null
        ) {
            live
        } else {
            sessionPositionMs.coerceAtLeast(0L)
        }
    }

    /**
     * True when Dual industry layout (CONTEXT through the anchor, then the
     * PRIORITY block, then the rest of CONTEXT, then LATE) equals the flat
     * session order. Play Next FIFO after the current CONTEXT row matches.
     * A PRIORITY row already behind the playhead does not — callers must keep
     * flat CONTEXT instead of [DualQueueManager.restoreEntries], which would
     * reshuffle.
     */
    fun bandsPreserveFlatOrder(mediaIds: List<String>, bands: List<String>): Boolean {
        if (mediaIds.size != bands.size || mediaIds.isEmpty()) return false
        val ctx = mutableListOf<String>()
        val pri = mutableListOf<String>()
        val lat = mutableListOf<String>()
        var anchor = -1
        var seenPriority = false
        for (i in mediaIds.indices) {
            when (bands[i].uppercase()) {
                "LATE" -> lat.add(mediaIds[i])
                "PRIORITY" -> {
                    seenPriority = true
                    pri.add(mediaIds[i])
                }
                else -> {
                    ctx.add(mediaIds[i])
                    if (!seenPriority) anchor = ctx.lastIndex
                }
            }
        }
        val merged = ArrayList<String>(mediaIds.size)
        if (ctx.isEmpty()) {
            merged.addAll(pri)
            merged.addAll(lat)
        } else {
            val a = if (anchor >= 0) anchor else 0
            merged.addAll(ctx.subList(0, a + 1))
            merged.addAll(pri)
            if (a + 1 <= ctx.lastIndex) merged.addAll(ctx.subList(a + 1, ctx.size))
            merged.addAll(lat)
        }
        return merged == mediaIds
    }
}
