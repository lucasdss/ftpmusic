package httpserver

import (
	"bytes"
	"errors"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestFailLogsSessionAndHidesQuery(t *testing.T) {
	var buf bytes.Buffer
	s := &Server{log: slog.New(slog.NewJSONHandler(&buf, nil)).With(slog.String("version", "testver"))}
	req := httptest.NewRequest(http.MethodPost, "/rest/ext/party/sessions/sess-1/transport?p=s3cret&t=tok", nil)
	req.Header.Set("X-Request-Id", "abcdef0123456789")
	req.SetPathValue("id", "sess-1")
	req.Pattern = "POST /rest/ext/party/sessions/{id}/transport"
	rec := httptest.NewRecorder()

	s.fail(rec, req, http.StatusBadRequest, "bad request", errors.New("revision conflict"))

	if rec.Code != http.StatusBadRequest || !strings.Contains(rec.Body.String(), "bad request") {
		t.Fatalf("status=%d body=%q", rec.Code, rec.Body.String())
	}
	line := buf.String()
	for _, want := range []string{`"version":"testver"`, `"msg":"http"`, "sess-1", "revision conflict", "/sessions/{id}/transport", `"req":"abcdef0123456789"`} {
		if !strings.Contains(line, want) {
			t.Fatalf("log missing %q: %s", want, line)
		}
	}
	for _, secret := range []string{"s3cret", "tok"} {
		if strings.Contains(line, secret) {
			t.Fatalf("log leaked %q: %s", secret, line)
		}
	}
	if !strings.Contains(line, `"level":"WARN"`) {
		t.Fatalf("level: %s", line)
	}
}

func TestFailDropsUnsafeRequestID(t *testing.T) {
	var buf bytes.Buffer
	s := &Server{log: slog.New(slog.NewJSONHandler(&buf, nil))}
	req := httptest.NewRequest(http.MethodPost, "/rest/ext/party/sessions/sess-1/transport", nil)
	req.Header.Set("X-Request-Id", "p=s3cret")
	req.SetPathValue("id", "sess-1")
	req.Pattern = "POST /rest/ext/party/sessions/{id}/transport"
	rec := httptest.NewRecorder()
	s.fail(rec, req, http.StatusBadRequest, "bad request", nil)
	if strings.Contains(buf.String(), "s3cret") || strings.Contains(buf.String(), `"req"`) {
		t.Fatalf("unsafe request id logged: %s", buf.String())
	}
}

func TestFailServerErrorLevel(t *testing.T) {
	var buf bytes.Buffer
	s := &Server{log: slog.New(slog.NewJSONHandler(&buf, nil))}
	req := httptest.NewRequest(http.MethodGet, "/rest/ext/party/history/h1", nil)
	req.SetPathValue("id", "h1")
	req.Pattern = "GET /rest/ext/party/history/{id}"
	rec := httptest.NewRecorder()

	s.fail(rec, req, http.StatusInternalServerError, "not found", errors.New("boom"))

	line := buf.String()
	if !strings.Contains(line, `"level":"ERROR"`) {
		t.Fatalf("level: %s", line)
	}
	if strings.Contains(line, `"session"`) {
		t.Fatalf("history id logged as session: %s", line)
	}
}

func TestLogHTTPConflictDoesNotWriteBody(t *testing.T) {
	var buf bytes.Buffer
	s := &Server{log: slog.New(slog.NewJSONHandler(&buf, nil))}
	req := httptest.NewRequest(http.MethodPost, "/rest/ext/party/sessions/sess-9/transport", nil)
	req.SetPathValue("id", "sess-9")
	req.Pattern = "POST /rest/ext/party/sessions/{id}/transport"
	s.logHTTP(req, http.StatusConflict, errors.New("revision conflict"))
	if !strings.Contains(buf.String(), `"status":409`) || !strings.Contains(buf.String(), "sess-9") {
		t.Fatalf("log=%s", buf.String())
	}
}

func TestLogMsgNilLogger(t *testing.T) {
	s := &Server{}
	req := httptest.NewRequest(http.MethodGet, "/healthz", nil)
	rec := httptest.NewRecorder()
	s.fail(rec, req, http.StatusBadRequest, "bad request", nil)
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("status=%d", rec.Code)
	}
}
