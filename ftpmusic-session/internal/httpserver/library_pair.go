package httpserver

import (
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/kv"
)

const libraryCookie = "libraryToken"

type libraryStartBody struct {
	Label string `json:"label"`
}

type libraryStartResponse struct {
	Code      string `json:"code"`
	ExpiresIn int    `json:"expiresIn"`
	PageURL   string `json:"pageUrl"`
	ID        string `json:"id"`
}

type libraryRedeemBody struct {
	Code string `json:"code"`
}

var (
	redeemMu  sync.Mutex
	redeemWin time.Time
	redeemN   = map[string]int{}
)

func (s *Server) handleLibraryStartSession(w http.ResponseWriter, r *http.Request) {
	if s.rejectIfUploadDisabled(w, r) {
		return
	}
	username, ok := s.requireSubsonicUser(w, r)
	if !ok {
		return
	}
	if !libraryUsernameOK(username) {
		s.libraryFail(w, r, http.StatusBadRequest, "invalidUsername", nil)
		return
	}
	var req libraryStartBody
	if err := decodeJSONOptional(r, &req); err != nil {
		s.libraryFail(w, r, http.StatusBadRequest, "invalidJSON", err)
		return
	}
	ttl := s.libraryPairTTL()
	id, code, err := s.svc.Store.StartLibrarySession(r.Context(), username, req.Label, ttl, s.libraryIdle(), s.libraryMax(), s.libraryLimit())
	if errors.Is(err, kv.ErrLibrarySessionLimit) {
		s.libraryFail(w, r, http.StatusConflict, "sessionLimit", err)
		return
	}
	if err != nil {
		s.libraryFail(w, r, http.StatusInternalServerError, "internal", err)
		return
	}
	base := strings.TrimRight(s.cfg.PublicBaseURL, "/")
	writeJSON(w, http.StatusOK, libraryStartResponse{
		Code:      code,
		ExpiresIn: int(ttl.Seconds()),
		PageURL:   base + "/library",
		ID:        id,
	})
}

func (s *Server) handleLibraryRedeemSession(w http.ResponseWriter, r *http.Request) {
	if s.rejectIfUploadDisabled(w, r) {
		return
	}
	if !s.requireAllowlistedOrigin(w, r) {
		return
	}
	if !allowLibraryRedeem(clientIP(r)) {
		s.libraryFail(w, r, http.StatusTooManyRequests, "rateLimited", errors.New("rate limited"))
		return
	}
	var req libraryRedeemBody
	if err := decodeJSON(r, &req); err != nil {
		s.libraryFail(w, r, http.StatusBadRequest, "invalidJSON", err)
		return
	}
	token, err := s.svc.Store.RedeemLibrarySession(r.Context(), req.Code, r.UserAgent(), s.libraryIdle(), s.libraryMax())
	if err != nil {
		// Only burn on code-level failures. Transient store errors must not
		// consume the five-hit budget for a still-valid pending code.
		if errors.Is(err, kv.ErrLibraryCode) {
			s.svc.Store.FailLibraryCode(r.Context(), req.Code)
			s.libraryFail(w, r, http.StatusUnauthorized, "unauthorized", kv.ErrLibraryCode)
			return
		}
		s.libraryFail(w, r, http.StatusInternalServerError, "internal", err)
		return
	}
	s.setLibraryCookie(w, r, token)
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) handleLibraryListSessions(w http.ResponseWriter, r *http.Request) {
	if s.rejectIfUploadDisabled(w, r) {
		return
	}
	user, hash, ok := s.libraryUser(w, r)
	if !ok {
		return
	}
	rows, err := s.svc.Store.ListLibrarySessions(r.Context(), user, hash, s.libraryIdle(), s.libraryMax())
	if err != nil {
		s.libraryFail(w, r, http.StatusInternalServerError, "internal", err)
		return
	}
	if rows == nil {
		rows = []kv.LibrarySessionRow{}
	}
	writeJSON(w, http.StatusOK, rows)
}

