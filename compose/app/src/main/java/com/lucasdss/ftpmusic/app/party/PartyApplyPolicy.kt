package com.lucasdss.ftpmusic.app.party

/**
 * Pure welcome/delta apply decisions — skip Dual rebuild when seed already matches.
 */
object PartyApplyPolicy {
    const val HEARTBEAT_AFTER_POSITION_MS = 250L
    const val HEARTBEAT_PLAYING_MS = 1_000L
    const val HEARTBEAT_PAUSED_MS = 15_000L
    const val HEARTBEAT_SEEK_GAP_MS = 2_000L
    /** Must match ftpmusic-session heartbeatSeekGuard (3s). */
    const val HEARTBEAT_SETTLE_WINDOW_MS = 3_000L

    /**
     * Shorter cadence while the player has not reached a seek. Session still
     * playing keeps the 1s tick through the seek's isPlaying flicker.
     */
    fun heartbeatIntervalMs(
        sessionPlaying: Boolean,
        playerPositionMs: Long,
        sessionPositionMs: Long,
        settling: Boolean = false,
    ): Long {
        if (settling &&
            kotlin.math.abs(playerPositionMs - sessionPositionMs) > HEARTBEAT_SEEK_GAP_MS
        ) {
            return HEARTBEAT_AFTER_POSITION_MS
        }
        if (sessionPlaying) return HEARTBEAT_PLAYING_MS
        return HEARTBEAT_PAUSED_MS
    }

    /** Session position while the player is still on the pre-seek playhead. */
    fun heartbeatReportPositionMs(
        playerPositionMs: Long,
        sessionPositionMs: Long,
        settling: Boolean = false,
    ): Long {
        if (settling &&
            kotlin.math.abs(playerPositionMs - sessionPositionMs) > HEARTBEAT_SEEK_GAP_MS
        ) {
            return sessionPositionMs
        }
        return playerPositionMs
    }

    /**
     * Local shared-speaker heartbeats must sample the service-owned ExoPlayer.
     * [PlayerHolder.player] can point at a stale/cast seat while local audio
     * still advances on exo — falling back to mirrored session position then
     * freezes the authoritative playhead and later queue applies rewind.
     */
    fun <P> heartbeatSamplePlayer(
        isCasting: Boolean,
        primaryPlayer: P?,
        localExoPlayer: P?,
    ): P? = if (isCasting) primaryPlayer else (localExoPlayer ?: primaryPlayer)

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
     *
     * [considerPosition] is false for queue-only echoes: host-immediate CAS can
     * leave Dual already matching while session.positionMs is still stale near
     * zero — treating that gap as a seek rewinds the live speaker.
     */
    fun shouldApplyTransportAfterSkip(
        localIndex: Int,
        intentStartIndex: Int,
        localPlaying: Boolean?,
        intentPlaying: Boolean,
        localPositionMs: Long?,
        intentPositionMs: Long,
        seekThresholdMs: Long = 2_000L,
        considerPosition: Boolean = true,
    ): Boolean {
        if (localIndex != intentStartIndex) return true
        if (localPlaying != null && localPlaying != intentPlaying) return true
        if (!considerPosition) return false
        if (localPositionMs == null) return true
        return kotlin.math.abs(localPositionMs - intentPositionMs) > seekThresholdMs
    }

    /**
     * Queue-only same-entry deltas must not re-seek from stale session positionMs.
     * Transport apply only when transport identity/state actually changed, or Dual
     * already matched (skip rebuild).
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
                // Queue echo with Dual already matching: ignore stale playhead.
                considerPosition = transportChanged,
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

    /**
     * A seek: position moved, and play/pause, entry, track, and volume did not.
     * Volume is included so a volume nudge that still carries a drifted
     * playhead is not treated as a seek.
     */
    fun isPurePositionSeek(prev: PartyTransport?, next: PartyTransport): Boolean {
        if (prev == null) return false
        return prev.state == next.state &&
            prev.entryId == next.entryId &&
            prev.trackId == next.trackId &&
            prev.volume == next.volume &&
            prev.positionMs != next.positionMs
    }

    /**
     * Pure seeks move the player whenever the positions differ. Every other
     * apply keeps [HEARTBEAT_SEEK_GAP_MS] so a playhead about one heartbeat
     * behind does not rewind the speaker on pause or volume.
     *
     * [allowCommandSeek] is false for session→phone sync (SSE welcome /
     * snapshot). Shared Speaker phone is SoT; only host-CAS pure seeks and
     * compact SSE transport deltas (guest SPA scrub) pass true.
     */
    fun shouldSeekPlayer(
        pureSeek: Boolean,
        playerPositionMs: Long,
        sessionPositionMs: Long,
        allowCommandSeek: Boolean = true,
    ): Boolean {
        if (!allowCommandSeek) return false
        if (sessionPositionMs < 0) return false
        val delta = kotlin.math.abs(playerPositionMs - sessionPositionMs)
        return if (pureSeek) delta > 0 else delta > HEARTBEAT_SEEK_GAP_MS
    }

    /**
     * Compact SSE transport delta: revision advanced and position-only change.
     * Welcome / GET-snapshot must not use this (stale playhead after SSE gap).
     */
    fun allowSseCompactDeltaCommandSeek(
        prev: PartySessionDocument?,
        session: PartySessionDocument,
    ): Boolean {
        if (prev == null) return false
        if (session.revision <= prev.revision) return false
        return isPurePositionSeek(prev.transport, session.transport)
    }
}
