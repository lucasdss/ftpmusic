package httpserver

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestSecurityHeadersOnHTTP(t *testing.T) {
	h := SecurityHeaders(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	req := httptest.NewRequest(http.MethodGet, "/party/", nil)
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)

	if rec.Header().Get("Strict-Transport-Security") != "" {
		t.Fatalf("HSTS on plain HTTP: %q", rec.Header().Get("Strict-Transport-Security"))
	}
	assertSecurityHeaders(t, rec.Header(), false)
}

func TestSecurityHeadersOnForwardedHTTPS(t *testing.T) {
	h := SecurityHeaders(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	req := httptest.NewRequest(http.MethodGet, "/party/", nil)
	req.Header.Set("X-Forwarded-Proto", "https")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)

	hsts := rec.Header().Get("Strict-Transport-Security")
	if hsts != securityHSTS {
		t.Fatalf("HSTS=%q", hsts)
	}
	if strings.Contains(hsts, "includeSubDomains") || strings.Contains(hsts, "preload") {
		t.Fatalf("HSTS must not pin subdomains or preload: %q", hsts)
	}
	assertSecurityHeaders(t, rec.Header(), true)
}

func TestPartyIndexIsNoStore(t *testing.T) {
	srv := testServer(t)
	res, err := http.Get(srv.URL + "/party/")
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		t.Fatalf("status=%d", res.StatusCode)
	}
	if cc := res.Header.Get("Cache-Control"); cc != "no-store" {
		t.Fatalf("Cache-Control=%q", cc)
	}
	if res.Header.Get("X-Content-Type-Options") != "nosniff" {
		t.Fatal("missing nosniff on /party/")
	}
	if res.Header.Get("Strict-Transport-Security") != "" {
		t.Fatal("test server is HTTP and must not send HSTS")
	}
}

func TestMediaPathsAllowCrossOriginResourcePolicy(t *testing.T) {
	h := SecurityHeaders(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	for _, path := range []string{
		"/rest/stream",
		"/rest/stream.view",
		"/rest/download",
		"/rest/getCoverArt",
		"/rest/ext/party/sessions/abc/library/stream/track1",
		"/rest/ext/party/sessions/abc/library/cover/cover1",
	} {
		req := httptest.NewRequest(http.MethodGet, path, nil)
		req.Header.Set("X-Forwarded-Proto", "https")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if got := rec.Header().Get("Cross-Origin-Resource-Policy"); got != "cross-origin" {
			t.Fatalf("%s CORP=%q want cross-origin", path, got)
		}
		if csp := rec.Header().Get("Content-Security-Policy"); csp != "" {
			t.Fatalf("%s must not send page CSP: %q", path, csp)
		}
		if coop := rec.Header().Get("Cross-Origin-Opener-Policy"); coop != "" {
			t.Fatalf("%s must not send COOP: %q", path, coop)
		}
		if rec.Header().Get("X-Content-Type-Options") != "nosniff" {
			t.Fatalf("%s missing nosniff", path)
		}
		if rec.Header().Get("Strict-Transport-Security") != securityHSTS {
			t.Fatalf("%s missing HSTS", path)
		}
	}
}

func TestNonMediaPathsKeepSameOriginCORP(t *testing.T) {
	h := SecurityHeaders(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	for _, path := range []string{
		"/rest/ext/party/sessions/abc",
		"/party/",
		"/library",
		"/library/",
		"/party/getcoverart", // join-code lookalike must keep document headers
		"/party/rest/stream",
		"/GetCoverArt",
	} {
		req := httptest.NewRequest(http.MethodGet, path, nil)
		req.Header.Set("X-Forwarded-Proto", "https")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if got := rec.Header().Get("Cross-Origin-Resource-Policy"); got != "same-origin" {
			t.Fatalf("%s CORP=%q want same-origin", path, got)
		}
		assertSecurityHeaders(t, rec.Header(), true)
	}
}

func assertSecurityHeaders(t *testing.T, h http.Header, https bool) {
	t.Helper()
	if h.Get("X-Content-Type-Options") != "nosniff" {
		t.Fatalf("nosniff=%q", h.Get("X-Content-Type-Options"))
	}
	if h.Get("Referrer-Policy") != "no-referrer" {
		t.Fatalf("referrer=%q", h.Get("Referrer-Policy"))
	}
	if h.Get("X-Frame-Options") != "DENY" {
		t.Fatalf("xfo=%q", h.Get("X-Frame-Options"))
	}
	csp := h.Get("Content-Security-Policy")
	for _, needle := range []string{
		"default-src 'self'",
		"frame-ancestors 'none'",
		"script-src 'self'",
		"style-src 'self' 'unsafe-inline'",
		"connect-src 'self'",
	} {
		if !strings.Contains(csp, needle) {
			t.Fatalf("CSP missing %s: %q", needle, csp)
		}
	}
	if strings.Contains(csp, "unsafe-eval") || strings.Contains(csp, "*") {
		t.Fatalf("CSP too loose: %q", csp)
	}
	if !strings.Contains(h.Get("Permissions-Policy"), "camera=()") {
		t.Fatalf("permissions=%q", h.Get("Permissions-Policy"))
	}
	if h.Get("Cross-Origin-Resource-Policy") != "same-origin" {
		t.Fatalf("CORP=%q", h.Get("Cross-Origin-Resource-Policy"))
	}
	if https && h.Get("Strict-Transport-Security") == "" {
		t.Fatal("missing HSTS")
	}
}
