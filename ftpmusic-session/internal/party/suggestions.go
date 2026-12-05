package party

import (
	"context"
	"fmt"
	"time"

	"github.com/google/uuid"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/kv"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/metrics"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/sse"
)

const suggestionTTL = 10 * time.Minute
const maxAlbumSuggestTracks = 100

func (s *Service) requireHostForListenAlongMutations(ctx context.Context, sessionID string, member kv.MemberRecord) error {
	doc, _, err := s.Store.GetSession(ctx, sessionID)
	if err != nil {
		return err
	}
	if NormalizeListeningMode(doc.ListeningMode) != ListeningModeListenAlong {
		return nil
	}
	if member.Role != RoleHost {
		return ErrForbidden
	}
	return nil
}

// CreateSuggestion creates a Mode B pending suggestion and fans out SSE.
// Request must include exactly one of trackId or albumId.
func (s *Service) CreateSuggestion(ctx context.Context, sessionID string, member kv.MemberRecord, req CreateSuggestionRequest) (Suggestion, error) {
	hasTrack := req.TrackID != ""
	hasAlbum := req.AlbumID != ""
	if hasTrack == hasAlbum {
		return Suggestion{}, fmt.Errorf("trackId or albumId required")
	}
	if !s.allowSearch(sessionID, member.MemberID) {
		return Suggestion{}, fmt.Errorf("rate limited")
	}
	doc, _, err := s.Store.GetSession(ctx, sessionID)
	if err != nil {
		return Suggestion{}, err
	}
	if NormalizeListeningMode(doc.ListeningMode) != ListeningModeListenAlong {
		return Suggestion{}, ErrSuggestMode
	}

	display := member.Username
	for _, m := range doc.Members {
		if m.MemberID == member.MemberID {
			if m.DisplayName != "" {
				display = m.DisplayName
			}
			break
		}
	}
	now := time.Now().UTC()
	sug := Suggestion{
		ID:                  uuid.NewString(),
		SessionID:           sessionID,
		SuggestedByMemberID: member.MemberID,
		SuggestedByName:     display,
		Status:              SuggestionPending,
		CreatedAt:           now,
	}

	if hasAlbum {
		detail, err := s.getAlbumUnlocked(ctx, sessionID, req.AlbumID)
		if err != nil {
			return Suggestion{}, fmt.Errorf("invalid album: %w", err)
		}
		if len(detail.Tracks) == 0 {
			return Suggestion{}, fmt.Errorf("album has no tracks")
		}
		if len(detail.Tracks) > maxAlbumSuggestTracks {
			return Suggestion{}, fmt.Errorf("album too large (max %d tracks)", maxAlbumSuggestTracks)
		}
		sug.Kind = SuggestionKindAlbum
		sug.AlbumID = detail.ID
		sug.TrackCount = len(detail.Tracks)
		sug.Title = detail.Name
		sug.Artist = detail.Artist
		sug.CoverID = detail.CoverID
		sug.TrackID = detail.Tracks[0].ID
		sug.Duration = detail.Tracks[0].Duration
	} else {
		creds, err := s.Store.GetHostCreds(ctx, sessionID)
		if err != nil {
			return Suggestion{}, err
		}
		song, err := s.fetchSong(ctx, creds, req.TrackID)
		if err != nil {
			return Suggestion{}, fmt.Errorf("invalid track: %w", err)
		}
		sug.Kind = SuggestionKindTrack
		sug.TrackID = song.ID
		sug.Title = song.Title
		sug.Artist = song.Artist
		sug.CoverID = song.CoverID
		sug.Duration = song.Duration
	}

	if err := s.Store.SupersedePendingForMember(ctx, sessionID, member.MemberID, sug.ID); err != nil {
		return Suggestion{}, err
	}
	if err := s.Store.PutSuggestion(ctx, sug); err != nil {
		return Suggestion{}, err
	}

	s.Hub.Broadcast(sessionID, sse.Event{Name: "suggestion", Data: sug})
	metrics.IncMutation("suggest")
	return sug, nil
}

// ListSuggestions returns pending and resolved suggestions for a live session.
func (s *Service) ListSuggestions(ctx context.Context, sessionID string, member kv.MemberRecord) ([]Suggestion, error) {
	if member.SessionID != "" && member.SessionID != sessionID {
		return nil, ErrForbidden
	}
	if _, _, err := s.Store.GetSession(ctx, sessionID); err != nil {
		return nil, err
	}
	return s.Store.ListSuggestions(ctx, sessionID)
}

