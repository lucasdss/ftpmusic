package model

import "time"

// Role distinguishes host vs guest members.
type Role string

const (
	RoleHost  Role = "host"
	RoleGuest Role = "guest"
)

// Band hints where a queued track should land on the playback node.
type Band string

const (
	BandContext  Band = "CONTEXT"
	BandPriority Band = "PRIORITY"
	BandLate     Band = "LATE"
)

// TransportState is the intended playback state stored in the session SoT.
type TransportState string

const (
	TransportPlaying TransportState = "playing"
	TransportPaused  TransportState = "paused"
	TransportStopped TransportState = "stopped"
)

// ListeningMode selects host-speaker vs listen-along party audio posture.
type ListeningMode string

const (
	ListeningModeHostSpeaker ListeningMode = "host_speaker"
	ListeningModeListenAlong ListeningMode = "listen_along"
)

// NormalizeListeningMode returns a valid mode; empty/unknown → host_speaker.
func NormalizeListeningMode(m ListeningMode) ListeningMode {
	switch m {
	case ListeningModeListenAlong:
		return ListeningModeListenAlong
	default:
		return ListeningModeHostSpeaker
	}
}

// Permissions controls guest capabilities.
type Permissions struct {
	GuestsCanControlPlayback bool `json:"guestsCanControlPlayback"`
	GuestsCanReorder         bool `json:"guestsCanReorder"`
	GuestsCanSkip            bool `json:"guestsCanSkip"`
}

// Member is a joined participant.
type Member struct {
	MemberID    string    `json:"memberId"`
	Username    string    `json:"username"`
	DisplayName string    `json:"displayName"`
	Role        Role      `json:"role"`
	JoinedAt    time.Time `json:"joinedAt"`
}

// QueueEntry is a server-issued queue row.
type QueueEntry struct {
	EntryID  string `json:"entryId"`
	TrackID  string `json:"trackId"`
	Title    string `json:"title,omitempty"`
	Artist   string `json:"artist,omitempty"`
	CoverID  string `json:"coverId,omitempty"`
	Duration int    `json:"duration,omitempty"`
	QueuedBy string `json:"queuedBy"`
	Band     Band   `json:"band,omitempty"`
}

// Transport holds playback intent (not phone projection state).
type Transport struct {
	State      TransportState `json:"state"`
	TrackID    string         `json:"trackId,omitempty"`
	EntryID    string         `json:"entryId,omitempty"`
	PositionMs int64          `json:"positionMs,omitempty"`
	// Volume is host playback gain 0..1 (SPA / setVolume). Nil means unset (treat as 1).
	Volume    *float64  `json:"volume,omitempty"`
	UpdatedAt time.Time `json:"updatedAt"`
}

// PlaybackNode is the registered Android device lease.
type PlaybackNode struct {
	DeviceID string    `json:"deviceId"`
	LastSeen time.Time `json:"lastSeen"`
}

// SessionDocument is the CAS source of truth for a party.
type SessionDocument struct {
	ID             string        `json:"id"`
	JoinCode       string        `json:"joinCode"`
	HostUser       string        `json:"hostUser"`
	Revision       int64         `json:"revision"`
	ListeningMode  ListeningMode `json:"listeningMode"`
	Permissions    Permissions   `json:"permissions"`
	Members        []Member      `json:"members"`
	Queue          []QueueEntry  `json:"queue"`
	Transport      Transport     `json:"transport"`
	PlaybackNode   *PlaybackNode `json:"playbackNode,omitempty"`
	PlaylistID     string        `json:"playlistId,omitempty"`
	PinRequired    bool          `json:"pinRequired"`
	CreatedAt      time.Time     `json:"createdAt"`
	ExpiresAt      time.Time     `json:"expiresAt"`
	LastActivityAt time.Time     `json:"lastActivityAt"`
}

// HostCreds stores host-delegated Subsonic auth for library proxy (never returned to SPA).
type HostCreds struct {
	User     string
	Token    string // t
	Salt     string // s
	Password string // p (legacy; prefer t+s)
	Client   string
	Version  string
}

