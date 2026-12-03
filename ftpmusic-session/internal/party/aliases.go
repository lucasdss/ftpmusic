package party

import "github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/model"

// Re-export model types so HTTP handlers can keep using party.* names.
type (
	Role                   = model.Role
	Band                   = model.Band
	TransportState         = model.TransportState
	ListeningMode          = model.ListeningMode
	Permissions            = model.Permissions
	Member                 = model.Member
	QueueEntry             = model.QueueEntry
	Transport              = model.Transport
	PlaybackNode           = model.PlaybackNode
	SessionDocument        = model.SessionDocument
	HostCreds              = model.HostCreds
	CreateSessionRequest   = model.CreateSessionRequest
	JoinRequest            = model.JoinRequest
	QueueOp                = model.QueueOp
	TransportOp            = model.TransportOp
	PermissionsPatch       = model.PermissionsPatch
	PlaybackNodeRequest    = model.PlaybackNodeRequest
	HeartbeatRequest       = model.HeartbeatRequest
	KickRequest            = model.KickRequest
	CreateSessionResponse  = model.CreateSessionResponse
	JoinResponse           = model.JoinResponse
	ResolveResponse        = model.ResolveResponse
	HealthResponse         = model.HealthResponse
	ConflictError          = model.ConflictError
	LibrarySearchResult    = model.LibrarySearchResult
	LibraryArtist          = model.LibraryArtist
	LibraryAlbum           = model.LibraryAlbum
	LibrarySong            = model.LibrarySong
	LibraryAlbumDetail     = model.LibraryAlbumDetail
	LibraryArtistDetail    = model.LibraryArtistDetail
	Change                 = model.Change
	DeltaEvent             = model.DeltaEvent
	ProjectionEvent           = model.ProjectionEvent
	Suggestion                 = model.Suggestion
	SuggestionKind             = model.SuggestionKind
	SuggestionStatus           = model.SuggestionStatus
	SuggestionAction           = model.SuggestionAction
	CreateSuggestionRequest    = model.CreateSuggestionRequest
	ResolveSuggestionRequest   = model.ResolveSuggestionRequest
	SuggestionResolvedEvent    = model.SuggestionResolvedEvent
	PlayedTrack                = model.PlayedTrack
	PartyHistorySummary        = model.PartyHistorySummary
	PartyHistoryDetail         = model.PartyHistoryDetail
	SuggestionsListResponse    = model.SuggestionsListResponse
	PartyHistoryListResponse   = model.PartyHistoryListResponse
)

const (
	RoleHost  = model.RoleHost
	RoleGuest = model.RoleGuest

	BandContext  = model.BandContext
	BandPriority = model.BandPriority
	BandLate     = model.BandLate

	TransportPlaying = model.TransportPlaying
	TransportPaused  = model.TransportPaused
	TransportStopped = model.TransportStopped

	ListeningModeHostSpeaker = model.ListeningModeHostSpeaker
	ListeningModeListenAlong = model.ListeningModeListenAlong

	SuggestionPending    = model.SuggestionPending
	SuggestionAccepted   = model.SuggestionAccepted
	SuggestionDeclined   = model.SuggestionDeclined
	SuggestionSuperseded = model.SuggestionSuperseded

	SuggestionKindTrack = model.SuggestionKindTrack
	SuggestionKindAlbum = model.SuggestionKindAlbum

	SuggestionPlayNow  = model.SuggestionPlayNow
	SuggestionPlayNext = model.SuggestionPlayNext
	SuggestionAdd      = model.SuggestionAdd
	SuggestionDecline  = model.SuggestionDecline
)

// NormalizeListeningMode re-exports model.NormalizeListeningMode.
func NormalizeListeningMode(m ListeningMode) ListeningMode {
	return model.NormalizeListeningMode(m)
}
