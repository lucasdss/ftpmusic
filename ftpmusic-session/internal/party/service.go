package party

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/google/uuid"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/kv"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/metrics"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/sse"
)

var (
	// ErrInvalidPIN is returned when a PIN-protected session is joined without the correct PIN.
	ErrInvalidPIN = errors.New("invalid pin")
	// ErrInvalidJoinCode is returned when Join omits or mismatches the session join code.
	ErrInvalidJoinCode = errors.New("invalid join code")
	// ErrForbidden is returned when the member lacks permission.
	ErrForbidden = errors.New("forbidden")
	// ErrNoPlaybackLease is returned when heartbeat runs before a node is registered.
	ErrNoPlaybackLease = errors.New("playback node not registered")
	// ErrStreamMode is returned when guest stream is requested outside listen_along.
	ErrStreamMode = errors.New("stream requires listen_along mode")
	// ErrStreamTrackNotInQueue is returned when trackId is not in the live queue.
	ErrStreamTrackNotInQueue = errors.New("track not in queue")
	// ErrSuggestMode is returned when suggestions are used outside listen_along.
	ErrSuggestMode = errors.New("suggestions require listen_along mode")
	// ErrSuggestionNotFound is returned when resolve targets an unknown/expired id.
	ErrSuggestionNotFound = errors.New("suggestion not found")
	// ErrRateLimited is returned when Join/Resolve exceed JOIN_RATE_PER_MIN.
	ErrRateLimited = errors.New("rate limited")
	// ErrQueueFull is returned when the party queue is at PARTY_MAX_QUEUE.
	ErrQueueFull = errors.New("queue is full")
	// ErrSessionLimit is returned when the host already has PARTY_SESSION_LIMIT live parties.
	ErrSessionLimit = errors.New("party session limit")
)

// Service owns party session lifecycle and mutations.
type Service struct {
	Store              *kv.Store
	Hub                *sse.Hub
	GW                 *proxy.Gateway
	Auth               *auth.Validator
	IdleTTL            time.Duration
	MaxDuration        time.Duration
	MaxGuests          int
	MaxPartyGuests     int
	NodeLeaseTTL       time.Duration
	PublicBase         string
	SearchRate         int
	JoinRate           int // Join/Resolve attempts per key per minute; <=0 disables
	MaxQueue           int // queue length cap; <=0 means unlimited
	PartySessionLimit  int // live parties per host; <=0 disables
	MaxSSEPerSession   int // default 16
	MaxSSEPerMember    int // default 2
	MaxMediaConcurrent int // cover/stream in-flight per member; default 2
	rate               rateLimiter
	joinDoor           rateLimiter
	mediaMu            sync.Mutex
	mediaInflight      map[string]int
	projMu             sync.Mutex
	lastProjAt         map[string]time.Time // sessionID -> last SSE projection
}

type rateLimiter struct {
	mu sync.Mutex
	// sessionID|memberID -> minute bucket counts
	buckets map[string]*minuteBucket
}

type minuteBucket struct {
	minute int64
	count  int
}

// NewService constructs a party service.
func NewService(store *kv.Store, hub *sse.Hub, gw *proxy.Gateway, validator *auth.Validator, idleTTL, nodeLeaseTTL time.Duration, publicBase string, searchRate int) *Service {
	if store != nil {
		store.IdleTTL = idleTTL
	}
	return &Service{
		Store:              store,
		Hub:                hub,
		GW:                 gw,
		Auth:               validator,
		IdleTTL:            idleTTL,
		MaxDuration:        6 * time.Hour,
		MaxGuests:          24,
		MaxPartyGuests:     8,
		NodeLeaseTTL:       nodeLeaseTTL,
		PublicBase:         strings.TrimRight(publicBase, "/"),
		SearchRate:         searchRate,
		JoinRate:           20,
		MaxQueue:           200,
		PartySessionLimit:  8,
		MaxSSEPerSession:   16,
		MaxSSEPerMember:    2,
		MaxMediaConcurrent: 2,
		rate:               rateLimiter{buckets: make(map[string]*minuteBucket)},
		joinDoor:           rateLimiter{buckets: make(map[string]*minuteBucket)},
		mediaInflight:      make(map[string]int),
		lastProjAt:         make(map[string]time.Time),
	}
}

// CreateSession creates a new party for the authenticated host.
func (s *Service) CreateSession(ctx context.Context, creds auth.SubsonicCreds, req CreateSessionRequest) (CreateSessionResponse, error) {
	user, err := s.Auth.Validate(creds)
	if err != nil {
		return CreateSessionResponse{}, fmt.Errorf("auth: %w", err)
	}
	if s.PartySessionLimit > 0 {
		n, err := s.Store.CountSessionsByHost(ctx, user)
		if err != nil {
			return CreateSessionResponse{}, err
		}
		if n >= s.PartySessionLimit {
			return CreateSessionResponse{}, ErrSessionLimit
		}
	}
	joinCode, err := auth.NewJoinCode()
	if err != nil {
		return CreateSessionResponse{}, err
	}
	memberToken, err := auth.NewMemberToken()
	if err != nil {
		return CreateSessionResponse{}, err
	}
	pinHash, err := auth.HashPIN(req.Pin)
	if err != nil {
		return CreateSessionResponse{}, err
	}
	now := time.Now().UTC()
	maxDuration := s.MaxDuration
	if maxDuration <= 0 {
		maxDuration = 6 * time.Hour
	}
	display := req.DisplayName
	if display == "" {
		display = user
	}
	if len(display) > 64 {
		display = display[:64]
	}
	hostMember := Member{
		MemberID:    uuid.NewString(),
		Username:    user,
		DisplayName: display,
		Role:        RoleHost,
		JoinedAt:    now,
	}
	doc := SessionDocument{
		ID:            uuid.NewString(),
		JoinCode:      joinCode,
		HostUser:      user,
		Revision:      1,
		ListeningMode: NormalizeListeningMode(req.ListeningMode),
		Permissions: Permissions{
			GuestsCanControlPlayback: true,
			GuestsCanReorder:         true,
			GuestsCanSkip:            true,
		},
		Members: []Member{hostMember},
		Queue:   nil,
		Transport: Transport{
			State:     TransportStopped,
			UpdatedAt: now,
		},
		PinRequired:    pinHash != "",
		CreatedAt:      now,
		ExpiresAt:      now.Add(maxDuration),
		LastActivityAt: now,
	}

	// Seed queue with validated track metadata when possible.
	for _, trackID := range req.SeedTrackIDs {
		if s.MaxQueue > 0 && len(doc.Queue) >= s.MaxQueue {
			break
		}
		song, err := s.fetchSong(ctx, creds.ToHostCreds(), trackID)
		if err != nil {
			continue
		}
		doc.Queue = append(doc.Queue, QueueEntry{
			EntryID:  uuid.NewString(),
			TrackID:  song.ID,
			Title:    song.Title,
			Artist:   song.Artist,
			CoverID:  song.CoverID,
			Duration: song.Duration,
			QueuedBy: user,
			Band:     BandContext,
		})
	}
	if len(doc.Queue) > 0 {
		idx := req.SeedStartIndex
		if idx < 0 || idx >= len(doc.Queue) {
			idx = 0
		}
		doc.Transport.TrackID = doc.Queue[idx].TrackID
		doc.Transport.EntryID = doc.Queue[idx].EntryID
		if req.SeedPositionMs > 0 {
			doc.Transport.PositionMs = req.SeedPositionMs
		}
		if req.SeedPlaying {
			doc.Transport.State = TransportPlaying
		} else {
			doc.Transport.State = TransportPaused
		}
	}

	if err := s.Store.PutSession(ctx, doc, pinHash, creds.ToHostCreds()); err != nil {
		return CreateSessionResponse{}, err
	}
	if err := s.Store.PutMember(ctx, kv.MemberRecord{
		SessionID: doc.ID,
		MemberID:  hostMember.MemberID,
		Username:  user,
		Role:      RoleHost,
		TokenHash: auth.HashToken(memberToken),
	}); err != nil {
		_ = s.Store.DeleteSession(ctx, doc.ID)
		return CreateSessionResponse{}, err
	}
	if doc.Transport.TrackID != "" {
		_ = s.recordPlayedFromTransport(ctx, doc, "seed")
	}

	metrics.IncSessionCreated()
	metrics.IncMemberJoined(string(RoleHost))
	return CreateSessionResponse{
		Session:     doc,
		JoinCode:    joinCode,
		MemberToken: memberToken,
		MemberID:    hostMember.MemberID,
		SPAURL:      s.PublicBase + "/party/" + joinCode,
		EventsURL:   s.PublicBase + "/rest/ext/party/sessions/" + doc.ID + "/events",
	}, nil
}

