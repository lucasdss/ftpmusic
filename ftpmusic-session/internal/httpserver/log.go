package httpserver

import (
	"log/slog"
	"net/http"
	"strings"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
)

// fail logs a failed request and writes the public plain-text body.
// err may be nil. Query strings, cookies, and join codes are not logged.
func (s *Server) fail(w http.ResponseWriter, r *http.Request, status int, public string, err error) {
	s.logMsg(r, "http", status, err)
	http.Error(w, public, status)
}

// logHTTP records a failure that already wrote its own response body.
func (s *Server) logHTTP(r *http.Request, status int, err error) {
	s.logMsg(r, "http", status, err)
}

func (s *Server) logMsg(r *http.Request, msg string, status int, err error) {
	if s == nil || s.log == nil || r == nil {
		return
	}
	level := slog.LevelWarn
	if status >= 500 {
		level = slog.LevelError
	}
	attrs := []any{
		"method", r.Method,
		"pattern", r.Pattern,
		"status", status,
	}
	if strings.Contains(r.Pattern, "/sessions/{id}") {
		if id := r.PathValue("id"); id != "" {
			attrs = append(attrs, "session", id)
		}
	}
	if id := proxy.ClientRequestID(r); id != "" {
		attrs = append(attrs, "req", id)
	}
	if err != nil {
		attrs = append(attrs, "err", proxy.RedactErr(err))
	}
	s.log.Log(r.Context(), level, msg, attrs...)
}
