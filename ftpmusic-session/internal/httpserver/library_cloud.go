package httpserver

import (
	"errors"
	"net/http"
	"os"
	"path/filepath"
	"strings"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/cloud"
)

type cloudFolderRequest struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

func (s *Server) handleLibraryCloudList(w http.ResponseWriter, r *http.Request) {
	if s.rejectIfCloudDisabled(w, r) {
		return
	}
	username, _, ok := s.libraryUser(w, r)
	if !ok {
		return
	}
	rows, err := s.cloud.List(r.Context(), username)
	if err != nil {
		s.libraryFail(w, r, http.StatusInternalServerError, "internal", err)
		return
	}
	if rows == nil {
		rows = []cloud.Connection{}
	}
	providers := s.cloud.Providers()
	if providers == nil {
		providers = []string{}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"providers":   providers,
		"connections": rows,
	})
}

func (s *Server) handleLibraryCloudStart(w http.ResponseWriter, r *http.Request) {
	provider, ok := s.requireCloudProvider(w, r)
	if !ok {
		return
	}
	username, _, ok := s.libraryUser(w, r)
	if !ok {
		return
	}
	if !libraryUsernameOK(username) {
		s.libraryFail(w, r, http.StatusBadRequest, "invalidUsername", nil)
		return
	}
	if !s.requirePrivateLibrary(w, r, username) {
		return
	}
	if !s.allowCloudStartNavigation(w, r) {
		return
	}
	url, err := s.cloud.StartURL(r.Context(), username, provider)
	if err != nil {
		s.writeCloudErr(w, r, err)
		return
	}
	http.Redirect(w, r, url, http.StatusFound)
}

func (s *Server) handleLibraryCloudCallback(w http.ResponseWriter, r *http.Request) {
	if s.rejectIfCloudDisabled(w, r) {
		return
	}
	provider := r.PathValue("provider")
	if !cloud.Known(provider) {
		s.libraryFail(w, r, http.StatusNotFound, "notFound", nil)
		return
	}
	if !s.cloud.EnabledProvider(provider) {
		s.libraryFail(w, r, http.StatusNotImplemented, "cloudDisabled", nil)
		return
	}
	state := r.URL.Query().Get("state")
	username, _, ok := s.libraryUser(w, r)
	if !ok {
		s.cloud.ConsumeState(r.Context(), state)
		return
	}
	if !libraryUsernameOK(username) {
		s.cloud.ConsumeState(r.Context(), state)
		s.libraryFail(w, r, http.StatusBadRequest, "invalidUsername", nil)
		return
	}
	if r.URL.Query().Get("error") != "" {
		s.cloud.ConsumeState(r.Context(), state)
		http.Redirect(w, r, "/library", http.StatusFound)
		return
	}
	code := r.URL.Query().Get("code")
	if state == "" || code == "" {
		s.cloud.ConsumeState(r.Context(), state)
		s.libraryFail(w, r, http.StatusBadRequest, "invalidOAuthState", nil)
		return
	}
	if err := s.cloud.Callback(r.Context(), username, provider, state, code); err != nil {
		switch {
		case errors.Is(err, cloud.ErrBind):
			s.libraryFail(w, r, http.StatusUnauthorized, "unauthorized", err)
		case errors.Is(err, cloud.ErrState):
			s.libraryFail(w, r, http.StatusBadRequest, "invalidOAuthState", err)
		default:
			http.Redirect(w, r, "/library", http.StatusFound)
		}
		return
	}
	http.Redirect(w, r, "/library", http.StatusFound)
}

func (s *Server) handleLibraryCloudFolders(w http.ResponseWriter, r *http.Request) {
	provider, ok := s.requireCloudProvider(w, r)
	if !ok {
		return
	}
	username, _, ok := s.libraryUser(w, r)
	if !ok {
		return
	}
	folders, err := s.cloud.Folders(r.Context(), username, provider, r.URL.Query().Get("parent"))
	if err != nil {
		s.writeCloudErr(w, r, err)
		return
	}
	if folders == nil {
		folders = []cloud.Folder{}
	}
	writeJSON(w, http.StatusOK, folders)
}