// Join adds a guest to an existing session.
func (s *Service) Join(ctx context.Context, sessionID string, req JoinRequest) (JoinResponse, error) {
	if !s.allowJoinDoor("join:" + sessionID) {
		metrics.IncJoin("error")
		return JoinResponse{}, ErrRateLimited
	}
	doc, pinHash, err := s.Store.GetSession(ctx, sessionID)
	if err != nil {
		metrics.IncJoin("error")
		return JoinResponse{}, err
	}
	if strings.TrimSpace(req.JoinCode) == "" || !auth.ConstantTimeEqual(req.JoinCode, doc.JoinCode) {
		metrics.IncJoin("error")
		return JoinResponse{}, ErrInvalidJoinCode
	}
	if doc.PinRequired && !auth.CheckPIN(req.Pin, pinHash) {
		metrics.IncJoin("error")
		return JoinResponse{}, ErrInvalidPIN
	}
	display := strings.TrimSpace(req.DisplayName)
	if display == "" {
		display = "Guest"
	}
	if len(display) > 64 {
		display = display[:64]
	}
	memberToken, err := auth.NewMemberToken()
	if err != nil {
		return JoinResponse{}, err
	}
	memberID := uuid.NewString()
	member := Member{
		MemberID:    memberID,
		Username:    "guest:" + memberID[:8],
		DisplayName: display,
		Role:        RoleGuest,
		JoinedAt:    time.Now().UTC(),
	}
	rec := kv.MemberRecord{
		SessionID: sessionID,
		MemberID:  member.MemberID,
		Username:  member.Username,
		Role:      RoleGuest,
		TokenHash: auth.HashToken(memberToken),
	}

	ctx = kv.WithGuestCaps(ctx, s.MaxPartyGuests, s.MaxGuests)
	opts := kv.MutateOptions{PutMember: &rec}
	next, changes, _, err := s.Store.MutateWith(ctx, sessionID, doc.Revision, "", opts, func(cur SessionDocument) (SessionDocument, []Change, error) {
		cur.Members = append(cur.Members, member)
		return cur, []Change{{Type: "member_joined", Data: member}}, nil
	})
	if errors.Is(err, kv.ErrConflict) {
		// Retry once with fresh revision.
		doc, _, err2 := s.Store.GetSession(ctx, sessionID)
		if err2 != nil {
			return JoinResponse{}, err2
		}
		next, changes, _, err = s.Store.MutateWith(ctx, sessionID, doc.Revision, "", opts, func(cur SessionDocument) (SessionDocument, []Change, error) {
			cur.Members = append(cur.Members, member)
			return cur, []Change{{Type: "member_joined", Data: member}}, nil
		})
	}
	if err != nil {
		metrics.IncJoin("error")
		return JoinResponse{}, err
	}
	s.Hub.BroadcastDelta(sessionID, DeltaEvent{Revision: next.Revision, Changes: changes, Session: &next})
	metrics.IncJoin("ok")
	metrics.IncMemberJoined(string(RoleGuest))
	return JoinResponse{
		Session:     next,
		MemberToken: memberToken,
		MemberID:    member.MemberID,
		EventsURL:   s.PublicBase + "/rest/ext/party/sessions/" + sessionID + "/events",
	}, nil
}

// Resolve maps a join code to session endpoints.
func (s *Service) Resolve(ctx context.Context, code string) (ResolveResponse, error) {
	code = strings.TrimSpace(code)
	if !s.allowJoinDoor("resolve:" + code) {
		return ResolveResponse{}, ErrRateLimited
	}
	doc, _, err := s.Store.GetSessionByJoinCode(ctx, code)
	if err != nil {
		return ResolveResponse{}, err
	}
	if kv.SessionEnded(doc, s.IdleTTL, time.Now()) {
		return ResolveResponse{}, kv.ErrNotFound
	}
	return ResolveResponse{
		SessionID:   doc.ID,
		EventsURL:   s.PublicBase + "/rest/ext/party/sessions/" + doc.ID + "/events",
		SPAURL:      s.PublicBase + "/party/" + doc.JoinCode,
		PinRequired: doc.PinRequired,
	}, nil
}

// Snapshot returns the current session document.
func (s *Service) Snapshot(ctx context.Context, sessionID string, sinceRevision *int64) (SessionDocument, bool, error) {
	doc, _, err := s.Store.GetSession(ctx, sessionID)
	if err != nil {
		return SessionDocument{}, false, err
	}
	if kv.SessionEnded(doc, s.IdleTTL, time.Now()) {
		return SessionDocument{}, false, kv.ErrSessionEnded
	}
	if sinceRevision != nil && doc.Revision == *sinceRevision {
		return doc, true, nil // unchanged
	}
	return doc, false, nil
}

func (s *Service) requireLiveSession(ctx context.Context, sessionID string) error {
	doc, _, err := s.Store.GetSession(ctx, sessionID)
	if err != nil {
		return err
	}
	if kv.SessionEnded(doc, s.IdleTTL, time.Now()) {
		return kv.ErrSessionEnded
	}
	return nil
}

// MemberFromToken resolves membership and requires the member still be in the live session document.
func (s *Service) MemberFromToken(ctx context.Context, token string) (kv.MemberRecord, error) {
	if token == "" {
		return kv.MemberRecord{}, fmt.Errorf("missing member token")
	}
	rec, err := s.Store.GetMember(ctx, auth.HashToken(token))
	if err != nil {
		return kv.MemberRecord{}, err
	}
	doc, _, err := s.Store.GetSession(ctx, rec.SessionID)
	if err != nil {
		return kv.MemberRecord{}, err
	}
	for _, m := range doc.Members {
		if m.MemberID == rec.MemberID {
			return rec, nil
		}
	}
	return kv.MemberRecord{}, kv.ErrNotFound
}

