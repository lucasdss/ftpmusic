package com.lucasdss.ftpmusic.app.party

/** Minimal session document fields the playback node needs. */
data class PartySessionDocument(
    val id: String,
    val joinCode: String,
    val revision: Long,
    val queue: List<PartyQueueEntry>,
    val transport: PartyTransport,
    val spaUrl: String = "",
)

data class PartyQueueEntry(
    val entryId: String,
    val trackId: String,
    val title: String = "",
    val artist: String = "",
    val coverId: String = "",
    val duration: Int = 0,
    val band: String = "CONTEXT",
)

data class PartyTransport(
    val state: String,
    val trackId: String = "",
    val entryId: String = "",
    val positionMs: Long = 0L,
    /** Host playback gain 0..1 when set by SPA/host setVolume CAS. */
    val volume: Float? = null,
)

data class PartyHealth(
    val ok: Boolean,
    val ndReachable: Boolean,
    val push: String = "sse",
)

data class PartyCreateResult(
    val session: PartySessionDocument,
    val memberToken: String,
    val memberId: String,
    val spaUrl: String,
    val eventsUrl: String,
)

/** Intent derived from a session snapshot for Dual/player apply. */
data class PartyPlaybackIntent(
    val trackIds: List<String>,
    val titles: List<String>,
    val artists: List<String>,
    val startIndex: Int,
    val playing: Boolean,
    val positionMs: Long,
    val revision: Long,
)
