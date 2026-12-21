package httpserver

import (
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/buildinfo"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/cloud"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/config"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/kv"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/metrics"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/model"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/party"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/sse"
)

// Server wires HTTP routes for the gateway.
type Server struct {
	cfg          config.Config
	gw           *proxy.Gateway
	svc          *party.Service
	hub          *sse.Hub
	log          *slog.Logger
	mux          *http.ServeMux
	allowOrigins []string
	cloud        *cloud.Service
}

// SetCloud attaches the cloud ingest service. Nil keeps cloud routes disabled.
func (s *Server) SetCloud(svc *cloud.Service) {
	s.cloud = svc
}

// New builds the HTTP server.
func New(cfg config.Config, gw *proxy.Gateway, svc *party.Service, hub *sse.Hub, log *slog.Logger) *Server {
	s := &Server{
		cfg:          cfg,
		gw:           gw,
		svc:          svc,
		hub:          hub,
		log:          log,
		mux:          http.NewServeMux(),
		allowOrigins: ParseCORSOrigins(cfg.PublicBaseURL, cfg.CORSOrigins),
	}
	s.routes()
	return s
}

// Handler returns the root handler. /metrics is outside GzipJSON so scrapers get
// plain Prometheus text; other routes get JSON gzip when Accept-Encoding allows.
func (s *Server) Handler() http.Handler {
	root := http.NewServeMux()
	root.Handle("GET /metrics", metrics.Handler())
	root.Handle("/", GzipJSON(MetricsMiddleware(s.mux)))
	return SecurityHeaders(root)
}

func (s *Server) routes() {
	s.mux.HandleFunc("GET /healthz", s.handleHealthz)
	s.mux.HandleFunc("GET /rest/ext/party/health", s.handlePartyHealth)

	s.mux.HandleFunc("POST /rest/ext/party/sessions", s.handleCreateSession)
	s.mux.HandleFunc("POST /rest/ext/party/sessions/{id}/join", s.handleJoin)
	s.mux.HandleFunc("GET /rest/ext/party/sessions/{id}", s.handleGetSession)
	s.mux.HandleFunc("POST /rest/ext/party/sessions/{id}/queue", s.handleQueue)
	s.mux.HandleFunc("POST /rest/ext/party/sessions/{id}/transport", s.handleTransport)
	s.mux.HandleFunc("PATCH /rest/ext/party/sessions/{id}/permissions", s.handlePermissions)
	s.mux.HandleFunc("POST /rest/ext/party/sessions/{id}/playback-node", s.handlePlaybackNode)
	s.mux.HandleFunc("POST /rest/ext/party/sessions/{id}/playback-node/heartbeat", s.handleHeartbeat)
	s.mux.HandleFunc("POST /rest/ext/party/sessions/{id}/kick", s.handleKick)
	s.mux.HandleFunc("DELETE /rest/ext/party/sessions/{id}", s.handleEnd)
	s.mux.HandleFunc("GET /rest/ext/party/resolve", s.handleResolve)
	s.mux.HandleFunc("GET /rest/ext/party/sessions/{id}/events", s.handleEvents)
	s.mux.HandleFunc("GET /rest/ext/party/sessions/{id}/library/search", s.handleLibrarySearch)
	s.mux.HandleFunc("GET /rest/ext/party/sessions/{id}/library/artist/{artistId}", s.handleLibraryArtist)
	s.mux.HandleFunc("GET /rest/ext/party/sessions/{id}/library/album/{albumId}", s.handleLibraryAlbum)
	s.mux.HandleFunc("GET /rest/ext/party/sessions/{id}/library/song/{songId}", s.handleLibrarySong)
	s.mux.HandleFunc("GET /rest/ext/party/sessions/{id}/library/cover/{coverId}", s.handleLibraryCover)
	s.mux.HandleFunc("GET /rest/ext/party/sessions/{id}/library/stream/{trackId}", s.handleLibraryStream)
	s.mux.HandleFunc("GET /rest/ext/party/sessions/{id}/suggestions", s.handleListSuggestions)
	s.mux.HandleFunc("POST /rest/ext/party/sessions/{id}/suggestions", s.handleCreateSuggestion)
	s.mux.HandleFunc("POST /rest/ext/party/sessions/{id}/suggestions/{suggestionId}/resolve", s.handleResolveSuggestion)
	s.mux.HandleFunc("GET /rest/ext/party/history", s.handleListHistory)
	s.mux.HandleFunc("GET /rest/ext/party/history/{id}", s.handleGetHistory)

	s.mux.HandleFunc("GET /party/{joinCode}", s.handleSPA)
	s.mux.HandleFunc("GET /party/assets/", s.handleAssets)
	s.mux.HandleFunc("GET /party/", s.handleSPAIndex)

	s.mux.HandleFunc("GET /library/assets/", s.handleLibraryAssets)
	s.mux.HandleFunc("GET /library/", s.handleLibrarySPA)
	s.mux.HandleFunc("GET /library", s.handleLibrarySPA)

	s.mux.HandleFunc("POST /rest/ext/library/upload", s.handleLibraryUpload)
	s.mux.HandleFunc("GET /rest/ext/library/shares", s.handleLibraryListShares)
	s.mux.HandleFunc("POST /rest/ext/library/shares", s.handleLibraryShare)
	s.mux.HandleFunc("DELETE /rest/ext/library/shares/{filename}", s.handleLibraryUnshare)
	s.mux.HandleFunc("POST /rest/ext/library/sessions/redeem", s.handleLibraryRedeemSession)
	s.mux.HandleFunc("GET /rest/ext/library/sessions", s.handleLibraryListSessions)
	s.mux.HandleFunc("POST /rest/ext/library/sessions", s.handleLibraryStartSession)
	s.mux.HandleFunc("DELETE /rest/ext/library/sessions", s.handleLibraryDeleteSessions)
	s.mux.HandleFunc("DELETE /rest/ext/library/sessions/{id}", s.handleLibraryDeleteSession)
	s.mux.HandleFunc("GET /rest/ext/library/cloud", s.handleLibraryCloudList)
	s.mux.HandleFunc("GET /rest/ext/library/cloud/{provider}/start", s.handleLibraryCloudStart)
	s.mux.HandleFunc("GET /rest/ext/library/cloud/{provider}/callback", s.handleLibraryCloudCallback)
	s.mux.HandleFunc("GET /rest/ext/library/cloud/{provider}/folders", s.handleLibraryCloudFolders)
	s.mux.HandleFunc("POST /rest/ext/library/cloud/{provider}/folder", s.handleLibraryCloudFolder)
	s.mux.HandleFunc("POST /rest/ext/library/cloud/{provider}/disconnect", s.handleLibraryCloudDisconnect)

	// Transparent Subsonic pass-through for everything else under /rest/
	s.mux.HandleFunc("/rest/", s.handlePassThrough)
}

