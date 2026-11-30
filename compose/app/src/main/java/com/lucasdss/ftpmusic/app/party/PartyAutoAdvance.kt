package com.lucasdss.ftpmusic.app.party

/**
 * Pure gate for CAS-syncing party transport after a local Exo AUTO transition.
 * Prevents session entryId from lagging behind the player (Class C desync).
 */
object PartyAutoAdvance {
    /** ExoPlayer [Player.MEDIA_ITEM_TRANSITION_REASON_AUTO]. */
    const val REASON_AUTO = 1

    fun shouldCasSync(
        partyActive: Boolean,
        nodeApplying: Boolean,
        transitionReason: Int,
        sessionEntryId: String?,
        newEntryId: String?,
    ): Boolean {
        if (!partyActive || nodeApplying) return false
        if (transitionReason != REASON_AUTO) return false
        if (newEntryId.isNullOrBlank()) return false
        if (sessionEntryId == newEntryId) return false
        return true
    }
}