// CreateSessionRequest is the body for POST /sessions.
type CreateSessionRequest struct {
	SeedTrackIDs []string `json:"seedTrackIds"`
	// SeedStartIndex is the Dual playhead index within SeedTrackIDs (default 0).
	SeedStartIndex int           `json:"seedStartIndex"`
	SeedPositionMs int64         `json:"seedPositionMs"`
	SeedPlaying    bool          `json:"seedPlaying"`
	ListeningMode  ListeningMode `json:"listeningMode"`
	Pin            string        `json:"pin"`
	// IdleTTLSeconds is accepted and ignored. Idle and lifetime are server settings
	// (PARTY_IDLE_TTL and PARTY_MAX_DURATION), not per-request deadlines.
	IdleTTLSeconds int    `json:"idleTtlSeconds"`
	DisplayName    string `json:"displayName"`
}

// JoinRequest is the body for POST /sessions/{id}/join.
type JoinRequest struct {
	JoinCode    string `json:"joinCode"`
	Pin         string `json:"pin"`
	DisplayName string `json:"displayName"`
}

// QueueOp is a queue mutation.
type QueueOp struct {
	Op               string `json:"op"`
	TrackID          string `json:"trackId"`
	EntryID          string `json:"entryId"`
	Band             Band   `json:"band"`
	ToIndex          *int   `json:"toIndex"`
	ExpectedRevision int64  `json:"expectedRevision"`
	ClientTag        string `json:"clientTag"`
	// Optional metadata filled by handler after library validate.
	Title    string `json:"-"`
	Artist   string `json:"-"`
	CoverID  string `json:"-"`
	Duration int    `json:"-"`
}

// TransportOp is a transport intent mutation.
type TransportOp struct {
	Op               string   `json:"op"`
	EntryID          string   `json:"entryId"`
	PositionMs       *int64   `json:"positionMs"`
	Volume           *float64 `json:"volume"`
	ExpectedRevision int64    `json:"expectedRevision"`
	ClientTag        string   `json:"clientTag"`
}

// PermissionsPatch updates guest permissions.
type PermissionsPatch struct {
	GuestsCanControlPlayback *bool `json:"guestsCanControlPlayback"`
	GuestsCanReorder         *bool `json:"guestsCanReorder"`
	GuestsCanSkip            *bool `json:"guestsCanSkip"`
	ExpectedRevision         int64 `json:"expectedRevision"`
}

// PlaybackNodeRequest registers/refreshes the host playback device.
type PlaybackNodeRequest struct {
	DeviceID string `json:"deviceId"`
}

// HeartbeatRequest is a projection ack from the Android node.
type HeartbeatRequest struct {
	PositionMs     *int64         `json:"positionMs"`
	TransportState TransportState `json:"transportState"`
	TrackID        string         `json:"trackId"`
	EntryID        string         `json:"entryId"`
	// TransportUpdatedAt is the transport.updatedAt the node sampled against.
	// A sample taken before a newer seek is ignored for position.
	TransportUpdatedAt time.Time `json:"transportUpdatedAt,omitempty"`
}

// KickRequest removes a member.
type KickRequest struct {
	MemberID         string `json:"memberId"`
	ExpectedRevision int64  `json:"expectedRevision"`
}

// SuggestionStatus is the lifecycle of a Mode B track suggestion.
type SuggestionStatus string

const (
	SuggestionPending    SuggestionStatus = "pending"
	SuggestionAccepted   SuggestionStatus = "accepted"
	SuggestionDeclined   SuggestionStatus = "declined"
	SuggestionSuperseded SuggestionStatus = "superseded"
)

// SuggestionAction is the host resolve choice.
type SuggestionAction string

const (
	SuggestionPlayNow  SuggestionAction = "play_now"
	SuggestionPlayNext SuggestionAction = "play_next"
	SuggestionAdd      SuggestionAction = "add"
	SuggestionDecline  SuggestionAction = "decline"
)

// SuggestionKind distinguishes track vs album suggestions.
type SuggestionKind string

