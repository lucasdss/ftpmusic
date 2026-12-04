package com.lucasdss.ftpmusic.app.party

/**
 * Applies playback-node projection ticks to the cached session snapshot without
 * mutating Dual/player state or bumping CAS revision.
 */
object PartyProjectionApplier {
    fun apply(
        session: PartySessionDocument?,
        projection: PartyProjectionEvent,
    ): PartySessionDocument? {
        val cur = session ?: return null
        val nextTransport = cur.transport.copy(
            positionMs = projection.positionMs ?: cur.transport.positionMs,
            state = projection.state.ifBlank { cur.transport.state },
            trackId = projection.trackId.ifBlank { cur.transport.trackId },
            entryId = projection.entryId.ifBlank { cur.transport.entryId },
            updatedAt = projection.updatedAt.ifBlank { cur.transport.updatedAt },
        )
        return if (nextTransport == cur.transport) cur else cur.copy(transport = nextTransport)
    }
}
