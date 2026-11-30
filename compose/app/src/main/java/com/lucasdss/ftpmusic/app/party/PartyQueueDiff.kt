package com.lucasdss.ftpmusic.app.party

/**
 * Pure helpers for party Dual/Exo apply — detect single-item inserts so we can
 * avoid ExoPlayer [Player.setMediaItems] REMOVE discontinuities mid-track.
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
}
