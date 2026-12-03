package httpserver

import "net/http"

// Party pages put the join code in the path. no-referrer keeps that code
// out of Referer. HSTS is sent only on HTTPS (or X-Forwarded-Proto: https)
// and does not include subdomains or preload.
const (
	securityCSP  = "default-src 'self'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'; object-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self'; media-src 'self'; connect-src 'self'"
	securityHSTS = "max-age=15552000"
)

func setSecurityHeaders(w http.ResponseWriter, r *http.Request) {
	h := w.Header()
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Referrer-Policy", "no-referrer")
	h.Set("X-Frame-Options", "DENY")
	h.Set("Content-Security-Policy", securityCSP)
	h.Set("Permissions-Policy", "camera=(), microphone=(), geolocation=()")
	h.Set("Cross-Origin-Opener-Policy", "same-origin")
	h.Set("Cross-Origin-Resource-Policy", "same-origin")
	if requestIsHTTPS(r) {
		h.Set("Strict-Transport-Security", securityHSTS)
	}
}

// SecurityHeaders sets browser protections on every response, including /metrics.
func SecurityHeaders(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		setSecurityHeaders(w, r)
		next.ServeHTTP(w, r)
	})
}