func (s *Server) handleHealthz(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) handlePartyHealth(w http.ResponseWriter, r *http.Request) {
	reachable := s.gw.Ping("ftpmusic-session", "1.16.1")
	metrics.SetNDReachable(reachable)
	caps := []string{model.CapParty, model.CapPartyListenAlong}
	if strings.TrimSpace(s.cfg.MusicUploadRoot) != "" {
		caps = append(caps, model.CapLibraryUpload, model.CapLibraryPair)
	}
	writeJSON(w, http.StatusOK, party.HealthResponse{
		OK:              true,
		Version:         "1",
		ProtocolVersion: 2,
		NDReachable:     reachable,
		Push:            "sse",
		Build:           buildinfo.String(),
		Capabilities:    caps,
	})
}

func (s *Server) handleCreateSession(w http.ResponseWriter, r *http.Request) {
	if !s.requireOriginOrSubsonic(w, r) {
		return
	}
	creds := auth.ExtractSubsonicCreds(r)
	var req party.CreateSessionRequest
	if err := decodeJSON(r, &req); err != nil {
		s.fail(w, r, http.StatusBadRequest, "bad request", err)
		return
	}
	resp, err := s.svc.CreateSession(r.Context(), creds, req)
	if err != nil {
		if errors.Is(err, party.ErrSessionLimit) {
			s.fail(w, r, http.StatusConflict, "party session limit", err)
			return
		}
		s.fail(w, r, http.StatusUnauthorized, err.Error(), err)
		return
	}
	setMemberCookie(w, r, resp.MemberToken)
	writeJSON(w, http.StatusCreated, resp)
}

