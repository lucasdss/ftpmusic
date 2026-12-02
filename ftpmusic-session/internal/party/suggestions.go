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
	sug := &Suggestion{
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

	s.suggestMu.Lock()
	key := sessionID + "|" + member.MemberID
	if prevID, ok := s.memberPending[key]; ok {
		delete(s.suggestions, prevID)
	}
	s.suggestions[sug.ID] = sug
	s.memberPending[key] = sug.ID
	out := *sug
	s.suggestMu.Unlock()

	s.Hub.Broadcast(sessionID, sse.Event{Name: "suggestion", Data: out})
	metrics.IncMutation("suggest")
	return out, nil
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

	s.suggestMu.Lock()
	sug, ok := s.suggestions[suggestionID]
	if !ok || sug.SessionID != sessionID || sug.Status != SuggestionPending || time.Since(sug.CreatedAt) > suggestionTTL {
		if ok {
			delete(s.suggestions, suggestionID)
			key := sessionID + "|" + sug.SuggestedByMemberID
			if s.memberPending[key] == suggestionID {
				delete(s.memberPending, key)
			}
		}
		s.suggestMu.Unlock()
		return SessionDocument{}, SuggestionResolvedEvent{}, ErrSuggestionNotFound
	}
	pending := *sug
	s.suggestMu.Unlock()

	ev := SuggestionResolvedEvent{
		SuggestionID: pending.ID,
		TrackID:      pending.TrackID,
		Action:       req.Action,
	}

	switch req.Action {
	case SuggestionDecline:
		ev.Status = SuggestionDeclined
		s.finalizeSuggestion(sessionID, pending.ID, pending.SuggestedByMemberID)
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
		s.finalizeSuggestion(sessionID, pending.ID, pending.SuggestedByMemberID)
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
	var entryID string
	for _, e := range next.Queue {
		if _, existed := beforeIDs[e.EntryID]; !existed && e.TrackID == pending.TrackID {
			entryID = e.EntryID
			break
		}
	}
	if req.Action == SuggestionPlayNow && entryID != "" {
		played, err := s.ApplyTransport(ctx, sessionID, member, TransportOp{
			Op:               "playEntry",
			EntryID:          entryID,
			ExpectedRevision: next.Revision,
			ClientTag:        "suggest-play-" + pending.ID,
		})
		if err != nil {
			return next, SuggestionResolvedEvent{}, err
		}
		next = played
	}
	ev.Status = SuggestionAccepted
	s.finalizeSuggestion(sessionID, pending.ID, pending.SuggestedByMemberID)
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
		s.finalizeSuggestion(sessionID, pending.ID, pending.SuggestedByMemberID)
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
	var firstNewEntryID string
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
		if firstNewEntryID == "" {
			for _, e := range added.Queue {
				if _, existed := beforeIDs[e.EntryID]; !existed && e.TrackID == track.ID {
					firstNewEntryID = e.EntryID
					break
				}
			}
		}
	}

	if req.Action == SuggestionPlayNow && firstNewEntryID != "" {
		played, err := s.ApplyTransport(ctx, sessionID, member, TransportOp{
			Op:               "playEntry",
			EntryID:          firstNewEntryID,
			ExpectedRevision: next.Revision,
			ClientTag:        "suggest-play-" + pending.ID,
		})
		if err != nil {
			return next, SuggestionResolvedEvent{}, err
		}
		next = played
	}

	ev.Status = SuggestionAccepted
	s.finalizeSuggestion(sessionID, pending.ID, pending.SuggestedByMemberID)
	s.Hub.Broadcast(sessionID, sse.Event{Name: "suggestion_resolved", Data: ev})
	return next, ev, nil
}

func (s *Service) finalizeSuggestion(sessionID, suggestionID, memberID string) {
	s.suggestMu.Lock()
	defer s.suggestMu.Unlock()
	delete(s.suggestions, suggestionID)
	key := sessionID + "|" + memberID
	if s.memberPending[key] == suggestionID {
		delete(s.memberPending, key)
	}
}

func (s *Service) clearSessionSuggestions(sessionID string) {
	s.suggestMu.Lock()
	defer s.suggestMu.Unlock()
	for id, sug := range s.suggestions {
		if sug.SessionID == sessionID {
			delete(s.suggestions, id)
			delete(s.memberPending, sessionID+"|"+sug.SuggestedByMemberID)
		}
	}
}
