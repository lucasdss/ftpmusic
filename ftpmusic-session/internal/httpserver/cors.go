package httpserver

import (
	"net/http"
	"net/url"
	"strings"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
)

// requireAllowlistedOrigin rejects missing or non-allowlisted Origin (browser cookie-setting flows).
func (s *Server) requireAllowlistedOrigin(w http.ResponseWriter, r *http.Request) bool {
	if originAllowed(r.Header.Get("Origin"), s.allowOrigins) {
		return true
	}
	s.fail(w, r, http.StatusForbidden, "forbidden origin", nil)
	return false
}

// requireOriginOrSubsonic allows empty Origin when Subsonic creds are present (Android create).
func (s *Server) requireOriginOrSubsonic(w http.ResponseWriter, r *http.Request) bool {
	origin := r.Header.Get("Origin")
	if origin == "" {
		creds := auth.ExtractSubsonicCreds(r)
		if creds.User != "" && (creds.Token != "" || creds.Password != "") {
			return true
		}
		s.fail(w, r, http.StatusForbidden, "forbidden origin", nil)
		return false
	}
	return s.requireAllowlistedOrigin(w, r)
}

// requireBrowserOrigin rejects a present but non-allowlisted Origin; missing Origin is OK (native).
func (s *Server) requireBrowserOrigin(w http.ResponseWriter, r *http.Request) bool {
	origin := r.Header.Get("Origin")
	if origin == "" {
		return true
	}
	if originAllowed(origin, s.allowOrigins) {
		return true
	}
	s.fail(w, r, http.StatusForbidden, "forbidden origin", nil)
	return false
}

// requireOriginUnlessSubsonic requires allowlisted Origin when the client is not using Subsonic query auth.
func (s *Server) requireOriginUnlessSubsonic(w http.ResponseWriter, r *http.Request) bool {
	creds := auth.ExtractSubsonicCreds(r)
	if creds.User != "" && (creds.Token != "" || creds.Password != "") {
		return true
	}
	return s.requireAllowlistedOrigin(w, r)
}

// ParseCORSOrigins builds an allowlist from PUBLIC_BASE_URL plus comma-separated extras.
func ParseCORSOrigins(publicBaseURL, extraCSV string) []string {
	seen := map[string]struct{}{}
	var out []string
	add := func(raw string) {
		o := normalizeOrigin(raw)
		if o == "" {
			return
		}
		if _, ok := seen[o]; ok {
			return
		}
		seen[o] = struct{}{}
		out = append(out, o)
	}
	add(publicBaseURL)
	for _, part := range strings.Split(extraCSV, ",") {
		add(strings.TrimSpace(part))
	}
	return out
}

func normalizeOrigin(raw string) string {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return ""
	}
	u, err := url.Parse(raw)
	if err != nil || u.Scheme == "" || u.Host == "" {
		// Allow bare "https://host:port" already-origin forms only.
		if strings.HasPrefix(raw, "http://") || strings.HasPrefix(raw, "https://") {
			return strings.TrimRight(raw, "/")
		}
		return ""
	}
	return u.Scheme + "://" + u.Host
}

func originAllowed(origin string, allowlist []string) bool {
	if origin == "" {
		return false
	}
	for _, a := range allowlist {
		if origin == a {
			return true
		}
	}
	return false
}

// CORSMiddleware echoes ACAO only for allowlisted Origins (with credentials).
func CORSMiddleware(allowlist []string, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		setSecurityHeaders(w, r)
		// Always vary on Origin so caches never collapse allowlisted ACAO with
		// no-ACAO / 403 variants (spec: party-session-go-hardening).
		w.Header().Set("Vary", "Origin")
		origin := r.Header.Get("Origin")
		if originAllowed(origin, allowlist) {
			w.Header().Set("Access-Control-Allow-Origin", origin)
			w.Header().Set("Access-Control-Allow-Credentials", "true")
			w.Header().Set("Access-Control-Allow-Headers", "Authorization, Content-Type, X-Member-Token, Last-Event-ID")
			w.Header().Set("Access-Control-Allow-Methods", "GET, POST, PATCH, DELETE, OPTIONS")
		}
		if r.Method == http.MethodOptions {
			if origin != "" && !originAllowed(origin, allowlist) {
				w.WriteHeader(http.StatusForbidden)
				return
			}
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next.ServeHTTP(w, r)
	})
}