func (s *Server) handleJoin(w http.ResponseWriter, r *http.Request) {
	if !s.requireAllowlistedOrigin(w, r) {
		return
	}
	id := r.PathValue("id")
	var req party.JoinRequest
	if err := decodeJSON(r, &req); err != nil {
		s.fail(w, r, http.StatusBadRequest, "bad request", err)
		return
	}
	resp, err := s.svc.Join(r.Context(), id, req)
	if err != nil {
		status := http.StatusForbidden
		if errors.Is(err, kv.ErrNotFound) {
			status = http.StatusNotFound
		}
		if errors.Is(err, party.ErrRateLimited) {
			s.fail(w, r, http.StatusTooManyRequests, "rate limited", err)
			return
		}
		if errors.Is(err, party.ErrInvalidPIN) {
			s.fail(w, r, http.StatusForbidden, "invalid pin", err)
			return
		}
		if errors.Is(err, party.ErrInvalidJoinCode) {
			s.fail(w, r, http.StatusForbidden, "invalid join code", err)
			return
		}
		if errors.Is(err, kv.ErrSessionEnded) {
			s.fail(w, r, http.StatusGone, "session ended", err)
			return
		}
		if errors.Is(err, kv.ErrPartyFull) {
			s.fail(w, r, http.StatusForbidden, "party is full", err)
			return
		}
		if errors.Is(err, kv.ErrServerFull) {
			s.fail(w, r, http.StatusForbidden, "server is full", err)
			return
		}
		s.fail(w, r, status, err.Error(), err)
		return
	}
	setMemberCookie(w, r, resp.MemberToken)
	writeJSON(w, http.StatusOK, resp)
}