func (s *Server) handleLibraryDeleteSessions(w http.ResponseWriter, r *http.Request) {
	if s.rejectIfUploadDisabled(w, r) {
		return
	}
	if !s.requireOriginUnlessSubsonic(w, r) {
		return
	}
	tok := libraryTokenFrom(r)
	if tok != "" {
		_, err := s.svc.Store.DeleteLibrarySessionByToken(r.Context(), tok)
		if err != nil && !errors.Is(err, kv.ErrNotFound) {
			s.libraryFail(w, r, http.StatusInternalServerError, "internal", err)
			return
		}
		s.clearLibraryCookie(w, r)
		w.WriteHeader(http.StatusNoContent)
		return
	}
	username, ok := s.requireSubsonicUser(w, r)
	if !ok {
		return
	}
	if err := s.svc.Store.DeleteAllLibrarySessions(r.Context(), username); err != nil {
		s.libraryFail(w, r, http.StatusInternalServerError, "internal", err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) handleLibraryDeleteSession(w http.ResponseWriter, r *http.Request) {
	if s.rejectIfUploadDisabled(w, r) {
		return
	}
	if !s.requireOriginUnlessSubsonic(w, r) {
		return
	}
	user, hash, ok := s.libraryUser(w, r)
	if !ok {
		return
	}
	id := r.PathValue("id")
	if err := s.svc.Store.DeleteLibrarySession(r.Context(), user, id); err != nil {
		if errors.Is(err, kv.ErrNotFound) {
			s.libraryFail(w, r, http.StatusNotFound, "notFound", err)
			return
		}
		s.libraryFail(w, r, http.StatusInternalServerError, "internal", err)
		return
	}
	if hash != "" {
		if rec, err := s.svc.Store.TouchLibrarySession(r.Context(), libraryTokenFrom(r), s.libraryIdle(), s.libraryMax()); err != nil || rec == "" {
			s.clearLibraryCookie(w, r)
		}
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) libraryUser(w http.ResponseWriter, r *http.Request) (username, tokenHash string, ok bool) {
	tok := libraryTokenFrom(r)
	if tok != "" {
		user, err := s.svc.Store.TouchLibrarySession(r.Context(), tok, s.libraryIdle(), s.libraryMax())
		if err == nil && user != "" {
			s.setLibraryCookie(w, r, tok)
			return user, auth.HashToken(tok), true
		}
		creds := auth.ExtractSubsonicCreds(r)
		if creds.User == "" && creds.Password == "" && creds.Token == "" {
			s.libraryFail(w, r, http.StatusUnauthorized, "unauthorized", err)
			return "", "", false
		}
	}
	user, ok := s.requireSubsonicUser(w, r)
	return user, "", ok
}

func (s *Server) libraryPairTTL() time.Duration {
	if s.cfg.LibraryPairTTL > 0 {
		return s.cfg.LibraryPairTTL
	}
	return 3 * time.Minute
}

func (s *Server) libraryIdle() time.Duration {
	if s.cfg.LibrarySessionIdle > 0 {
		return s.cfg.LibrarySessionIdle
	}
	return 15 * time.Minute
}

func (s *Server) libraryMax() time.Duration {
	if s.cfg.LibrarySessionMax > 0 {
		return s.cfg.LibrarySessionMax
	}
	return 6 * time.Hour
}

func (s *Server) libraryLimit() int {
	if s.cfg.LibrarySessionLimit > 0 {
		return s.cfg.LibrarySessionLimit
	}
	return 8
}

func libraryTokenFrom(r *http.Request) string {
	c, err := r.Cookie(libraryCookie)
	if err != nil {
		return ""
	}
	return c.Value
}

func (s *Server) setLibraryCookie(w http.ResponseWriter, r *http.Request, token string) {
	http.SetCookie(w, &http.Cookie{
		Name:     libraryCookie,
		Value:    token,
		Path:     "/rest/ext/library",
		HttpOnly: true,
		Secure:   requestIsHTTPS(r),
		SameSite: http.SameSiteLaxMode,
		MaxAge:   int(s.libraryIdle().Seconds()),
	})
}

func (s *Server) clearLibraryCookie(w http.ResponseWriter, r *http.Request) {
	http.SetCookie(w, &http.Cookie{
		Name:     libraryCookie,
		Value:    "",
		Path:     "/rest/ext/library",
		HttpOnly: true,
		Secure:   requestIsHTTPS(r),
		SameSite: http.SameSiteLaxMode,
		MaxAge:   -1,
	})
}

func allowLibraryRedeem(ip string) bool {
	if ip == "" {
		ip = "unknown"
	}
	redeemMu.Lock()
	defer redeemMu.Unlock()
	now := time.Now()
	if now.Sub(redeemWin) >= time.Minute {
		redeemWin = now
		redeemN = map[string]int{}
	}
	// Cap map growth if a client still spoofs many identities within a window.
	if _, ok := redeemN[ip]; !ok && len(redeemN) >= 10_000 {
		return false
	}
	if redeemN[ip] >= 10 {
		return false
	}
	redeemN[ip]++
	return true
}

// clientIP prefers the rightmost X-Forwarded-For hop (appended by the edge
// proxy). Leftmost is client-controlled when the proxy appends rather than
// replaces, which would bypass the redeem rate limit.
func clientIP(r *http.Request) string {
	if xff := r.Header.Get("X-Forwarded-For"); xff != "" {
		parts := strings.Split(xff, ",")
		for i := len(parts) - 1; i >= 0; i-- {
			ip := strings.TrimSpace(parts[i])
			if ip != "" {
				return ip
			}
		}
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

func resetLibraryRedeemLimiter() {
	redeemMu.Lock()
	defer redeemMu.Unlock()
	redeemWin = time.Time{}
	redeemN = map[string]int{}
}

func decodeJSONOptional(r *http.Request, dst any) error {
	if r.Body == nil {
		return nil
	}
	defer r.Body.Close()
	dec := json.NewDecoder(io.LimitReader(r.Body, 1<<20))
	err := dec.Decode(dst)
	if errors.Is(err, io.EOF) {
		return nil
	}
	return err
}
