package metrics

import (
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestClassifyHandler(t *testing.T) {
	cases := map[string]string{
		"/healthz":                            "healthz",
		"/metrics":                            "metrics",
		"/rest/ext/party/health":              "party_health",
		"/rest/ext/party/sessions/abc/events": "party_events",
		"/rest/ext/party/sessions/abc/library/search": "party_library",
		"/rest/ext/party/sessions":                    "party_mutate",
		"/rest/getAlbumList2.view":                    "pass_through",
		"/party/ABCD":                                 "spa",
	}
	for path, want := range cases {
		if got := ClassifyHandler(path); got != want {
			t.Fatalf("ClassifyHandler(%q)=%q want %q", path, got, want)
		}
	}
}

func TestNormalizeMethod(t *testing.T) {
	if got := normalizeMethod("get"); got != http.MethodGet {
		t.Fatalf("get → %q", got)
	}
	if got := normalizeMethod("PROPFIND"); got != "OTHER" {
		t.Fatalf("propfind → %q", got)
	}
}

func TestMetricsHandlerExposesSeries(t *testing.T) {
	IncGzip("applied")
	IncSessionCreated()
	AddSSESubscriber("host", 1)
	ObserveHTTP("healthz", "GET", 200, 0)
	ObserveHTTP("healthz", "TRACE", 200, 0)

	req := httptest.NewRequest(http.MethodGet, "/metrics", nil)
	rec := httptest.NewRecorder()
	Handler().ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("status=%d", rec.Code)
	}
	body, _ := io.ReadAll(rec.Body)
	text := string(body)
	for _, needle := range []string{
		"ftpmusic_session_gzip_responses_total",
		"ftpmusic_session_http_requests_total",
		"ftpmusic_session_party_sessions_active",
		"ftpmusic_session_sse_subscribers",
	} {
		if !strings.Contains(text, needle) {
			t.Fatalf("missing %s in exposition:\n%s", needle, text)
		}
	}
}
