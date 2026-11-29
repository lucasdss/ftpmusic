package com.lucasdss.ftpmusic.app.party

/**
 * Pure mapping from a party session snapshot to a Dual/player intent.
 * Unit-tested without Android runtime.
 */
object PartyQueueApplier {
    fun toIntent(session: PartySessionDocument): PartyPlaybackIntent {
        val trackIds = session.queue.map { it.trackId }
        val titles = session.queue.map { it.title }
        val artists = session.queue.map { it.artist }
        val startIndex = session.queue.indexOfFirst { it.entryId == session.transport.entryId }
            .takeIf { it >= 0 }
            ?: session.queue.indexOfFirst { it.trackId == session.transport.trackId }.takeIf { it >= 0 }
            ?: 0
        return PartyPlaybackIntent(
            trackIds = trackIds,
            titles = titles,
            artists = artists,
            startIndex = startIndex.coerceIn(0, (trackIds.size - 1).coerceAtLeast(0)),
            playing = session.transport.state.equals("playing", ignoreCase = true),
            positionMs = session.transport.positionMs,
            revision = session.revision,
        )
    }

    /** True when [next] differs enough from [prev] that Dual should rebuild. */
    fun queueChanged(prev: PartySessionDocument?, next: PartySessionDocument): Boolean {
        if (prev == null) return true
        if (prev.revision == next.revision) return false
        if (prev.queue.size != next.queue.size) return true
        return prev.queue.zip(next.queue).any { (a, b) ->
            a.entryId != b.entryId || a.trackId != b.trackId
        } || prev.transport.entryId != next.transport.entryId
    }

    fun transportChanged(prev: PartySessionDocument?, next: PartySessionDocument): Boolean {
        if (prev == null) return true
        return prev.transport.state != next.transport.state ||
            prev.transport.positionMs != next.transport.positionMs ||
            prev.transport.entryId != next.transport.entryId
    }
}