// ResolveSuggestion lets the host accept/decline a pending suggestion.
func (s *Service) ResolveSuggestion(ctx context.Context, sessionID string, member kv.MemberRecord, suggestionID string, req ResolveSuggestionRequest) (SessionDocument, SuggestionResolvedEvent, error) {
	if member.Role != RoleHost {
		return SessionDocument{}, SuggestionResolvedEvent{}, ErrForbidden
	}
	doc, _, err := s.Store.GetSession(ctx, sessionID)
	if err != nil {
		return SessionDocument{}, SuggestionResolvedEvent{}, err
	}
	if NormalizeListeningMode(doc.ListeningMode) != ListeningModeListenAlong {
		return SessionDocument{}, SuggestionResolvedEvent{}, ErrSuggestMode
	}

	pending, err := s.Store.GetSuggestion(ctx, suggestionID)
	if err != nil || pending.SessionID != sessionID || pending.Status != SuggestionPending || time.Since(pending.CreatedAt) > suggestionTTL {
		return SessionDocument{}, SuggestionResolvedEvent{}, ErrSuggestionNotFound
	}

	ev := SuggestionResolvedEvent{
		SuggestionID: pending.ID,
		TrackID:      pending.TrackID,
		Action:       req.Action,
	}

	switch req.Action {
	case SuggestionDecline:
		ev.Status = SuggestionDeclined
		_ = s.markSuggestionResolved(ctx, pending.ID, SuggestionDeclined, SuggestionDecline)
		s.Hub.Broadcast(sessionID, sse.Event{Name: "suggestion_resolved", Data: ev})
		return doc, ev, nil
	case SuggestionAdd, SuggestionPlayNext, SuggestionPlayNow:
		if pending.Kind == SuggestionKindAlbum || pending.AlbumID != "" {
			return s.resolveAlbumSuggestion(ctx, sessionID, member, pending, req, ev)
		}
		return s.resolveTrackSuggestion(ctx, sessionID, member, pending, req, ev)
	default:
		return SessionDocument{}, SuggestionResolvedEvent{}, fmt.Errorf("unknown action")
	}
}

// suggestEntryID prefers a queue seat inserted in this attempt. On an idempotent
// client-tag hit (CAS retry after add committed), falls back to the last seat
// with that trackId so Play now can still call playEntry.
func suggestEntryID(beforeIDs map[string]struct{}, queue []QueueEntry, trackID string) string {
	var existing string
	for _, e := range queue {
		if e.TrackID != trackID {
			continue
		}
		if _, existed := beforeIDs[e.EntryID]; !existed {
			return e.EntryID
		}
		existing = e.EntryID
	}
	return existing
}

func (s *Service) resolveTrackSuggestion(
	ctx context.Context,
	sessionID string,
	member kv.MemberRecord,
	pending Suggestion,
	req ResolveSuggestionRequest,
	ev SuggestionResolvedEvent,
) (SessionDocument, SuggestionResolvedEvent, error) {
	creds, err := s.Store.GetHostCreds(ctx, sessionID)
	if err != nil {
		return SessionDocument{}, SuggestionResolvedEvent{}, err
	}
	if _, err := s.fetchSong(ctx, creds, pending.TrackID); err != nil {
		_ = s.markSuggestionResolved(ctx, pending.ID, SuggestionDeclined, SuggestionDecline)
		ev.Status = SuggestionDeclined
		ev.Action = SuggestionDecline
		s.Hub.Broadcast(sessionID, sse.Event{Name: "suggestion_resolved", Data: ev})
		return SessionDocument{}, ev, fmt.Errorf("invalid track")
	}
	band := BandContext
	if req.Action == SuggestionPlayNext || req.Action == SuggestionPlayNow {
		band = BandPriority
	}
	doc, _, err := s.Store.GetSession(ctx, sessionID)
	if err != nil {
		return SessionDocument{}, SuggestionResolvedEvent{}, err
	}
	beforeIDs := make(map[string]struct{}, len(doc.Queue))
	for _, e := range doc.Queue {
		beforeIDs[e.EntryID] = struct{}{}
	}
	next, err := s.ApplyQueue(ctx, sessionID, member, QueueOp{
		Op:               "add",
		TrackID:          pending.TrackID,
		Band:             band,
		ExpectedRevision: req.ExpectedRevision,
		ClientTag:        "suggest-" + pending.ID,
	})
	if err != nil {
		return SessionDocument{}, SuggestionResolvedEvent{}, err
	}
	entryID := suggestEntryID(beforeIDs, next.Queue, pending.TrackID)
	if req.Action == SuggestionPlayNow {
		if entryID == "" {
			return next, SuggestionResolvedEvent{}, fmt.Errorf("suggestion track not in queue")
		}
		played, err := s.ApplyTransport(ctx, sessionID, member, TransportOp{
			Op:               "playEntry",
			EntryID:          entryID,
			ExpectedRevision: next.Revision,
			ClientTag:        "suggest-play-" + pending.ID,
		})
		if err != nil {
			// Leave suggestion pending so the host CAS retry can still seat play.
			return next, SuggestionResolvedEvent{}, err
		}
		next = played
	}
	ev.Status = SuggestionAccepted
	_ = s.markSuggestionResolved(ctx, pending.ID, SuggestionAccepted, req.Action)
	s.Hub.Broadcast(sessionID, sse.Event{Name: "suggestion_resolved", Data: ev})
	return next, ev, nil
}

