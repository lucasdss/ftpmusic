package com.lucasdss.ftpmusic.app.party

/**
 * Pure welcome/delta apply decisions — skip Dual rebuild when seed already matches.
 */
object PartyApplyPolicy {
    /**
     * Skip Dual rebuild when SSE echoes a queue Dual already mirrors.
     *
     * Entry-order changes must **never** skip: duplicate trackIds can keep the
     * same trackId list while party entryIds reorder (C7).
     */
    fun shouldSkipQueueRebuild(
        queueChanged: Boolean,
        dualTrackIds: List<String>,
        sessionTrackIds: List<String>,
        prevEntryIds: List<String>? = null,
        sessionEntryIds: List<String> = emptyList(),
    ): Boolean {
        if (!queueChanged || sessionTrackIds.isEmpty()) return false
        // Entry reorder (incl. duplicate songs) always needs applyPartyQueue.
        if (prevEntryIds != null && prevEntryIds != sessionEntryIds) return false
        return dualTrackIds == sessionTrackIds
    }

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

    /**
     * Queue-only same-entry deltas must not re-seek from stale session positionMs
     * (heartbeat projection is not applied on Android). Transport apply only when
     * transport identity/state actually changed, or Dual already matched (skip rebuild).
     */
    fun shouldApplyTransport(
        queueChanged: Boolean,
        transportChanged: Boolean,
        sameTransportEntry: Boolean,
        skipQueueRebuild: Boolean,
        localIndex: Int,
        intentStartIndex: Int,
        localPlaying: Boolean?,
        intentPlaying: Boolean,
        localPositionMs: Long?,
        intentPositionMs: Long,
    ): Boolean {
        if (skipQueueRebuild) {
            return shouldApplyTransportAfterSkip(
                localIndex = localIndex,
                intentStartIndex = intentStartIndex,
                localPlaying = localPlaying,
                intentPlaying = intentPlaying,
                localPositionMs = localPositionMs,
                intentPositionMs = intentPositionMs,
            )
        }
        if (queueChanged && sameTransportEntry && !transportChanged) {
            return false
        }
        return transportChanged || queueChanged
    }

    /**
     * Reject seating at an earlier index when the delta did not change transport
     * entry (stale session after local AUTO). User previous/playEntry always
     * changes entryId, so those remain allowed.
     */
    fun shouldRejectEarlierIndex(
        localIndex: Int,
        intentStartIndex: Int,
        transportEntryChanged: Boolean,
    ): Boolean =
        intentStartIndex < localIndex && !transportEntryChanged

    /**
     * Seat index for queue/transport apply — clamp to local when rejecting regress.
     */
    fun effectiveStartIndex(
        localIndex: Int,
        intentStartIndex: Int,
        transportEntryChanged: Boolean,
    ): Int =
        if (shouldRejectEarlierIndex(localIndex, intentStartIndex, transportEntryChanged)) {
            localIndex
        } else {
            intentStartIndex
        }

    /**
     * Host-immediate CAS apply: drop stale revs (N+1 after SSE N+2) and no-op
     * identical transport/volume at the same revision.
     */
    fun shouldApplyHostCasSession(
        prev: PartySessionDocument?,
        session: PartySessionDocument,
    ): Boolean {
        if (prev != null && session.revision < prev.revision) return false
        if (prev != null && prev.revision == session.revision) {
            // Same rev: only no-op when queue+transport+volume are identical
            // (queue-only Ok must still reach Dual).
            if (!PartyQueueApplier.queueChanged(prev, session) &&
                !PartyQueueApplier.transportChanged(prev, session) &&
                !PartyQueueApplier.volumeChanged(prev, session)
            ) {
                return false
            }
        }
        return true
    }

    /** Dual mediaIds must match session trackId order (SoT invariant). */
    fun dualMatchesSessionTrackIds(
        dualTrackIds: List<String>,
        sessionTrackIds: List<String>,
    ): Boolean = dualTrackIds == sessionTrackIds
}