// ApplyQueue mutates the queue under CAS.
func (s *Service) ApplyQueue(ctx context.Context, sessionID string, member kv.MemberRecord, op QueueOp) (SessionDocument, error) {
	if err := s.requireHostForListenAlongMutations(ctx, sessionID, member); err != nil {
		return SessionDocument{}, err
	}
	if op.Op == "add" {
		if !s.allowSearch(sessionID, member.MemberID) {
			return SessionDocument{}, ErrRateLimited
		}
		creds, err := s.Store.GetHostCreds(ctx, sessionID)
		if err != nil {
			return SessionDocument{}, err
		}
		song, err := s.fetchSong(ctx, creds, op.TrackID)
		if err != nil {
			return SessionDocument{}, fmt.Errorf("invalid track: %w", err)
		}
		op.Title = song.Title
		op.Artist = song.Artist
		op.CoverID = song.CoverID
		op.Duration = song.Duration
	}

	var beforeEntryID string
	next, changes, applied, err := s.Store.Mutate(ctx, sessionID, op.ExpectedRevision, op.ClientTag, func(cur SessionDocument) (SessionDocument, []Change, error) {
		beforeEntryID = cur.Transport.EntryID
		switch op.Op {
		case "add":
			if s.MaxQueue > 0 && len(cur.Queue) >= s.MaxQueue {
				return SessionDocument{}, nil, ErrQueueFull
			}
			band := op.Band
			if band == "" {
				band = BandContext
			}
			entry := QueueEntry{
				EntryID:  uuid.NewString(),
				TrackID:  op.TrackID,
				Title:    op.Title,
				Artist:   op.Artist,
				CoverID:  op.CoverID,
				Duration: op.Duration,
				QueuedBy: member.Username,
				Band:     band,
			}
			idx := len(cur.Queue) // CONTEXT append lands at end
			if band == BandPriority {
				// FIFO: insert at PRIORITY-block tail after the current transport entry
				// so sequential play-next / album adds keep order.
				idx = priorityInsertIndex(cur.Queue, cur.Transport.EntryID)
				cur.Queue = insertAt(cur.Queue, idx, entry)
			} else {
				cur.Queue = append(cur.Queue, entry)
			}
			return cur, []Change{{Type: "queue_add", Data: queueAddChangeData(entry, idx)}}, nil
		case "remove":
			if member.Role != RoleHost && !cur.Permissions.GuestsCanReorder {
				return cur, nil, ErrForbidden
			}
			found := false
			removedIdx := -1
			out := make([]QueueEntry, 0, len(cur.Queue))
			for i, e := range cur.Queue {
				if e.EntryID == op.EntryID {
					found = true
					removedIdx = i
					continue
				}
				out = append(out, e)
			}
			if !found {
				return cur, nil, fmt.Errorf("entry not found")
			}
			wasCurrent := cur.Transport.EntryID == op.EntryID
			cur.Queue = out
			changes := []Change{{Type: "queue_remove", Data: map[string]string{"entryId": op.EntryID}}}
			if wasCurrent {
				repairTransportAfterRemove(&cur, removedIdx)
				changes = append(changes, Change{Type: "transport", Data: cur.Transport})
			}
			return cur, changes, nil
		case "move":
			if member.Role != RoleHost && !cur.Permissions.GuestsCanReorder {
				return cur, nil, ErrForbidden
			}
			if op.ToIndex == nil {
				return cur, nil, fmt.Errorf("toIndex required")
			}
			var entry QueueEntry
			idx := -1
			for i, e := range cur.Queue {
				if e.EntryID == op.EntryID {
					entry = e
					idx = i
					break
				}
			}
			if idx < 0 {
				return cur, nil, fmt.Errorf("entry not found")
			}
			without := append(append([]QueueEntry{}, cur.Queue[:idx]...), cur.Queue[idx+1:]...)
			cur.Queue = insertAt(without, *op.ToIndex, entry)
			return cur, []Change{{Type: "queue_move", Data: map[string]any{"entryId": op.EntryID, "toIndex": *op.ToIndex}}}, nil
		default:
			return cur, nil, fmt.Errorf("unknown op")
		}
	})
	if errors.Is(err, kv.ErrConflict) {
		metrics.IncCASConflict("queue")
		return next, &ConflictError{Session: next}
	}
	if err != nil {
		return SessionDocument{}, err
	}
	if applied && len(changes) > 0 {
		// Same-entry queue edits: stamp position from latest heartbeat projection so
		// delta Session does not rebroadcast a stale playhead to the SPA/phone.
		if next.Transport.EntryID != "" && next.Transport.EntryID == beforeEntryID {
			if fresh, _, gerr := s.Store.GetSession(ctx, sessionID); gerr == nil &&
				fresh.Transport.EntryID == next.Transport.EntryID {
				next.Transport.PositionMs = fresh.Transport.PositionMs
			}
		}
		s.Hub.BroadcastDelta(sessionID, DeltaEvent{Revision: next.Revision, Changes: changes, ClientTag: op.ClientTag, Session: &next})
		metrics.IncMutation("queue")
	}
	return next, nil
}

