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

/** Minimal session document fields the playback node needs. */
data class PartySessionDocument(
    val id: String,
    val joinCode: String,
    val revision: Long,
    val queue: List<PartyQueueEntry>,
    val transport: PartyTransport,
    val spaUrl: String = "",
    val listeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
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

/** Mode B guest track/album suggestion awaiting host resolve. */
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
    /** "track" (default) or "album". */
    val kind: String = "track",
    val albumId: String = "",
    val trackCount: Int = 0,
) {
    val isAlbum: Boolean
        get() = kind.equals("album", ignoreCase = true) || albumId.isNotBlank()
}

enum class PartySuggestionAction(val wire: String) {
    PlayNow("play_now"),
    PlayNext("play_next"),
    Add("add"),
    Decline("decline"),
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