func (s *Server) handleGetSession(w http.ResponseWriter, r *http.Request) {
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	var since *int64
	if v := r.URL.Query().Get("sinceRevision"); v != "" {
		n, err := strconv.ParseInt(v, 10, 64)
		if err == nil {
			since = &n
		}
	}
	doc, unchanged, err := s.svc.Snapshot(r.Context(), id, since)
	if err != nil {
		s.writeStoreErr(w, r, err)
		return
	}
	if unchanged {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	writeJSON(w, http.StatusOK, doc)
}

func (s *Server) handleQueue(w http.ResponseWriter, r *http.Request) {
	if !s.requireBrowserOrigin(w, r) {
		return
	}
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	var op party.QueueOp
	if err := decodeJSON(r, &op); err != nil {
		s.fail(w, r, http.StatusBadRequest, "bad request", err)
		return
	}
	doc, err := s.svc.ApplyQueue(r.Context(), id, member, op)
	if err != nil {
		var conflict *party.ConflictError
		if errors.As(err, &conflict) {
			s.logHTTP(r, http.StatusConflict, err)
			writeJSON(w, http.StatusConflict, conflict.Session)
			return
		}
		if errors.Is(err, party.ErrForbidden) {
			s.fail(w, r, http.StatusForbidden, "forbidden", err)
			return
		}
		if errors.Is(err, party.ErrRateLimited) {
			s.fail(w, r, http.StatusTooManyRequests, "rate limited", err)
			return
		}
		if errors.Is(err, party.ErrQueueFull) {
			s.fail(w, r, http.StatusConflict, "queue is full", err)
			return
		}
		if errors.Is(err, kv.ErrSessionEnded) {
			s.fail(w, r, http.StatusGone, "session ended", err)
			return
		}
		s.fail(w, r, http.StatusBadRequest, err.Error(), err)
		return
	}
	writeJSON(w, http.StatusOK, doc)
}

func (s *Server) handleTransport(w http.ResponseWriter, r *http.Request) {
	if !s.requireBrowserOrigin(w, r) {
		return
	}
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	var op party.TransportOp
	if err := decodeJSON(r, &op); err != nil {
		s.fail(w, r, http.StatusBadRequest, "bad request", err)
		return
	}
	doc, err := s.svc.ApplyTransport(r.Context(), id, member, op)
	if err != nil {
		var conflict *party.ConflictError
		if errors.As(err, &conflict) {
			s.logHTTP(r, http.StatusConflict, err)
			writeJSON(w, http.StatusConflict, conflict.Session)
			return
		}
		if errors.Is(err, party.ErrForbidden) {
			s.fail(w, r, http.StatusForbidden, "forbidden", err)
			return
		}
		s.fail(w, r, http.StatusBadRequest, err.Error(), err)
		return
	}
	writeJSON(w, http.StatusOK, doc)
}

func (s *Server) handlePermissions(w http.ResponseWriter, r *http.Request) {
	if !s.requireBrowserOrigin(w, r) {
		return
	}
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	var patch party.PermissionsPatch
	if err := decodeJSON(r, &patch); err != nil {
		s.fail(w, r, http.StatusBadRequest, "bad request", err)
		return
	}
	doc, err := s.svc.PatchPermissions(r.Context(), id, member, patch)
	if err != nil {
		var conflict *party.ConflictError
		if errors.As(err, &conflict) {
			s.logHTTP(r, http.StatusConflict, err)
			writeJSON(w, http.StatusConflict, conflict.Session)
			return
		}
		s.fail(w, r, http.StatusForbidden, err.Error(), err)
		return
	}
	writeJSON(w, http.StatusOK, doc)
}

func (s *Server) handlePlaybackNode(w http.ResponseWriter, r *http.Request) {
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	creds := auth.ExtractSubsonicCreds(r)
	ndUser, err := s.svc.Auth.Validate(creds)
	if err != nil {
		s.fail(w, r, http.StatusUnauthorized, "unauthorized", err)
		return
	}
	var req party.PlaybackNodeRequest
	if err := decodeJSON(r, &req); err != nil {
		s.fail(w, r, http.StatusBadRequest, "bad request", err)
		return
	}
	doc, err := s.svc.RegisterPlaybackNode(r.Context(), id, member, req, ndUser)
	if err != nil {
		s.fail(w, r, http.StatusForbidden, err.Error(), err)
		return
	}
	writeJSON(w, http.StatusOK, doc)
}

func (s *Server) handleHeartbeat(w http.ResponseWriter, r *http.Request) {
	if !s.requireBrowserOrigin(w, r) {
		return
	}
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	var req party.HeartbeatRequest
	if err := decodeJSON(r, &req); err != nil {
		s.fail(w, r, http.StatusBadRequest, "bad request", err)
		return
	}
	if err := s.svc.Heartbeat(r.Context(), id, member, req); err != nil {
		if errors.Is(err, party.ErrNoPlaybackLease) {
			s.fail(w, r, http.StatusConflict, err.Error(), err)
			return
		}
		if errors.Is(err, kv.ErrSessionEnded) {
			s.fail(w, r, http.StatusGone, "session ended", err)
			return
		}
		s.fail(w, r, http.StatusForbidden, err.Error(), err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) handleKick(w http.ResponseWriter, r *http.Request) {
	if !s.requireBrowserOrigin(w, r) {
		return
	}
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	var req party.KickRequest
	if err := decodeJSON(r, &req); err != nil {
		s.fail(w, r, http.StatusBadRequest, "bad request", err)
		return
	}
	doc, err := s.svc.Kick(r.Context(), id, member, req)
	if err != nil {
		var conflict *party.ConflictError
		if errors.As(err, &conflict) {
			s.logHTTP(r, http.StatusConflict, err)
			writeJSON(w, http.StatusConflict, conflict.Session)
			return
		}
		if errors.Is(err, kv.ErrSessionEnded) {
			s.fail(w, r, http.StatusGone, "session ended", err)
			return
		}
		s.fail(w, r, http.StatusForbidden, err.Error(), err)
		return
	}
	writeJSON(w, http.StatusOK, doc)
}

func (s *Server) handleEnd(w http.ResponseWriter, r *http.Request) {
	if !s.requireBrowserOrigin(w, r) {
		return
	}
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	if err := s.svc.EndSession(r.Context(), id, member); err != nil {
		if errors.Is(err, kv.ErrSessionEnded) {
			s.fail(w, r, http.StatusGone, "session ended", err)
			return
		}
		s.fail(w, r, http.StatusForbidden, err.Error(), err)
		return
	}
	clearMemberCookie(w, r)
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) handleResolve(w http.ResponseWriter, r *http.Request) {
	code := r.URL.Query().Get("code")
	if code == "" {
		s.fail(w, r, http.StatusBadRequest, "code required", errors.New("code required"))
		return
	}
	resp, err := s.svc.Resolve(r.Context(), code)
	if err != nil {
		if errors.Is(err, party.ErrRateLimited) {
			s.fail(w, r, http.StatusTooManyRequests, "rate limited", err)
			return
		}
		s.writeStoreErr(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, resp)
}

func (s *Server) handleEvents(w http.ResponseWriter, r *http.Request) {
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	role := r.URL.Query().Get("role")
	if role == "" {
		role = "member"
	}
	if role == "playbackNode" && member.Role != party.RoleHost {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	doc, _, err := s.svc.Snapshot(r.Context(), id, nil)
	if err != nil {
		s.writeStoreErr(w, r, err)
		return
	}
	maxSession := s.svc.MaxSSEPerSession
	if maxSession <= 0 {
		maxSession = 16
	}
	maxMember := s.svc.MaxSSEPerMember
	if maxMember <= 0 {
		maxMember = 2
	}
	if s.hub.SessionClientCount(id) >= maxSession {
		s.fail(w, r, http.StatusTooManyRequests, "too many sse clients", nil)
		return
	}
	if s.hub.MemberClientCount(id, member.MemberID) >= maxMember {
		s.fail(w, r, http.StatusTooManyRequests, "too many sse clients", nil)
		return
	}
	client := s.hub.Subscribe(id, role, member.MemberID)
	defer s.hub.Unsubscribe(client)

	welcome := sse.Event{
		Name: "welcome",
		ID:   strconv.FormatInt(doc.Revision, 10),
		Data: map[string]any{
			"protocolVersion": 2,
			"revision":        doc.Revision,
			"session":         doc,
			"permissions":     doc.Permissions,
			"nodeOnline":      s.svc.NodeOnline(doc),
		},
	}
	sse.Serve(w, r, client, s.cfg.SSEHeartbeat, welcome)
}

func (s *Server) handleLibrarySearch(w http.ResponseWriter, r *http.Request) {
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" {
		s.fail(w, r, http.StatusBadRequest, "q required", errors.New("q required"))
		return
	}
	artistCount := queryInt(r, "artistCount", 10)
	albumCount := queryInt(r, "albumCount", 10)
	songCount := queryInt(r, "songCount", 20)
	res, err := s.svc.SearchLibrary(r.Context(), id, member, q, artistCount, albumCount, songCount)
	if err != nil {
		if err.Error() == "rate limited" || errors.Is(err, party.ErrRateLimited) {
			s.fail(w, r, http.StatusTooManyRequests, "rate limited", err)
			return
		}
		if errors.Is(err, kv.ErrSessionEnded) {
			s.fail(w, r, http.StatusGone, "session ended", err)
			return
		}
		s.fail(w, r, http.StatusBadGateway, err.Error(), err)
		return
	}
	writeJSON(w, http.StatusOK, res)
}

func (s *Server) handleLibraryArtist(w http.ResponseWriter, r *http.Request) {
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	artistID := r.PathValue("artistId")
	detail, err := s.svc.GetArtist(r.Context(), id, member, artistID)
	if err != nil {
		if err.Error() == "rate limited" {
			s.fail(w, r, http.StatusTooManyRequests, "rate limited", err)
			return
		}
		s.fail(w, r, http.StatusNotFound, "not found", err)
		return
	}
	writeJSON(w, http.StatusOK, detail)
}

func (s *Server) handleLibraryAlbum(w http.ResponseWriter, r *http.Request) {
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	albumID := r.PathValue("albumId")
	detail, err := s.svc.GetAlbum(r.Context(), id, member, albumID)
	if err != nil {
		if err.Error() == "rate limited" {
			s.fail(w, r, http.StatusTooManyRequests, "rate limited", err)
			return
		}
		s.fail(w, r, http.StatusNotFound, "not found", err)
		return
	}
	writeJSON(w, http.StatusOK, detail)
}

func (s *Server) handleLibrarySong(w http.ResponseWriter, r *http.Request) {
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	songID := r.PathValue("songId")
	song, err := s.svc.GetSong(r.Context(), id, member, songID)
	if err != nil {
		if errors.Is(err, party.ErrRateLimited) {
			s.fail(w, r, http.StatusTooManyRequests, "rate limited", err)
			return
		}
		if errors.Is(err, kv.ErrSessionEnded) {
			s.fail(w, r, http.StatusGone, "session ended", err)
			return
		}
		s.fail(w, r, http.StatusNotFound, "not found", err)
		return
	}
	writeJSON(w, http.StatusOK, song)
}

func (s *Server) handleLibraryCover(w http.ResponseWriter, r *http.Request) {
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	coverID := r.PathValue("coverId")
	size := queryInt(r, "size", 300)
	res, err := s.svc.GetCover(r.Context(), id, member, coverID, size)
	if err != nil {
		if errors.Is(err, party.ErrRateLimited) || err.Error() == "rate limited" {
			s.fail(w, r, http.StatusTooManyRequests, "rate limited", err)
			return
		}
		if errors.Is(err, kv.ErrSessionEnded) {
			s.fail(w, r, http.StatusGone, "session ended", err)
			return
		}
		s.fail(w, r, http.StatusBadGateway, err.Error(), err)
		return
	}
	if res.Status >= 400 {
		s.fail(w, r, http.StatusNotFound, "not found", err)
		return
	}
	w.Header().Set("Content-Type", res.ContentType)
	w.Header().Set("Cache-Control", "private, max-age=300")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(res.Body)
}

func (s *Server) handleListSuggestions(w http.ResponseWriter, r *http.Request) {
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	list, err := s.svc.ListSuggestions(r.Context(), id, member)
	if err != nil {
		if errors.Is(err, kv.ErrNotFound) {
			s.fail(w, r, http.StatusNotFound, "not found", err)
			return
		}
		s.fail(w, r, http.StatusBadRequest, err.Error(), err)
		return
	}
	if list == nil {
		list = []party.Suggestion{}
	}
	writeJSON(w, http.StatusOK, party.SuggestionsListResponse{Suggestions: list})
}

func (s *Server) handleListHistory(w http.ResponseWriter, r *http.Request) {
	creds := auth.ExtractSubsonicCreds(r)
	resp, err := s.svc.ListHistory(r.Context(), creds)
	if err != nil {
		s.fail(w, r, http.StatusUnauthorized, err.Error(), err)
		return
	}
	writeJSON(w, http.StatusOK, resp)
}

func (s *Server) handleGetHistory(w http.ResponseWriter, r *http.Request) {
	creds := auth.ExtractSubsonicCreds(r)
	id := r.PathValue("id")
	detail, err := s.svc.GetHistory(r.Context(), creds, id)
	if err != nil {
		if errors.Is(err, kv.ErrNotFound) {
			s.fail(w, r, http.StatusNotFound, "not found", err)
			return
		}
		if strings.Contains(err.Error(), "auth:") {
			s.fail(w, r, http.StatusUnauthorized, err.Error(), err)
			return
		}
		s.fail(w, r, http.StatusBadRequest, err.Error(), err)
		return
	}
	writeJSON(w, http.StatusOK, detail)
}

func (s *Server) handleCreateSuggestion(w http.ResponseWriter, r *http.Request) {
	if !s.requireBrowserOrigin(w, r) {
		return
	}
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	var req party.CreateSuggestionRequest
	if err := decodeJSON(r, &req); err != nil {
		s.fail(w, r, http.StatusBadRequest, "bad request", err)
		return
	}
	sug, err := s.svc.CreateSuggestion(r.Context(), id, member, req)
	if err != nil {
		switch {
		case errors.Is(err, party.ErrSuggestMode), errors.Is(err, party.ErrForbidden):
			s.fail(w, r, http.StatusForbidden, err.Error(), err)
		case err.Error() == "rate limited":
			s.fail(w, r, http.StatusTooManyRequests, "rate limited", err)
		case err.Error() == "trackId or albumId required",
			err.Error() == "trackId required":
			s.fail(w, r, http.StatusBadRequest, err.Error(), err)
		default:
			s.fail(w, r, http.StatusBadRequest, err.Error(), err)
		}
		return
	}
	writeJSON(w, http.StatusCreated, sug)
}

func (s *Server) handleResolveSuggestion(w http.ResponseWriter, r *http.Request) {
	if !s.requireBrowserOrigin(w, r) {
		return
	}
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	suggestionID := r.PathValue("suggestionId")
	var req party.ResolveSuggestionRequest
	if err := decodeJSON(r, &req); err != nil {
		s.fail(w, r, http.StatusBadRequest, "bad request", err)
		return
	}
	doc, ev, err := s.svc.ResolveSuggestion(r.Context(), id, member, suggestionID, req)
	if err != nil {
		var conflict *party.ConflictError
		if errors.As(err, &conflict) {
			s.logHTTP(r, http.StatusConflict, err)
			writeJSON(w, http.StatusConflict, conflict.Session)
			return
		}
		switch {
		case errors.Is(err, party.ErrForbidden), errors.Is(err, party.ErrSuggestMode):
			s.fail(w, r, http.StatusForbidden, err.Error(), err)
		case errors.Is(err, party.ErrSuggestionNotFound):
			s.fail(w, r, http.StatusNotFound, err.Error(), err)
		default:
			s.fail(w, r, http.StatusBadRequest, err.Error(), err)
		}
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"session":    doc,
		"resolution": ev,
	})
}

func (s *Server) handleLibraryStream(w http.ResponseWriter, r *http.Request) {
	member, ok := s.requireMember(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if member.SessionID != id {
		s.fail(w, r, http.StatusForbidden, "forbidden", nil)
		return
	}
	trackID := r.PathValue("trackId")
	stream, err := s.svc.OpenQueueStream(r.Context(), id, member, trackID, r.Header.Get("Range"))
	if err != nil {
		switch {
		case errors.Is(err, party.ErrStreamMode), errors.Is(err, party.ErrStreamTrackNotInQueue), errors.Is(err, party.ErrForbidden):
			s.fail(w, r, http.StatusForbidden, err.Error(), err)
		case errors.Is(err, party.ErrRateLimited):
			s.fail(w, r, http.StatusTooManyRequests, "rate limited", err)
		case errors.Is(err, kv.ErrSessionEnded):
			s.fail(w, r, http.StatusGone, "session ended", err)
		case err.Error() == "trackId required":
			s.fail(w, r, http.StatusBadRequest, err.Error(), err)
		default:
			if errors.Is(err, kv.ErrNotFound) {
				s.fail(w, r, http.StatusNotFound, "not found", err)
				return
			}
			s.fail(w, r, http.StatusBadGateway, err.Error(), err)
		}
		return
	}
	defer stream.Close()
	if stream.Status >= 400 {
		s.fail(w, r, stream.Status, "upstream stream error", nil)
		return
	}
	w.Header().Set("Content-Type", stream.ContentType)
	w.Header().Set("Cache-Control", "private, no-store")
	if stream.AcceptRanges != "" {
		w.Header().Set("Accept-Ranges", stream.AcceptRanges)
	} else {
		w.Header().Set("Accept-Ranges", "bytes")
	}
	if stream.ContentRange != "" {
		w.Header().Set("Content-Range", stream.ContentRange)
	}
	if stream.ContentLength != "" {
		w.Header().Set("Content-Length", stream.ContentLength)
	}
	w.WriteHeader(stream.Status)
	_, _ = io.Copy(w, stream.Body)
}

func (s *Server) handlePassThrough(w http.ResponseWriter, r *http.Request) {
	if strings.HasPrefix(r.URL.Path, "/rest/ext/party") {
		s.fail(w, r, http.StatusNotFound, "404 page not found", nil)
		return
	}
	s.gw.ServeHTTP(w, r)
}

func (s *Server) handleSPA(w http.ResponseWriter, r *http.Request) {
	s.serveSPAIndex(w, r)
}

func (s *Server) handleSPAIndex(w http.ResponseWriter, r *http.Request) {
	s.serveSPAIndex(w, r)
}

func (s *Server) serveSPAIndex(w http.ResponseWriter, r *http.Request) {
	index := filepath.Join(s.cfg.StaticDir, "index.html")
	// The HTML shell must revalidate. Hashed assets can stay cached.
	w.Header().Set("Cache-Control", "no-store")
	if _, err := os.Stat(index); err != nil {
		// Dev fallback: minimal shell so /party/{code} is reachable before SPA build.
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = io.WriteString(w, `<!doctype html><html><head><meta charset="utf-8"/><meta name="viewport" content="width=device-width,initial-scale=1"/><title>Web Jam</title></head><body><div id="root">Web Jam SPA not built. Run npm run build in web/party.</div><script>window.__JOIN_CODE__=`+strconv.Quote(r.PathValue("joinCode"))+`;</script></body></html>`)
		return
	}
	http.ServeFile(w, r, index)
}

func (s *Server) handleAssets(w http.ResponseWriter, r *http.Request) {
	rel := strings.TrimPrefix(r.URL.Path, "/party/assets/")
	rel = path.Clean(rel)
	if rel == "." || rel == ".." || strings.HasPrefix(rel, "../") {
		s.fail(w, r, http.StatusNotFound, "404 page not found", nil)
		return
	}
	base := filepath.Clean(filepath.Join(s.cfg.StaticDir, "assets"))
	full := filepath.Join(base, filepath.FromSlash(rel))
	if !strings.HasPrefix(full, base+string(filepath.Separator)) && full != base {
		s.fail(w, r, http.StatusNotFound, "404 page not found", nil)
		return
	}
	http.ServeFile(w, r, full)
}

func (s *Server) handleLibrarySPA(w http.ResponseWriter, r *http.Request) {
	index := filepath.Join(s.cfg.LibraryStaticDir, "index.html")
	w.Header().Set("Cache-Control", "no-store")
	if _, err := os.Stat(index); err != nil {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = io.WriteString(w, `<!doctype html><html lang="en"><head><meta charset="utf-8"/><meta name="viewport" content="width=device-width,initial-scale=1"/><title>Your library</title></head><body><div id="root">Library SPA not built. Run npm run build in web/library.</div></body></html>`)
		return
	}
	http.ServeFile(w, r, index)
}

func (s *Server) handleLibraryAssets(w http.ResponseWriter, r *http.Request) {
	rel := strings.TrimPrefix(r.URL.Path, "/library/assets/")
	rel = path.Clean(rel)
	if rel == "." || rel == ".." || strings.HasPrefix(rel, "../") {
		s.fail(w, r, http.StatusNotFound, "404 page not found", nil)
		return
	}
	base := filepath.Clean(filepath.Join(s.cfg.LibraryStaticDir, "assets"))
	full := filepath.Join(base, filepath.FromSlash(rel))
	if !strings.HasPrefix(full, base+string(filepath.Separator)) && full != base {
		s.fail(w, r, http.StatusNotFound, "404 page not found", nil)
		return
	}
	http.ServeFile(w, r, full)
}

func (s *Server) requireMember(w http.ResponseWriter, r *http.Request) (kv.MemberRecord, bool) {
	token := auth.ExtractMemberToken(r)
	rec, err := s.svc.MemberFromToken(r.Context(), token)
	if err != nil {
		s.fail(w, r, http.StatusUnauthorized, "unauthorized", err)
		return kv.MemberRecord{}, false
	}
	return rec, true
}

func decodeJSON(r *http.Request, dst any) error {
	defer r.Body.Close()
	dec := json.NewDecoder(io.LimitReader(r.Body, 1<<20))
	return dec.Decode(dst)
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func (s *Server) writeStoreErr(w http.ResponseWriter, r *http.Request, err error) {
	if errors.Is(err, kv.ErrNotFound) {
		s.fail(w, r, http.StatusNotFound, "not found", err)
		return
	}
	if errors.Is(err, kv.ErrSessionEnded) {
		s.fail(w, r, http.StatusGone, "session ended", err)
		return
	}
	s.fail(w, r, http.StatusInternalServerError, err.Error(), err)
}

func setMemberCookie(w http.ResponseWriter, r *http.Request, token string) {
	http.SetCookie(w, &http.Cookie{
		Name:     "memberToken",
		Value:    token,
		Path:     "/",
		HttpOnly: true,
		Secure:   requestIsHTTPS(r),
		SameSite: http.SameSiteLaxMode,
		MaxAge:   int((4 * time.Hour).Seconds()),
	})
}

func clearMemberCookie(w http.ResponseWriter, r *http.Request) {
	http.SetCookie(w, &http.Cookie{
		Name:     "memberToken",
		Value:    "",
		Path:     "/",
		HttpOnly: true,
		Secure:   requestIsHTTPS(r),
		SameSite: http.SameSiteLaxMode,
		MaxAge:   -1,
	})
}

func requestIsHTTPS(r *http.Request) bool {
	if r.TLS != nil {
		return true
	}
	proto := strings.ToLower(r.Header.Get("X-Forwarded-Proto"))
	return proto == "https"
}

func queryInt(r *http.Request, key string, def int) int {
	v := r.URL.Query().Get(key)
	if v == "" {
		return def
	}
	n, err := strconv.Atoi(v)
	if err != nil {
		return def
	}
	return n
}