// ApplyTransport mutates transport intent under CAS.
func (s *Service) ApplyTransport(ctx context.Context, sessionID string, member kv.MemberRecord, op TransportOp) (SessionDocument, error) {
	if err := s.requireHostForListenAlongMutations(ctx, sessionID, member); err != nil {
		return SessionDocument{}, err
	}
	var prevTrackID, prevEntryID string
	next, changes, applied, err := s.Store.Mutate(ctx, sessionID, op.ExpectedRevision, op.ClientTag, func(cur SessionDocument) (SessionDocument, []Change, error) {
		prevTrackID = cur.Transport.TrackID
		prevEntryID = cur.Transport.EntryID
		if member.Role != RoleHost {
			switch op.Op {
			case "play", "pause", "seek", "playEntry", "setVolume":
				if !cur.Permissions.GuestsCanControlPlayback {
					return cur, nil, ErrForbidden
				}
			case "skip", "previous":
				if !cur.Permissions.GuestsCanSkip && !cur.Permissions.GuestsCanControlPlayback {
					return cur, nil, ErrForbidden
				}
			}
		}
		now := time.Now().UTC()
		switch op.Op {
		case "play":
			cur.Transport.State = TransportPlaying
			cur.Transport.UpdatedAt = now
			if cur.Transport.EntryID == "" && len(cur.Queue) > 0 {
				cur.Transport.EntryID = cur.Queue[0].EntryID
				cur.Transport.TrackID = cur.Queue[0].TrackID
			}
		case "pause":
			cur.Transport.State = TransportPaused
			cur.Transport.UpdatedAt = now
			if op.PositionMs != nil {
				cur.Transport.PositionMs = *op.PositionMs
			}
		case "skip":
			cur.Transport.State = TransportPlaying
			cur.Transport.UpdatedAt = now
			cur.Transport.PositionMs = 0
			advanceQueue(&cur, 1)
		case "previous":
			cur.Transport.State = TransportPlaying
			cur.Transport.UpdatedAt = now
			cur.Transport.PositionMs = 0
			advanceQueue(&cur, -1)
		case "playEntry":
			if op.EntryID == "" {
				return cur, nil, fmt.Errorf("entryId required")
			}
			found := false
			for _, e := range cur.Queue {
				if e.EntryID == op.EntryID {
					cur.Transport.EntryID = e.EntryID
					cur.Transport.TrackID = e.TrackID
					found = true
					break
				}
			}
			if !found {
				return cur, nil, fmt.Errorf("entry not in queue")
			}
			cur.Transport.State = TransportPlaying
			cur.Transport.UpdatedAt = now
			if op.PositionMs != nil {
				cur.Transport.PositionMs = *op.PositionMs
			} else {
				cur.Transport.PositionMs = 0
			}
		case "seek":
			if op.PositionMs == nil {
				return cur, nil, fmt.Errorf("positionMs required")
			}
			cur.Transport.PositionMs = *op.PositionMs
			cur.Transport.UpdatedAt = now
		case "setVolume":
			if op.Volume == nil {
				return cur, nil, fmt.Errorf("volume required")
			}
			v := *op.Volume
			if v < 0 {
				v = 0
			}
			if v > 1 {
				v = 1
			}
			cur.Transport.Volume = &v
			cur.Transport.UpdatedAt = now
		default:
			return cur, nil, fmt.Errorf("unknown op")
		}
		return cur, []Change{{Type: "transport", Data: cur.Transport}}, nil
	})
	if errors.Is(err, kv.ErrConflict) {
		metrics.IncCASConflict("transport")
		return next, &ConflictError{Session: next}
	}
	if err != nil {
		return SessionDocument{}, err
	}
	if applied && len(changes) > 0 {
		if next.Transport.TrackID != "" &&
			(next.Transport.TrackID != prevTrackID || next.Transport.EntryID != prevEntryID) {
			_ = s.recordPlayedFromTransport(ctx, next, "transport")
		}
		s.Hub.BroadcastDelta(sessionID, DeltaEvent{Revision: next.Revision, Changes: changes, ClientTag: op.ClientTag, Session: &next})
		metrics.IncMutation("transport")
	}
	return next, nil
}

func (s *Service) recordPlayedFromTransport(ctx context.Context, doc SessionDocument, source string) error {
	if doc.Transport.TrackID == "" {
		return nil
	}
	title, artist, coverID, duration := "", "", "", 0
	for _, e := range doc.Queue {
		if e.EntryID == doc.Transport.EntryID || e.TrackID == doc.Transport.TrackID {
			title, artist, coverID, duration = e.Title, e.Artist, e.CoverID, e.Duration
			break
		}
	}
	return s.Store.AppendPlayedTrack(ctx, doc.ID, PlayedTrack{
		SessionID: doc.ID,
		TrackID:   doc.Transport.TrackID,
		EntryID:   doc.Transport.EntryID,
		Title:     title,
		Artist:    artist,
		CoverID:   coverID,
		Duration:  duration,
		StartedAt: time.Now().UTC(),
		Source:    source,
	})
}

// PatchPermissions updates guest permissions (host only).
func (s *Service) PatchPermissions(ctx context.Context, sessionID string, member kv.MemberRecord, patch PermissionsPatch) (SessionDocument, error) {
	if member.Role != RoleHost {
		return SessionDocument{}, ErrForbidden
	}
	next, changes, applied, err := s.Store.Mutate(ctx, sessionID, patch.ExpectedRevision, "", func(cur SessionDocument) (SessionDocument, []Change, error) {
		if patch.GuestsCanControlPlayback != nil {
			cur.Permissions.GuestsCanControlPlayback = *patch.GuestsCanControlPlayback
		}
		if patch.GuestsCanReorder != nil {
			cur.Permissions.GuestsCanReorder = *patch.GuestsCanReorder
		}
		if patch.GuestsCanSkip != nil {
			cur.Permissions.GuestsCanSkip = *patch.GuestsCanSkip
		}
		return cur, []Change{{Type: "permissions", Data: cur.Permissions}}, nil
	})
	if errors.Is(err, kv.ErrConflict) {
		metrics.IncCASConflict("permissions")
		return next, &ConflictError{Session: next}
	}
	if err != nil {
		return SessionDocument{}, err
	}
	if applied {
		s.Hub.BroadcastDelta(sessionID, DeltaEvent{Revision: next.Revision, Changes: changes, Session: &next})
		metrics.IncMutation("permissions")
	}
	return next, nil
}

// RegisterPlaybackNode sets/refreshes the host playback device lease.
func (s *Service) RegisterPlaybackNode(ctx context.Context, sessionID string, member kv.MemberRecord, req PlaybackNodeRequest, ndUser string) (SessionDocument, error) {
	if member.Role != RoleHost {
		return SessionDocument{}, ErrForbidden
	}
	if req.DeviceID == "" {
		return SessionDocument{}, fmt.Errorf("deviceId required")
	}
	doc, _, err := s.Store.GetSession(ctx, sessionID)
	if err != nil {
		return SessionDocument{}, err
	}
	if ndUser == "" || !strings.EqualFold(ndUser, doc.HostUser) {
		return SessionDocument{}, ErrForbidden
	}
	next, changes, applied, err := s.Store.Mutate(ctx, sessionID, doc.Revision, "", func(cur SessionDocument) (SessionDocument, []Change, error) {
		cur.PlaybackNode = &PlaybackNode{DeviceID: req.DeviceID, LastSeen: time.Now().UTC()}
		return cur, []Change{{Type: "playback_node", Data: cur.PlaybackNode}}, nil
	})
	if errors.Is(err, kv.ErrConflict) {
		// Best-effort refresh: retry once.
		doc, _, err2 := s.Store.GetSession(ctx, sessionID)
		if err2 != nil {
			return SessionDocument{}, err2
		}
		next, changes, applied, err = s.Store.Mutate(ctx, sessionID, doc.Revision, "", func(cur SessionDocument) (SessionDocument, []Change, error) {
			cur.PlaybackNode = &PlaybackNode{DeviceID: req.DeviceID, LastSeen: time.Now().UTC()}
			return cur, []Change{{Type: "playback_node", Data: cur.PlaybackNode}}, nil
		})
	}
	if err != nil {
		return SessionDocument{}, err
	}
	if applied {
		s.Hub.BroadcastDelta(sessionID, DeltaEvent{Revision: next.Revision, Changes: changes, Session: &next})
		metrics.IncMutation("playback_node")
	}
	return next, nil
}