const (
	SuggestionKindTrack SuggestionKind = "track"
	SuggestionKindAlbum SuggestionKind = "album"
)

// Suggestion is a Mode B guest track/album suggestion (pending or resolved).
type Suggestion struct {
	ID                  string           `json:"id"`
	SessionID           string           `json:"sessionId,omitempty"`
	Kind                SuggestionKind   `json:"kind,omitempty"`
	TrackID             string           `json:"trackId"`
	AlbumID             string           `json:"albumId,omitempty"`
	TrackCount          int              `json:"trackCount,omitempty"`
	Title               string           `json:"title,omitempty"`
	Artist              string           `json:"artist,omitempty"`
	CoverID             string           `json:"coverId,omitempty"`
	Duration            int              `json:"duration,omitempty"`
	SuggestedByMemberID string           `json:"suggestedByMemberId"`
	SuggestedByName     string           `json:"suggestedByName,omitempty"`
	Status              SuggestionStatus `json:"status"`
	Action              SuggestionAction `json:"action,omitempty"`
	CreatedAt           time.Time        `json:"createdAt"`
	ResolvedAt          *time.Time       `json:"resolvedAt,omitempty"`
}

// PlayedTrack is a transport-driven listen log row for a live or archived party.
type PlayedTrack struct {
	ID        string     `json:"id"`
	SessionID string     `json:"sessionId,omitempty"`
	TrackID   string     `json:"trackId"`
	EntryID   string     `json:"entryId,omitempty"`
	Title     string     `json:"title,omitempty"`
	Artist    string     `json:"artist,omitempty"`
	CoverID   string     `json:"coverId,omitempty"`
	Duration  int        `json:"duration,omitempty"`
	StartedAt time.Time  `json:"startedAt"`
	EndedAt   *time.Time `json:"endedAt,omitempty"`
	Source    string     `json:"source,omitempty"` // transport | seed
}

// PartyHistorySummary is a host-visible ended-party list row.
type PartyHistorySummary struct {
	ID            string        `json:"id"`
	SessionID     string        `json:"sessionId"`
	HostUser      string        `json:"hostUser"`
	JoinCode      string        `json:"joinCode"`
	ListeningMode ListeningMode `json:"listeningMode"`
	StartedAt     time.Time     `json:"startedAt"`
	EndedAt       time.Time     `json:"endedAt"`
	EndReason     string        `json:"endReason"`
	MemberCount   int           `json:"memberCount"`
	PlayedCount   int           `json:"playedCount"`
	SuggestCount  int           `json:"suggestCount"`
}

// PartyHistoryDetail is a full archived party for the matching host.
type PartyHistoryDetail struct {
	PartyHistorySummary
	Members     []Member      `json:"members"`
	Played      []PlayedTrack `json:"played"`
	Suggestions []Suggestion  `json:"suggestions"`
}

// SuggestionsListResponse is GET …/sessions/{id}/suggestions.
type SuggestionsListResponse struct {
	Suggestions []Suggestion `json:"suggestions"`
}

// PartyHistoryListResponse is GET /rest/ext/party/history.
type PartyHistoryListResponse struct {
	Items []PartyHistorySummary `json:"items"`
}

// CreateSuggestionRequest is POST …/suggestions (trackId XOR albumId).
type CreateSuggestionRequest struct {
	TrackID string `json:"trackId,omitempty"`
	AlbumID string `json:"albumId,omitempty"`
}

// ResolveSuggestionRequest is POST …/suggestions/{id}/resolve.
type ResolveSuggestionRequest struct {
	Action           SuggestionAction `json:"action"`
	ExpectedRevision int64            `json:"expectedRevision"`
}

// SuggestionResolvedEvent is SSE suggestion_resolved payload.
type SuggestionResolvedEvent struct {
	SuggestionID string           `json:"suggestionId"`
	Status       SuggestionStatus `json:"status"`
	Action       SuggestionAction `json:"action"`
	TrackID      string           `json:"trackId,omitempty"`
}