func (s *Server) handleLibraryCloudFolder(w http.ResponseWriter, r *http.Request) {
	provider, ok := s.requireCloudProvider(w, r)
	if !ok {
		return
	}
	if !s.requireOriginUnlessSubsonic(w, r) {
		return
	}
	username, _, ok := s.libraryUser(w, r)
	if !ok {
		return
	}
	if !libraryUsernameOK(username) {
		s.libraryFail(w, r, http.StatusBadRequest, "invalidUsername", nil)
		return
	}
	if !s.requirePrivateLibrary(w, r, username) {
		return
	}
	var req cloudFolderRequest
	if err := decodeJSON(r, &req); err != nil {
		s.libraryFail(w, r, http.StatusBadRequest, "invalidJSON", err)
		return
	}
	if err := s.cloud.PickFolder(r.Context(), username, provider, req.ID, req.Name); err != nil {
		s.writeCloudErr(w, r, err)
		return
	}
	w.WriteHeader(http.StatusAccepted)
}

func (s *Server) handleLibraryCloudDisconnect(w http.ResponseWriter, r *http.Request) {
	provider, ok := s.requireCloudProvider(w, r)
	if !ok {
		return
	}
	if !s.requireOriginUnlessSubsonic(w, r) {
		return
	}
	username, _, ok := s.libraryUser(w, r)
	if !ok {
		return
	}
	if err := s.cloud.Disconnect(r.Context(), username, provider); err != nil {
		s.writeCloudErr(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// allowCloudStartNavigation rejects a cross-site top-level GET. Start writes
// OAuth state, and SameSite=Lax still sends libraryToken on that navigation.
// A missing Sec-Fetch-Site stays allowed so the /library connect link and
// non-browser clients keep working.
func (s *Server) allowCloudStartNavigation(w http.ResponseWriter, r *http.Request) bool {
	if strings.EqualFold(r.Header.Get("Sec-Fetch-Site"), "cross-site") {
		s.libraryFail(w, r, http.StatusForbidden, "forbidden", nil)
		return false
	}
	if origin := r.Header.Get("Origin"); origin != "" && !originAllowed(origin, s.allowOrigins) {
		s.libraryFail(w, r, http.StatusForbidden, "forbidden", nil)
		return false
	}
	return true
}

func (s *Server) rejectIfCloudDisabled(w http.ResponseWriter, r *http.Request) bool {
	if s.cloud != nil {
		return false
	}
	s.libraryFail(w, r, http.StatusNotImplemented, "cloudDisabled", nil)
	return true
}

func (s *Server) requireCloudProvider(w http.ResponseWriter, r *http.Request) (string, bool) {
	if s.rejectIfCloudDisabled(w, r) {
		return "", false
	}
	provider := r.PathValue("provider")
	if !cloud.Known(provider) {
		s.libraryFail(w, r, http.StatusNotFound, "notFound", nil)
		return "", false
	}
	if !s.cloud.EnabledProvider(provider) {
		s.libraryFail(w, r, http.StatusNotImplemented, "cloudDisabled", nil)
		return "", false
	}
	return provider, true
}

func (s *Server) requirePrivateLibrary(w http.ResponseWriter, r *http.Request, username string) bool {
	info, err := os.Lstat(filepath.Join(s.cfg.MusicUploadRoot, "private", username))
	if err != nil {
		if os.IsNotExist(err) {
			s.libraryFail(w, r, http.StatusServiceUnavailable, "privateLibraryNotProvisioned", err)
			return false
		}
		s.libraryFail(w, r, http.StatusInternalServerError, "misconfigured", err)
		return false
	}
	if info.Mode()&os.ModeSymlink != 0 || !info.IsDir() {
		s.libraryFail(w, r, http.StatusInternalServerError, "misconfigured", nil)
		return false
	}
	return true
}

func (s *Server) writeCloudErr(w http.ResponseWriter, r *http.Request, err error) {
	switch {
	case cloud.IsNotFolder(err):
		s.libraryFail(w, r, http.StatusBadRequest, "invalidCloudFolder", err)
	case cloud.IsNotConnected(err):
		s.libraryFail(w, r, http.StatusConflict, "cloudNotConnected", err)
	case cloud.IsInvalidGrant(err):
		s.libraryFail(w, r, http.StatusConflict, "reconnectRequired", err)
	case errors.Is(err, cloud.ErrState):
		s.libraryFail(w, r, http.StatusBadRequest, "invalidOAuthState", err)
	case cloud.IsStateLimited(err):
		s.libraryFail(w, r, http.StatusTooManyRequests, "rateLimited", err)
	default:
		s.libraryFail(w, r, http.StatusInternalServerError, "internal", err)
	}
}