// Heartbeat updates projection fields without bumping CAS revision, then fans out SSE projection.
func (s *Service) Heartbeat(ctx context.Context, sessionID string, member kv.MemberRecord, req HeartbeatRequest) error {
	if member.Role != RoleHost {
		return ErrForbidden
	}
	doc, _, err := s.Store.GetSession(ctx, sessionID)
	if err != nil {
		return err
	}
	if doc.PlaybackNode == nil || doc.PlaybackNode.DeviceID == "" {
		return ErrNoPlaybackLease
	}
	if kv.SessionEnded(doc, s.IdleTTL, time.Now()) {
		return kv.ErrSessionEnded
	}
	// C8: heartbeat is lease + playhead projection only. Never overwrite
	// Transport.State / EntryID / TrackID from live player — those are CAS intents
	// (pause/skip) and clobbering them makes host NP controls feel dead.
	// Playing is activity: it resets the idle clock. Pause does not.
	var next SessionDocument
	for attempt := 0; attempt < 3; attempt++ {
		next, err = s.Store.PatchProjection(ctx, sessionID, func(cur SessionDocument) (SessionDocument, error) {
			now := time.Now().UTC()
			if cur.PlaybackNode != nil {
				cur.PlaybackNode.LastSeen = now
			}
			if cur.Transport.State == TransportPlaying {
				cur.LastActivityAt = now
			}
			if heartbeatAcceptsPosition(cur, req, now) {
				cur.Transport.PositionMs = *req.PositionMs
				cur.Transport.UpdatedAt = now
			}
			return cur, nil
		})
		if err == nil || !errors.Is(err, kv.ErrConflict) {
			break
		}
	}
	if err != nil {
		return err
	}
	s.maybeBroadcastProjection(sessionID, next)
	return nil
}

// heartbeatSeekGuard is how long a fresh seek keeps a far playhead sample out.
// heartbeatSlack covers one playing tick plus schedule jitter inside that window.
const (
	heartbeatSeekGuard = 3 * time.Second
	heartbeatSlack     = 2 * time.Second
)

// heartbeatAcceptsPosition reports whether this sample may move Transport.PositionMs.
// Same-entry only. A sample stamped with an older transport.updatedAt is from before
// a seek. A sample on the current document that is still far from the seek target
// has not caught up yet; after heartbeatSeekGuard the live player wins.
func heartbeatAcceptsPosition(cur SessionDocument, req HeartbeatRequest, now time.Time) bool {
	if req.PositionMs == nil {
		return false
	}
	if req.TrackID != "" && cur.Transport.TrackID != "" && req.TrackID != cur.Transport.TrackID {
		return false
	}
	if req.EntryID != "" && cur.Transport.EntryID != "" && req.EntryID != cur.Transport.EntryID &&
		(req.TrackID == "" || req.TrackID != cur.Transport.TrackID) {
		return false
	}
	if !req.TransportUpdatedAt.IsZero() && req.TransportUpdatedAt.Before(cur.Transport.UpdatedAt) {
		return false
	}
	if req.TransportUpdatedAt.IsZero() || cur.Transport.UpdatedAt.IsZero() {
		return true
	}
	elapsed := now.Sub(cur.Transport.UpdatedAt)
	if elapsed < 0 {
		elapsed = 0
	}
	if elapsed > heartbeatSeekGuard {
		return true
	}
	delta := *req.PositionMs - cur.Transport.PositionMs
	if delta < 0 {
		delta = -delta
	}
	return delta <= (elapsed + heartbeatSlack).Milliseconds()
}

func (s *Service) maybeBroadcastProjection(sessionID string, doc SessionDocument) {
	const minInterval = 500 * time.Millisecond
	s.projMu.Lock()
	last := s.lastProjAt[sessionID]
	now := time.Now()
	if now.Sub(last) < minInterval {
		s.projMu.Unlock()
		return
	}
	s.lastProjAt[sessionID] = now
	s.projMu.Unlock()

	lastSeen := now.UTC()
	if doc.PlaybackNode != nil {
		lastSeen = doc.PlaybackNode.LastSeen
	}
	s.Hub.BroadcastProjection(sessionID, ProjectionEvent{
		PositionMs: doc.Transport.PositionMs,
		State:      doc.Transport.State,
		TrackID:    doc.Transport.TrackID,
		EntryID:    doc.Transport.EntryID,
		UpdatedAt:  doc.Transport.UpdatedAt,
		LastSeen:   lastSeen,
	})
}

// Kick removes a member (host only) and revokes their memberToken row(s).
func (s *Service) Kick(ctx context.Context, sessionID string, member kv.MemberRecord, req KickRequest) (SessionDocument, error) {
	if member.Role != RoleHost {
		return SessionDocument{}, ErrForbidden
	}
	if req.MemberID == "" || req.MemberID == member.MemberID {
		return SessionDocument{}, ErrForbidden
	}
	opts := kv.MutateOptions{DeleteMemberID: req.MemberID}
	next, changes, applied, err := s.Store.MutateWith(ctx, sessionID, req.ExpectedRevision, "", opts, func(cur SessionDocument) (SessionDocument, []Change, error) {
		out := make([]Member, 0, len(cur.Members))
		found := false
		for _, m := range cur.Members {
			if m.MemberID != req.MemberID {
				out = append(out, m)
				continue
			}
			found = true
			if m.Role == RoleHost {
				return SessionDocument{}, nil, ErrForbidden
			}
		}
		if !found {
			return SessionDocument{}, nil, ErrForbidden
		}
		cur.Members = out
		return cur, []Change{{Type: "member_kicked", Data: map[string]string{"memberId": req.MemberID}}}, nil
	})
	if errors.Is(err, kv.ErrConflict) {
		metrics.IncCASConflict("kick")
		return next, &ConflictError{Session: next}
	}
	if err != nil {
		return SessionDocument{}, err
	}
	if applied {
		s.Hub.UnsubscribeMember(sessionID, req.MemberID)
		s.Hub.BroadcastDelta(sessionID, DeltaEvent{Revision: next.Revision, Changes: changes, Session: &next})
		metrics.IncMutation("kick")
	}
	return next, nil
}

// EndSession archives then deletes the party and broadcasts ended.
func (s *Service) EndSession(ctx context.Context, sessionID string, member kv.MemberRecord) error {
	if member.Role != RoleHost {
		return ErrForbidden
	}
	if err := s.archiveAndDelete(ctx, sessionID, "host_ended"); err != nil {
		return err
	}
	s.Hub.BroadcastEnded(sessionID, "host_ended")
	metrics.IncSessionEnded("host_end")
	return nil
}

func (s *Service) archiveAndDelete(ctx context.Context, sessionID, reason string) error {
	doc, _, err := s.Store.GetSession(ctx, sessionID)
	if err != nil {
		return err
	}
	if _, err := s.Store.ArchiveSession(ctx, doc, reason, time.Now().UTC()); err != nil {
		return err
	}
	s.projMu.Lock()
	delete(s.lastProjAt, sessionID)
	s.projMu.Unlock()
	return s.Store.DeleteSession(ctx, sessionID)
}

// ListHistory returns archived parties for the authenticated Navidrome host user.
func (s *Service) ListHistory(ctx context.Context, creds auth.SubsonicCreds) (PartyHistoryListResponse, error) {
	user, err := s.Auth.Validate(creds)
	if err != nil {
		return PartyHistoryListResponse{}, fmt.Errorf("auth: %w", err)
	}
	items, err := s.Store.ListHistoryForHost(ctx, user)
	if err != nil {
		return PartyHistoryListResponse{}, err
	}
	if items == nil {
		items = []PartyHistorySummary{}
	}
	return PartyHistoryListResponse{Items: items}, nil
}