func (s *Service) resolveAlbumSuggestion(
	ctx context.Context,
	sessionID string,
	member kv.MemberRecord,
	pending Suggestion,
	req ResolveSuggestionRequest,
	ev SuggestionResolvedEvent,
) (SessionDocument, SuggestionResolvedEvent, error) {
	detail, err := s.getAlbumUnlocked(ctx, sessionID, pending.AlbumID)
	if err != nil || len(detail.Tracks) == 0 {
		_ = s.markSuggestionResolved(ctx, pending.ID, SuggestionDeclined, SuggestionDecline)
		ev.Status = SuggestionDeclined
		ev.Action = SuggestionDecline
		s.Hub.Broadcast(sessionID, sse.Event{Name: "suggestion_resolved", Data: ev})
		return SessionDocument{}, ev, fmt.Errorf("invalid album")
	}
	if len(detail.Tracks) > maxAlbumSuggestTracks {
		detail.Tracks = detail.Tracks[:maxAlbumSuggestTracks]
	}
	band := BandContext
	if req.Action == SuggestionPlayNext || req.Action == SuggestionPlayNow {
		band = BandPriority
	}

	doc, _, err := s.Store.GetSession(ctx, sessionID)
	if err != nil {
		return SessionDocument{}, SuggestionResolvedEvent{}, err
	}
	beforeIDs := make(map[string]struct{}, len(doc.Queue))
	for _, e := range doc.Queue {
		beforeIDs[e.EntryID] = struct{}{}
	}

	next := doc
	expected := req.ExpectedRevision
	var firstEntryID string
	for i, track := range detail.Tracks {
		added, err := s.ApplyQueue(ctx, sessionID, member, QueueOp{
			Op:               "add",
			TrackID:          track.ID,
			Band:             band,
			ExpectedRevision: expected,
			ClientTag:        fmt.Sprintf("suggest-%s-%d", pending.ID, i),
		})
		if err != nil {
			// Do not finalize — host can retry.
			return SessionDocument{}, SuggestionResolvedEvent{}, err
		}
		next = added
		expected = added.Revision
		if firstEntryID == "" {
			firstEntryID = suggestEntryID(beforeIDs, added.Queue, track.ID)
		}
	}

	if req.Action == SuggestionPlayNow {
		if firstEntryID == "" && len(detail.Tracks) > 0 {
			firstEntryID = suggestEntryID(beforeIDs, next.Queue, detail.Tracks[0].ID)
		}
		if firstEntryID == "" {
			return next, SuggestionResolvedEvent{}, fmt.Errorf("suggestion album not in queue")
		}
		played, err := s.ApplyTransport(ctx, sessionID, member, TransportOp{
			Op:               "playEntry",
			EntryID:          firstEntryID,
			ExpectedRevision: next.Revision,
			ClientTag:        "suggest-play-" + pending.ID,
		})
		if err != nil {
			return next, SuggestionResolvedEvent{}, err
		}
		next = played
	}

	ev.Status = SuggestionAccepted
	_ = s.markSuggestionResolved(ctx, pending.ID, SuggestionAccepted, req.Action)
	s.Hub.Broadcast(sessionID, sse.Event{Name: "suggestion_resolved", Data: ev})
	return next, ev, nil
}

func (s *Service) markSuggestionResolved(ctx context.Context, suggestionID string, status SuggestionStatus, action SuggestionAction) error {
	return s.Store.ResolveSuggestion(ctx, suggestionID, status, action, time.Now().UTC())
}
