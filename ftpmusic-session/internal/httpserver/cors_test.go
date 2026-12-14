package httpserver

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestOriginAllowedHelper(t *testing.T) {
	allow := ParseCORSOrigins("http://example.test", "")
	if !originAllowed("http://example.test", allow) {
		t.Fatal("expected allowlisted")
	}
	if originAllowed("https://evil.example", allow) {
		t.Fatal("evil must not pass")
	}
	if originAllowed("", allow) {
		t.Fatal("empty origin must not pass")
	}
}

func TestParseCORSOriginsIncludesPublicBase(t *testing.T) {
	got := ParseCORSOrigins("http://127.0.0.1:8080/party/x", "https://jam.example.com, http://127.0.0.1:8080")
	if len(got) != 2 {
		t.Fatalf("got=%v", got)
	}
	if got[0] != "http://127.0.0.1:8080" {
		t.Fatalf("first=%q", got[0])
	}
	if got[1] != "https://jam.example.com" {
		t.Fatalf("second=%q", got[1])
	}
}

func varyHasOrigin(h http.Header) bool {
	for _, v := range h.Values("Vary") {
		for _, part := range strings.Split(v, ",") {
			if strings.EqualFold(strings.TrimSpace(part), "Origin") {
				return true
			}
		}
	}
	return false
}

func TestCORSMiddlewareAllowlist(t *testing.T) {
	allow := ParseCORSOrigins("http://127.0.0.1:8080", "https://jam.example.com")
	h := CORSMiddleware(allow, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))

	req := httptest.NewRequest(http.MethodGet, "/rest/ext/party/health", nil)
	req.Header.Set("Origin", "https://evil.example")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Header().Get("Access-Control-Allow-Origin") != "" {
		t.Fatalf("should not echo evil origin: %q", rec.Header().Get("Access-Control-Allow-Origin"))
	}
	if !varyHasOrigin(rec.Header()) {
		t.Fatalf("evil GET missing Vary Origin: %v", rec.Header().Values("Vary"))
	}

	req2 := httptest.NewRequest(http.MethodOptions, "/rest/ext/party/health", nil)
	req2.Header.Set("Origin", "https://jam.example.com")
	rec2 := httptest.NewRecorder()
	h.ServeHTTP(rec2, req2)
	if rec2.Code != http.StatusNoContent {
		t.Fatalf("code=%d", rec2.Code)
	}
	if rec2.Header().Get("Access-Control-Allow-Origin") != "https://jam.example.com" {
		t.Fatalf("ACAO=%q", rec2.Header().Get("Access-Control-Allow-Origin"))
	}
	if rec2.Header().Get("Access-Control-Allow-Credentials") != "true" {
		t.Fatal("missing credentials")
	}
	if !varyHasOrigin(rec2.Header()) {
		t.Fatalf("allowlisted OPTIONS missing Vary Origin: %v", rec2.Header().Values("Vary"))
	}

	req3 := httptest.NewRequest(http.MethodOptions, "/rest/ext/party/health", nil)
	req3.Header.Set("Origin", "https://evil.example")
	rec3 := httptest.NewRecorder()
	h.ServeHTTP(rec3, req3)
	if rec3.Code != http.StatusForbidden {
		t.Fatalf("preflight code=%d", rec3.Code)
	}
	if !varyHasOrigin(rec3.Header()) {
		t.Fatalf("evil OPTIONS missing Vary Origin: %v", rec3.Header().Values("Vary"))
	}
}

func TestCORSMiddlewareVaryOriginAlways(t *testing.T) {
	allow := ParseCORSOrigins("http://127.0.0.1:8080", "https://jam.example.com")
	h := CORSMiddleware(allow, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))

	req := httptest.NewRequest(http.MethodGet, "/rest/ext/party/health", nil)
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if !varyHasOrigin(rec.Header()) {
		t.Fatalf("no-Origin GET missing Vary Origin: %v", rec.Header().Values("Vary"))
	}
	if rec.Header().Get("Access-Control-Allow-Origin") != "" {
		t.Fatalf("unexpected ACAO without Origin: %q", rec.Header().Get("Access-Control-Allow-Origin"))
	}
}

func TestCORSMiddlewareVaryOriginWithGzipJSON(t *testing.T) {
	allow := ParseCORSOrigins("http://127.0.0.1:8080", "https://jam.example.com")
	inner := GzipJSON(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))
	h := CORSMiddleware(allow, inner)

	req := httptest.NewRequest(http.MethodGet, "/rest/ext/party/health", nil)
	req.Header.Set("Origin", "https://jam.example.com")
	req.Header.Set("Accept-Encoding", "gzip")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)

	vary := strings.Join(rec.Header().Values("Vary"), ", ")
	if !strings.Contains(vary, "Origin") {
		t.Fatalf("Vary missing Origin: %q", vary)
	}
	if !strings.Contains(vary, "Accept-Encoding") {
		t.Fatalf("Vary missing Accept-Encoding: %q", vary)
	}
	if rec.Header().Get("Access-Control-Allow-Origin") != "https://jam.example.com" {
		t.Fatalf("ACAO=%q", rec.Header().Get("Access-Control-Allow-Origin"))
	}
}