// CreateSessionResponse is returned on party create.
type CreateSessionResponse struct {
	Session     SessionDocument `json:"session"`
	JoinCode    string          `json:"joinCode"`
	MemberToken string          `json:"memberToken"`
	MemberID    string          `json:"memberId"`
	SPAURL      string          `json:"spaUrl"`
	EventsURL   string          `json:"eventsUrl"`
}

// JoinResponse is returned on successful join.
type JoinResponse struct {
	Session     SessionDocument `json:"session"`
	MemberToken string          `json:"memberToken"`
	MemberID    string          `json:"memberId"`
	EventsURL   string          `json:"eventsUrl"`
}

// ResolveResponse maps a join code to session endpoints.
type ResolveResponse struct {
	SessionID   string `json:"sessionId"`
	EventsURL   string `json:"eventsUrl"`
	SPAURL      string `json:"spaUrl"`
	PinRequired bool   `json:"pinRequired"`
}

// HealthResponse is the feature-detect payload.
// Version is the REST ext API generation ("1"); ProtocolVersion matches SSE
// welcome.protocolVersion (ADR-0178 compact deltas = 2).
// Capabilities lists optional features (party, library.upload, …). Absent or
// empty means the client must not enable those surfaces (ND-only bases).
type HealthResponse struct {
	OK              bool     `json:"ok"`
	Version         string   `json:"version"`
	ProtocolVersion int      `json:"protocolVersion"`
	NDReachable     bool     `json:"ndReachable"`
	Push            string   `json:"push"`
	Build           string   `json:"build,omitempty"`
	Capabilities    []string `json:"capabilities"`
}

// Well-known capability tokens advertised on /rest/ext/party/health.
const (
	CapParty            = "party"
	CapPartyListenAlong = "party.listen_along"
	CapLibraryUpload    = "library.upload"
	CapLibraryPair      = "library.pair"
)

// ConflictError carries a 409 snapshot.
type ConflictError struct {
	Session SessionDocument
}

func (e *ConflictError) Error() string { return "revision conflict" }

// LibrarySearchResult is a redacted host-mediated search payload.
type LibrarySearchResult struct {
	Artists []LibraryArtist `json:"artists"`
	Albums  []LibraryAlbum  `json:"albums"`
	Songs   []LibrarySong   `json:"songs"`
}

// LibraryArtist is a redacted artist hit.
type LibraryArtist struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	CoverID string `json:"coverId"`
}

// LibraryAlbum is a redacted album hit.
type LibraryAlbum struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	Artist  string `json:"artist"`
	CoverID string `json:"coverId"`
}

// LibrarySong is a redacted song hit.
type LibrarySong struct {
	ID       string `json:"id"`
	Title    string `json:"title"`
	Artist   string `json:"artist"`
	Album    string `json:"album"`
	CoverID  string `json:"coverId"`
	Duration int    `json:"duration"`
}

// LibraryAlbumDetail includes tracks.
type LibraryAlbumDetail struct {
	LibraryAlbum
	Tracks []LibrarySong `json:"tracks"`
}

// LibraryArtistDetail is getArtist redaction (artist + albums).
type LibraryArtistDetail struct {
	Artist LibraryArtist  `json:"artist"`
	Albums []LibraryAlbum `json:"albums"`
}

// Change is a typed delta payload for SSE.
type Change struct {
	Type string `json:"type"`
	Data any    `json:"data,omitempty"`
}

// DeltaEvent is pushed after a successful CAS write.
type DeltaEvent struct {
	Revision  int64            `json:"revision"`
	Changes   []Change         `json:"changes"`
	ClientTag string           `json:"clientTag,omitempty"`
	Session   *SessionDocument `json:"session,omitempty"`
}

// ProjectionEvent is pushed after a playback-node heartbeat (no CAS revision bump).
type ProjectionEvent struct {
	PositionMs int64          `json:"positionMs"`
	State      TransportState `json:"state"`
	TrackID    string         `json:"trackId,omitempty"`
	EntryID    string         `json:"entryId,omitempty"`
	UpdatedAt  time.Time      `json:"updatedAt,omitempty"`
	LastSeen   time.Time      `json:"lastSeen"`
}
