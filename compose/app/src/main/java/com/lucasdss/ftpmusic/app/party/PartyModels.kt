package com.lucasdss.ftpmusic.app.party

/** Party audio posture set at create (immutable for the session). */
enum class PartyListeningMode(val wire: String) {
    HostSpeaker("host_speaker"),
    ListenAlong("listen_along");

    companion object {
        fun fromWire(raw: String?): PartyListeningMode =
            entries.firstOrNull { it.wire.equals(raw, ignoreCase = true) } ?: HostSpeaker
    }
}

data class PartyMember(
    val memberId: String,
    val username: String = "",
    val displayName: String = "",
    val role: String = "guest",
    val joinedAt: String = "",
) {
    val isHost: Boolean get() = role.equals("host", ignoreCase = true)
    val label: String get() = displayName.ifBlank { username }.ifBlank { "Guest" }
}

/** Minimal session document fields the playback node needs. */
data class PartySessionDocument(
    val id: String,
    val joinCode: String,
    val revision: Long,
    val queue: List<PartyQueueEntry>,
    val transport: PartyTransport,
    val spaUrl: String = "",
    val listeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
    val members: List<PartyMember> = emptyList(),
)

data class PartyQueueEntry(
    val entryId: String,
    val trackId: String,
    val title: String = "",
    val artist: String = "",
    val coverId: String = "",
    val duration: Int = 0,
    val band: String = "CONTEXT",
    /** Username of the member who queued this entry (wire `queuedBy`). */
    val queuedBy: String? = null,
)

data class PartyTransport(
    val state: String,
    val trackId: String = "",
    val entryId: String = "",
    val positionMs: Long = 0L,
    /** Host playback gain 0..1 when set by SPA/host setVolume CAS. */
    val volume: Float? = null,
    /** Server transport.updatedAt (RFC3339). Heartbeats echo this so a pre-seek sample is dropped. */
    val updatedAt: String = "",
)

data class PartyProjectionEvent(
    val positionMs: Long? = null,
    val state: String = "",
    val trackId: String = "",
    val entryId: String = "",
    val updatedAt: String = "",
)

data class PartyHealth(
    val ok: Boolean,
    val ndReachable: Boolean,
    val push: String = "sse",
    /** SSE/CAS wire contract; absent on legacy sidecars → 0. */
    val protocolVersion: Int = 0,
    /** REST ext generation ("1"); empty when health missing. */
    val version: String = "",
    /** Gateway build stamp; empty when unavailable. */
    val build: String = "",
    /** Feature tokens from /rest/ext/party/health; empty = ND-only or legacy. */
    val capabilities: List<String> = emptyList(),
) {
    /** Party chrome: protocol floor, plus `party` when capabilities are advertised. */
    fun isUsable(): Boolean {
        if (!ok || protocolVersion < EXPECTED_PROTOCOL_VERSION) return false
        if (capabilities.isEmpty()) return true // pre-capabilities sidecars
        return hasCapability(CAP_PARTY)
    }

    fun isLibraryUploadAvailable(): Boolean =
        ok && hasCapability(CAP_LIBRARY_UPLOAD)

    fun hasCapability(token: String): Boolean =
        capabilities.any { it.equals(token, ignoreCase = true) }

    fun isProtocolOutdated(): Boolean =
        ok && protocolVersion < EXPECTED_PROTOCOL_VERSION

    companion object {
        /** Matches SSE welcome.protocolVersion (ADR-0178 compact deltas). */
        const val EXPECTED_PROTOCOL_VERSION: Int = 2
        const val CAP_PARTY = "party"
        const val CAP_PARTY_LISTEN_ALONG = "party.listen_along"
        const val CAP_LIBRARY_UPLOAD = "library.upload"
        const val CAP_LIBRARY_PAIR = "library.pair"
    }
}

data class PartyCreateResult(
    val session: PartySessionDocument,
    val memberToken: String,
    val memberId: String,
    val spaUrl: String,
    val eventsUrl: String,
)

/** Mode B guest track/album suggestion (pending or resolved). */
data class PartySuggestion(
    val id: String,
    val trackId: String,
    val title: String = "",
    val artist: String = "",
    val coverId: String = "",
    val duration: Int = 0,
    val suggestedByMemberId: String = "",
    val suggestedByName: String = "",
    val status: String = "pending",
    val action: String = "",
    /** "track" (default) or "album". */
    val kind: String = "track",
    val albumId: String = "",
    val trackCount: Int = 0,
) {
    val isAlbum: Boolean
        get() = kind.equals("album", ignoreCase = true) || albumId.isNotBlank()
    val isPending: Boolean
        get() = status.equals("pending", ignoreCase = true)
}

data class PartyHistorySummary(
    val id: String,
    val sessionId: String = "",
    val hostUser: String = "",
    val joinCode: String = "",
    val listeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
    val startedAt: String = "",
    val endedAt: String = "",
    val endReason: String = "",
    val memberCount: Int = 0,
    val playedCount: Int = 0,
    val suggestCount: Int = 0,
)

data class PartyPlayedTrack(
    val id: String = "",
    val trackId: String = "",
    val entryId: String = "",
    val title: String = "",
    val artist: String = "",
    val coverId: String = "",
    val duration: Int = 0,
    val startedAt: String = "",
    val endedAt: String = "",
)

data class PartyHistoryDetail(
    val summary: PartyHistorySummary,
    val members: List<PartyMember> = emptyList(),
    val played: List<PartyPlayedTrack> = emptyList(),
    val suggestions: List<PartySuggestion> = emptyList(),
)

enum class PartySuggestionAction(val wire: String) {
    PlayNow("play_now"),
    PlayNext("play_next"),
    Add("add"),
    Decline("decline"),
}

/** Playback-node heartbeat outcome (Go fails-closed on missing lease → 409). */
sealed class PartyHeartbeatResult {
    data object Ok : PartyHeartbeatResult()
    /** Lease missing — caller should re-register the playback node. */
    data object NeedsReregister : PartyHeartbeatResult()
    data class Failed(val code: Int) : PartyHeartbeatResult()
}

/** Session GET for cold-start rebind (distinguish gone vs transient). */
sealed class PartySessionFetch {
    data class Ok(val session: PartySessionDocument) : PartySessionFetch()
    /** 401/403/404/410 — clear persisted party creds (410 = soft-ended). */
    data object Gone : PartySessionFetch()
    data object Transient : PartySessionFetch()
}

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