// GetHistory returns one archived party if it belongs to the authenticated host.
func (s *Service) GetHistory(ctx context.Context, creds auth.SubsonicCreds, historyID string) (PartyHistoryDetail, error) {
	user, err := s.Auth.Validate(creds)
	if err != nil {
		return PartyHistoryDetail{}, fmt.Errorf("auth: %w", err)
	}
	detail, err := s.Store.GetHistoryDetail(ctx, historyID, user)
	if err != nil {
		return PartyHistoryDetail{}, err
	}
	return detail, nil
}

func clampSearchCount(n int) int {
	if n < 0 {
		return 0
	}
	if n > 50 {
		return 50
	}
	return n
}

// SearchLibrary proxies search3 with host creds and redacts results.
func (s *Service) SearchLibrary(ctx context.Context, sessionID string, member kv.MemberRecord, q string, artistCount, albumCount, songCount int) (LibrarySearchResult, error) {
	if err := s.requireLiveSession(ctx, sessionID); err != nil {
		return LibrarySearchResult{}, err
	}
	if !s.allowSearch(sessionID, member.MemberID) {
		return LibrarySearchResult{}, fmt.Errorf("rate limited")
	}
	artistCount = clampSearchCount(artistCount)
	albumCount = clampSearchCount(albumCount)
	songCount = clampSearchCount(songCount)
	creds, err := s.Store.GetHostCreds(ctx, sessionID)
	if err != nil {
		return LibrarySearchResult{}, err
	}
	extra := url.Values{}
	extra.Set("query", q)
	extra.Set("artistCount", strconv.Itoa(artistCount))
	extra.Set("albumCount", strconv.Itoa(albumCount))
	extra.Set("songCount", strconv.Itoa(songCount))
	body, status, err := s.GW.DoJSON("search3", auth.HostCredsValues(creds), extra)
	if err != nil {
		metrics.IncLibrary("search", "error")
		return LibrarySearchResult{}, err
	}
	if status >= 400 {
		metrics.IncLibrary("search", "error")
		return LibrarySearchResult{}, fmt.Errorf("upstream %d", status)
	}
	metrics.IncLibrary("search", "ok")
	return parseSearch3(body), nil
}

// GetAlbum returns a redacted album + tracks via host creds.
func (s *Service) GetAlbum(ctx context.Context, sessionID string, member kv.MemberRecord, albumID string) (LibraryAlbumDetail, error) {
	if err := s.requireLiveSession(ctx, sessionID); err != nil {
		return LibraryAlbumDetail{}, err
	}
	if !s.allowSearch(sessionID, member.MemberID) {
		return LibraryAlbumDetail{}, fmt.Errorf("rate limited")
	}
	return s.getAlbumUnlocked(ctx, sessionID, albumID)
}

// getAlbumUnlocked loads album detail without consuming the search rate bucket
// (used by album suggestion create/resolve after allowSearch already ran).
func (s *Service) getAlbumUnlocked(ctx context.Context, sessionID string, albumID string) (LibraryAlbumDetail, error) {
	creds, err := s.Store.GetHostCreds(ctx, sessionID)
	if err != nil {
		metrics.IncLibrary("album", "error")
		return LibraryAlbumDetail{}, err
	}
	body, status, err := s.GW.DoJSON("getAlbum", auth.HostCredsValues(creds), url.Values{"id": {albumID}})
	if err != nil {
		metrics.IncLibrary("album", "error")
		return LibraryAlbumDetail{}, err
	}
	if status >= 400 {
		metrics.IncLibrary("album", "error")
		return LibraryAlbumDetail{}, fmt.Errorf("not found")
	}
	detail, ok := parseAlbum(body)
	if !ok {
		metrics.IncLibrary("album", "error")
		return LibraryAlbumDetail{}, fmt.Errorf("not found")
	}
	metrics.IncLibrary("album", "ok")
	return detail, nil
}

// GetArtist returns a redacted artist + albums via host creds.
func (s *Service) GetArtist(ctx context.Context, sessionID string, member kv.MemberRecord, artistID string) (LibraryArtistDetail, error) {
	if err := s.requireLiveSession(ctx, sessionID); err != nil {
		return LibraryArtistDetail{}, err
	}
	if !s.allowSearch(sessionID, member.MemberID) {
		return LibraryArtistDetail{}, fmt.Errorf("rate limited")
	}
	creds, err := s.Store.GetHostCreds(ctx, sessionID)
	if err != nil {
		return LibraryArtistDetail{}, err
	}
	body, status, err := s.GW.DoJSON("getArtist", auth.HostCredsValues(creds), url.Values{"id": {artistID}})
	if err != nil {
		metrics.IncLibrary("artist", "error")
		return LibraryArtistDetail{}, err
	}
	if status >= 400 {
		metrics.IncLibrary("artist", "error")
		return LibraryArtistDetail{}, fmt.Errorf("not found")
	}
	detail, ok := parseArtist(body)
	if !ok {
		metrics.IncLibrary("artist", "error")
		return LibraryArtistDetail{}, fmt.Errorf("not found")
	}
	metrics.IncLibrary("artist", "ok")
	return detail, nil
}

// GetSong returns redacted song meta.
func (s *Service) GetSong(ctx context.Context, sessionID string, member kv.MemberRecord, songID string) (LibrarySong, error) {
	if err := s.requireLiveSession(ctx, sessionID); err != nil {
		return LibrarySong{}, err
	}
	if !s.allowSearch(sessionID, member.MemberID) {
		return LibrarySong{}, ErrRateLimited
	}
	creds, err := s.Store.GetHostCreds(ctx, sessionID)
	if err != nil {
		return LibrarySong{}, err
	}
	return s.fetchSong(ctx, creds, songID)
}

// GetCover proxies getCoverArt with host creds (not on the search rate bucket).
func (s *Service) GetCover(ctx context.Context, sessionID string, member kv.MemberRecord, coverID string, size int) (proxy.CoverResult, error) {
	if err := s.requireLiveSession(ctx, sessionID); err != nil {
		return proxy.CoverResult{}, err
	}
	if coverID == "" {
		return proxy.CoverResult{}, fmt.Errorf("coverId required")
	}
	if !s.acquireMedia(sessionID, member.MemberID) {
		return proxy.CoverResult{}, ErrRateLimited
	}
	defer s.releaseMedia(sessionID, member.MemberID)
	creds, err := s.Store.GetHostCreds(ctx, sessionID)
	if err != nil {
		return proxy.CoverResult{}, err
	}
	if size <= 0 {
		size = 300
	}
	if size > 800 {
		size = 800
	}
	res, err := s.GW.DoCover(auth.HostCredsValues(creds), coverID, size)
	if err != nil {
		metrics.IncLibrary("cover", "error")
		return res, err
	}
	metrics.IncLibrary("cover", "ok")
	return res, nil
}

