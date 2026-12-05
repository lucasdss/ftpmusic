package com.lucasdss.ftpmusic.app.playback

/**
 * Pre-stop snapshot for Cast→local handoff (specs/cast-disconnect-handoff-plan.md).
 * Dual index must come from `currentItemId` → [resolveLocalIndexFromReceiverId],
 * never from CastPlayer's receiver-window index.
 */
internal data class CastDisconnectSnapshot(
    val dualIndex: Int,
    val positionMs: Long,
    val currentItemId: Int?,
)

/**
 * Pure helpers for Cast disconnect persistence / adopt gates — unit-testable
 * without spinning up [MediaService].
 */
internal object CastDisconnectHandoff {
    /**
     * While casting, only persist a mapped Dual index + receiver approx position.
     * Map miss → null (skip write). Never fall back to CastPlayer window index.
     * Local playback returns [localIndex] + [localPositionMs].
     * During handoff, always skip.
     */
    fun pollerPersistTarget(
        isCasting: Boolean,
        handoffActive: Boolean,
        mappedDualIndex: Int?,
        approxPositionMs: Long?,
        localIndex: Int?,
        localPositionMs: Long,
    ): Pair<Int, Long>? {
        if (handoffActive) return null
        if (isCasting) {
            val idx = mappedDualIndex ?: return null
            val pos = approxPositionMs ?: return null
            return idx to pos.coerceAtLeast(0L)
        }
        val idx = localIndex ?: return null
        return idx to localPositionMs.coerceAtLeast(0L)
    }

    /** ADR-0132 adopt / CP / pause-save must not run during Cast→local handoff. */
    fun isHandoffActive(switchingToLocal: Boolean, disconnectingManually: Boolean): Boolean =
        switchingToLocal || disconnectingManually

    /**
     * Prefer the pre-stop snapshot over Room's possibly window-poisoned index.
     */
    fun resolveRestoreSeat(
        snapshot: CastDisconnectSnapshot?,
        savedIndex: Int?,
        savedPositionMs: Long?,
        mediaItemCount: Int,
    ): Pair<Int, Long>? {
        if (mediaItemCount <= 0) return null
        val idx = snapshot?.dualIndex ?: savedIndex ?: return null
        val pos = snapshot?.positionMs ?: savedPositionMs ?: 0L
        return idx.coerceIn(0, mediaItemCount - 1) to pos.coerceAtLeast(0L)
    }
}
