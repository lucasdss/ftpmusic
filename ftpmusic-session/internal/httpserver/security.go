package httpserver

import (
	"net/http"
	"strings"
)

// Party pages put the join code in the path. no-referrer keeps that code
// out of Referer. HSTS is sent only on HTTPS (or X-Forwarded-Proto: https)
// and does not include subdomains or preload.
const (
	securityCSP  = "default-src 'self'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'; object-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self'; media-src 'self'; connect-src 'self'"
	securityHSTS = "max-age=15552000"
)

// isMediaPath is true for Subsonic/party binary media that Cast / browsers
// load cross-origin. Page CSP + CORP:same-origin on these responses make Nest
// Hub Default Media Receiver stay in LOADING after a successful 206 (HITL
// 2026-12-05: Hallway party + non-party).
//
// Match is prefix/segment based — never a bare substring — so a party SPA join
// code like /party/getcoverart keeps document CORP/CSP/COOP.
func isMediaPath(path string) bool {
	p := strings.ToLower(path)
	if !strings.HasPrefix(p, "/rest/") {
		return false
	}
	rest := strings.TrimPrefix(p, "/rest/")
	method, _, _ := strings.Cut(rest, "/")
	method = strings.TrimSuffix(method, ".view")
	switch method {
	case "stream", "download", "getcoverart":
		return true
	}
	if strings.HasPrefix(method, "hls") {
		return true
	}
	// Party library media: /rest/ext/party/sessions/{id}/library/stream|cover/...
	if strings.Contains(p, "/library/stream/") || strings.Contains(p, "/library/cover/") {
		return true
	}
	return false
}

func setSecurityHeaders(w http.ResponseWriter, r *http.Request) {
	h := w.Header()
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Referrer-Policy", "no-referrer")
	if requestIsHTTPS(r) {
		h.Set("Strict-Transport-Security", securityHSTS)
	}

	if isMediaPath(r.URL.Path) {
		// Cast DMR fetches music.xdsa.net cross-origin (no-cors media).
		// CORP:same-origin + page CSP block use after download; allow cross-origin.
		h.Set("Cross-Origin-Resource-Policy", "cross-origin")
		h.Del("Content-Security-Policy")
		h.Del("Cross-Origin-Opener-Policy")
		h.Del("X-Frame-Options")
		h.Del("Permissions-Policy")
		return
	}

	h.Set("X-Frame-Options", "DENY")
	h.Set("Content-Security-Policy", securityCSP)
	h.Set("Permissions-Policy", "camera=(), microphone=(), geolocation=()")
	h.Set("Cross-Origin-Opener-Policy", "same-origin")
	h.Set("Cross-Origin-Resource-Policy", "same-origin")
}

// SecurityHeaders sets browser protections on every response, including /metrics.
func SecurityHeaders(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		setSecurityHeaders(w, r)
		next.ServeHTTP(w, r)
	})
}