// AuthorizeQueueStream checks Mode B + queue membership for guest audio.
func (s *Service) AuthorizeQueueStream(ctx context.Context, sessionID string, member kv.MemberRecord, trackID string) error {
	if trackID == "" {
		return fmt.Errorf("trackId required")
	}
	doc, _, err := s.Store.GetSession(ctx, sessionID)
	if err != nil {
		return err
	}
	if kv.SessionEnded(doc, s.IdleTTL, time.Now()) {
		return kv.ErrSessionEnded
	}
	mode := NormalizeListeningMode(doc.ListeningMode)
	if mode != ListeningModeListenAlong {
		return ErrStreamMode
	}
	for _, e := range doc.Queue {
		if e.TrackID == trackID {
			return nil
		}
	}
	return ErrStreamTrackNotInQueue
}

// OpenQueueStream authorizes and opens a proxied ND stream for a queued track.
func (s *Service) OpenQueueStream(ctx context.Context, sessionID string, member kv.MemberRecord, trackID string, rangeHeader string) (*proxy.StreamResult, error) {
	if err := s.AuthorizeQueueStream(ctx, sessionID, member, trackID); err != nil {
		metrics.IncLibrary("stream", "error")
		return nil, err
	}
	if !s.acquireMedia(sessionID, member.MemberID) {
		metrics.IncLibrary("stream", "error")
		return nil, ErrRateLimited
	}
	creds, err := s.Store.GetHostCreds(ctx, sessionID)
	if err != nil {
		s.releaseMedia(sessionID, member.MemberID)
		metrics.IncLibrary("stream", "error")
		return nil, err
	}
	res, err := s.GW.DoStream(ctx, auth.HostCredsValues(creds), trackID, rangeHeader)
	if err != nil {
		s.releaseMedia(sessionID, member.MemberID)
		metrics.IncLibrary("stream", "error")
		return nil, err
	}
	// Caller closes the body; release the media slot when the response finishes.
	orig := res.Body
	res.Body = &releaseOnClose{ReadCloser: orig, release: func() { s.releaseMedia(sessionID, member.MemberID) }}
	metrics.IncLibrary("stream", "ok")
	return res, nil
}

// NodeOnline reports whether the playback node lease is fresh.
func (s *Service) NodeOnline(doc SessionDocument) bool {
	if doc.PlaybackNode == nil {
		return false
	}
	return time.Since(doc.PlaybackNode.LastSeen) <= s.NodeLeaseTTL
}

// RunGC periodically expires idle sessions.
func (s *Service) RunGC(ctx context.Context, every time.Duration) {
	t := time.NewTicker(every)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
			s.expireIdle(ctx)
		}
	}
}

func (s *Service) expireIdle(ctx context.Context) {
	now := time.Now().UTC()
	cutoff := now.Add(-s.IdleTTL)
	ids, err := s.Store.ListIdleExpired(ctx, cutoff, now)
	if err != nil {
		slog.Error("gc", "err", err)
		return
	}
	if n := len(ids); n > 0 {
		metrics.IncGCExpired(n)
		slog.Info("gc", "expired", n, "sessions", ids)
		for _, id := range ids {
			if err := s.archiveAndDelete(ctx, id, "idle_ttl"); err != nil {
				slog.Error("gc", "session", id, "err", err)
				continue
			}
			s.Hub.BroadcastEnded(id, "idle_ttl")
			metrics.IncSessionEnded("idle_ttl")
		}
	}
	if count, err := s.Store.CountSessions(ctx); err == nil {
		metrics.SetSessionsActive(float64(count))
	}
}

func (s *Service) fetchSong(ctx context.Context, creds HostCreds, songID string) (LibrarySong, error) {
	_ = ctx
	body, status, err := s.GW.DoJSON("getSong", auth.HostCredsValues(creds), url.Values{"id": {songID}})
	if err != nil {
		return LibrarySong{}, err
	}
	if status >= 400 {
		return LibrarySong{}, fmt.Errorf("song not found")
	}
	song, ok := parseSong(body)
	if !ok {
		return LibrarySong{}, fmt.Errorf("song not found")
	}
	return song, nil
}

func (s *Service) allowSearch(sessionID, memberID string) bool {
	return allowRate(&s.rate, s.SearchRate, sessionID+"|"+memberID)
}

func (s *Service) allowJoinDoor(key string) bool {
	return allowRate(&s.joinDoor, s.JoinRate, key)
}

func allowRate(lim *rateLimiter, limit int, key string) bool {
	if limit <= 0 {
		return true
	}
	min := time.Now().Unix() / 60
	lim.mu.Lock()
	defer lim.mu.Unlock()
	b, ok := lim.buckets[key]
	if !ok || b.minute != min {
		lim.buckets[key] = &minuteBucket{minute: min, count: 1}
		return true
	}
	if b.count >= limit {
		return false
	}
	b.count++
	return true
}

func (s *Service) acquireMedia(sessionID, memberID string) bool {
	capN := s.MaxMediaConcurrent
	if capN <= 0 {
		capN = 2
	}
	key := sessionID + "|" + memberID
	s.mediaMu.Lock()
	defer s.mediaMu.Unlock()
	if s.mediaInflight[key] >= capN {
		return false
	}
	s.mediaInflight[key]++
	return true
}

func (s *Service) releaseMedia(sessionID, memberID string) {
	key := sessionID + "|" + memberID
	s.mediaMu.Lock()
	defer s.mediaMu.Unlock()
	n := s.mediaInflight[key]
	if n <= 1 {
		delete(s.mediaInflight, key)
		return
	}
	s.mediaInflight[key] = n - 1
}

// releaseOnClose releases a media concurrency slot when the stream body closes.
type releaseOnClose struct {
	io.ReadCloser
	release func()
	once    sync.Once
}

func (r *releaseOnClose) Close() error {
	err := r.ReadCloser.Close()
	r.once.Do(r.release)
	return err
}

func repairTransportAfterRemove(cur *SessionDocument, removedIdx int) {
	now := time.Now().UTC()
	cur.Transport.PositionMs = 0
	cur.Transport.UpdatedAt = now
	if len(cur.Queue) == 0 {
		cur.Transport.State = TransportStopped
		cur.Transport.TrackID = ""
		cur.Transport.EntryID = ""
		return
	}
	idx := removedIdx
	if idx >= len(cur.Queue) {
		idx = len(cur.Queue) - 1
	}
	if idx < 0 {
		idx = 0
	}
	cur.Transport.EntryID = cur.Queue[idx].EntryID
	cur.Transport.TrackID = cur.Queue[idx].TrackID
}

func insertAt(q []QueueEntry, idx int, e QueueEntry) []QueueEntry {
	if idx < 0 {
		idx = 0
	}
	if idx > len(q) {
		idx = len(q)
	}
	out := make([]QueueEntry, 0, len(q)+1)
	out = append(out, q[:idx]...)
	out = append(out, e)
	out = append(out, q[idx:]...)
	return out
}

// priorityInsertIndex returns the index after the current transport entry and after
// any contiguous PRIORITY block that already follows it (FIFO play-next stacking).
func priorityInsertIndex(q []QueueEntry, transportEntryID string) int {
	idx := 0
	if transportEntryID != "" {
		for i, e := range q {
			if e.EntryID == transportEntryID {
				idx = i + 1
				break
			}
		}
	}
	for idx < len(q) && q[idx].Band == BandPriority {
		idx++
	}
	return idx
}

