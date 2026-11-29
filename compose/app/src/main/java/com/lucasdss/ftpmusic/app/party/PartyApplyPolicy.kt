package com.lucasdss.ftpmusic.app.party

/**
 * Pure welcome/delta apply decisions — skip Dual rebuild when seed already matches.
 */
object PartyApplyPolicy {
    fun shouldSkipQueueRebuild(
        queueChanged: Boolean,
        dualTrackIds: List<String>,
        sessionTrackIds: List<String>,
    ): Boolean =
        queueChanged &&
            sessionTrackIds.isNotEmpty() &&
            dualTrackIds == sessionTrackIds

    /**
     * When queue rebuild was skipped because Dual already matches, only nudge
     * transport if play/pause or position diverges beyond [seekThresholdMs].
     */
    fun shouldApplyTransportAfterSkip(
        localIndex: Int,
        intentStartIndex: Int,
        localPlaying: Boolean?,
        intentPlaying: Boolean,
        localPositionMs: Long?,
        intentPositionMs: Long,
        seekThresholdMs: Long = 2_000L,
    ): Boolean {
        if (localIndex != intentStartIndex) return true
        if (localPlaying != null && localPlaying != intentPlaying) return true
        if (localPositionMs == null) return true
        return kotlin.math.abs(localPositionMs - intentPositionMs) > seekThresholdMs
    }
}