// queueAddChangeData embeds QueueEntry fields plus the insert index for compact SSE.
func queueAddChangeData(entry QueueEntry, index int) map[string]any {
	return map[string]any{
		"entryId":  entry.EntryID,
		"trackId":  entry.TrackID,
		"title":    entry.Title,
		"artist":   entry.Artist,
		"coverId":  entry.CoverID,
		"duration": entry.Duration,
		"queuedBy": entry.QueuedBy,
		"band":     entry.Band,
		"index":    index,
	}
}

func advanceQueue(cur *SessionDocument, delta int) {
	if len(cur.Queue) == 0 {
		cur.Transport.TrackID = ""
		cur.Transport.EntryID = ""
		cur.Transport.State = TransportStopped
		return
	}
	idx := 0
	for i, e := range cur.Queue {
		if e.EntryID == cur.Transport.EntryID {
			idx = i
			break
		}
	}
	idx += delta
	if idx < 0 {
		idx = 0
	}
	if idx >= len(cur.Queue) {
		idx = len(cur.Queue) - 1
		cur.Transport.State = TransportStopped
	}
	cur.Transport.EntryID = cur.Queue[idx].EntryID
	cur.Transport.TrackID = cur.Queue[idx].TrackID
}

func parseSearch3(body []byte) LibrarySearchResult {
	var env struct {
		SubsonicResponse struct {
			SearchResult3 struct {
				Artist []struct {
					ID      string `json:"id"`
					Name    string `json:"name"`
					CoverID string `json:"coverArt"`
				} `json:"artist"`
				Album []struct {
					ID      string `json:"id"`
					Name    string `json:"name"`
					Artist  string `json:"artist"`
					CoverID string `json:"coverArt"`
				} `json:"album"`
				Song []struct {
					ID       string `json:"id"`
					Title    string `json:"title"`
					Artist   string `json:"artist"`
					Album    string `json:"album"`
					CoverID  string `json:"coverArt"`
					Duration int    `json:"duration"`
				} `json:"song"`
			} `json:"searchResult3"`
		} `json:"subsonic-response"`
	}
	_ = json.Unmarshal(body, &env)
	out := LibrarySearchResult{
		Artists: []LibraryArtist{},
		Albums:  []LibraryAlbum{},
		Songs:   []LibrarySong{},
	}
	for _, a := range env.SubsonicResponse.SearchResult3.Artist {
		out.Artists = append(out.Artists, LibraryArtist{ID: a.ID, Name: a.Name, CoverID: a.CoverID})
	}
	for _, a := range env.SubsonicResponse.SearchResult3.Album {
		out.Albums = append(out.Albums, LibraryAlbum{ID: a.ID, Name: a.Name, Artist: a.Artist, CoverID: a.CoverID})
	}
	for _, sng := range env.SubsonicResponse.SearchResult3.Song {
		out.Songs = append(out.Songs, LibrarySong{
			ID: sng.ID, Title: sng.Title, Artist: sng.Artist, Album: sng.Album,
			CoverID: sng.CoverID, Duration: sng.Duration,
		})
	}
	return out
}

func parseArtist(body []byte) (LibraryArtistDetail, bool) {
	var env struct {
		SubsonicResponse struct {
			Artist struct {
				ID      string `json:"id"`
				Name    string `json:"name"`
				CoverID string `json:"coverArt"`
				Album   []struct {
					ID      string `json:"id"`
					Name    string `json:"name"`
					Artist  string `json:"artist"`
					CoverID string `json:"coverArt"`
				} `json:"album"`
			} `json:"artist"`
			Status string `json:"status"`
		} `json:"subsonic-response"`
	}
	if err := json.Unmarshal(body, &env); err != nil {
		return LibraryArtistDetail{}, false
	}
	if !strings.EqualFold(env.SubsonicResponse.Status, "ok") || env.SubsonicResponse.Artist.ID == "" {
		return LibraryArtistDetail{}, false
	}
	a := env.SubsonicResponse.Artist
	detail := LibraryArtistDetail{
		Artist: LibraryArtist{ID: a.ID, Name: a.Name, CoverID: a.CoverID},
		Albums: []LibraryAlbum{},
	}
	for _, al := range a.Album {
		artistName := al.Artist
		if artistName == "" {
			artistName = a.Name
		}
		detail.Albums = append(detail.Albums, LibraryAlbum{
			ID: al.ID, Name: al.Name, Artist: artistName, CoverID: al.CoverID,
		})
	}
	return detail, true
}

func parseAlbum(body []byte) (LibraryAlbumDetail, bool) {
	var env struct {
		SubsonicResponse struct {
			Album struct {
				ID      string `json:"id"`
				Name    string `json:"name"`
				Artist  string `json:"artist"`
				CoverID string `json:"coverArt"`
				Song    []struct {
					ID       string `json:"id"`
					Title    string `json:"title"`
					Artist   string `json:"artist"`
					Album    string `json:"album"`
					CoverID  string `json:"coverArt"`
					Duration int    `json:"duration"`
				} `json:"song"`
			} `json:"album"`
			Status string `json:"status"`
		} `json:"subsonic-response"`
	}
	if err := json.Unmarshal(body, &env); err != nil {
		return LibraryAlbumDetail{}, false
	}
	if !strings.EqualFold(env.SubsonicResponse.Status, "ok") || env.SubsonicResponse.Album.ID == "" {
		return LibraryAlbumDetail{}, false
	}
	a := env.SubsonicResponse.Album
	detail := LibraryAlbumDetail{
		LibraryAlbum: LibraryAlbum{ID: a.ID, Name: a.Name, Artist: a.Artist, CoverID: a.CoverID},
		Tracks:       []LibrarySong{},
	}
	for _, sng := range a.Song {
		detail.Tracks = append(detail.Tracks, LibrarySong{
			ID: sng.ID, Title: sng.Title, Artist: sng.Artist, Album: sng.Album,
			CoverID: sng.CoverID, Duration: sng.Duration,
		})
	}
	return detail, true
}

func parseSong(body []byte) (LibrarySong, bool) {
	var env struct {
		SubsonicResponse struct {
			Song struct {
				ID       string `json:"id"`
				Title    string `json:"title"`
				Artist   string `json:"artist"`
				Album    string `json:"album"`
				CoverID  string `json:"coverArt"`
				Duration int    `json:"duration"`
			} `json:"song"`
			Status string `json:"status"`
		} `json:"subsonic-response"`
	}
	if err := json.Unmarshal(body, &env); err != nil {
		return LibrarySong{}, false
	}
	if !strings.EqualFold(env.SubsonicResponse.Status, "ok") || env.SubsonicResponse.Song.ID == "" {
		return LibrarySong{}, false
	}
	sng := env.SubsonicResponse.Song
	return LibrarySong{
		ID: sng.ID, Title: sng.Title, Artist: sng.Artist, Album: sng.Album,
		CoverID: sng.CoverID, Duration: sng.Duration,
	}, true
}
