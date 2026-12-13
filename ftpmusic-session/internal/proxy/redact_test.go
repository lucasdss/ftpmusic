package proxy

import (
	"bytes"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
)

func TestRedactErrDropsSubsonicQuery(t *testing.T) {
	inner := &url.Error{
		Op:  "Get",
		URL: "http://nd.example/rest/getUser.view?u=alice&p=s3cret&t=tok&s=salt",
		Err: errors.New("connection refused"),
	}
	wrapped := fmt.Errorf("auth: %w", inner)
	got := RedactErr(wrapped)
	text := got.Error()
	for _, secret := range []string{"s3cret", "tok", "salt", "u=alice"} {
		if strings.Contains(text, secret) {
			t.Fatalf("secret %q still in error: %s", secret, text)
		}
	}
	if !strings.Contains(text, "auth:") || !strings.Contains(text, "connection refused") {
		t.Fatalf("lost context: %s", text)
	}
	if !strings.Contains(text, "/rest/getUser.view") {
		t.Fatalf("lost path: %s", text)
	}
	var ue *url.Error
	if !errors.As(got, &ue) {
		t.Fatal("redacted error does not unwrap to *url.Error")
	}
	if !errors.Is(got, inner.Err) {
		t.Fatal("transport error no longer unwraps")
	}
}

func TestRedactErrKeepsCleanURL(t *testing.T) {
	ue := &url.Error{Op: "Get", URL: "http://nd.example/rest/ping.view", Err: errors.New("dial")}
	if RedactErr(ue) != ue {
		t.Fatal("clean URL error was copied")
	}
	got := RedactErr(&url.Error{
		Op:  "Get",
		URL: "http://user:s3cret@nd.example/rest/ping.view?p=s3cret#frag",
		Err: errors.New("dial"),
	})
	text := got.Error()
	if strings.Contains(text, "s3cret") || strings.Contains(text, "user:") {
		t.Fatalf("userinfo or query kept: %s", text)
	}
	if !strings.Contains(text, "http://nd.example/rest/ping.view") {
		t.Fatalf("path lost: %s", text)
	}
}

func TestSameErr(t *testing.T) {
	if !sameErr(nil, nil) {
		t.Fatal("nil, nil")
	}
	a := errors.New("a")
	if sameErr(a, nil) || sameErr(nil, a) || sameErr(a, errors.New("b")) {
		t.Fatal("unequal")
	}
	if !sameErr(a, a) || !sameErr(a, errors.New("a")) {
		t.Fatal("equal")
	}
}

func TestStripQueryFallback(t *testing.T) {
	got := stripQuery("http://[::1?p=s3cret")
	if strings.Contains(got, "s3cret") || strings.Contains(got, "?") {
		t.Fatalf("query kept: %q", got)
	}
	if stripQuery("http://[::1") != "http://[::1" {
		t.Fatalf("unparsed url changed: %q", stripQuery("http://[::1"))
	}
}

func TestRedactErrDoubleWrapDropsQuery(t *testing.T) {
	inner := &url.Error{
		Op:  "Get",
		URL: "http://user:s3cret@nd.example/rest/getUser.view?p=s3cret&t=tok",
		Err: &url.Error{
			Op:  "dial",
			URL: "http://nd.example/rest/ping.view?s=salt",
			Err: errors.New("connection refused"),
		},
	}
	wrapped := fmt.Errorf("create: %w", fmt.Errorf("auth: %w", inner))
	text := RedactErr(wrapped).Error()
	for _, secret := range []string{"s3cret", "tok", "salt", "user:"} {
		if strings.Contains(text, secret) {
			t.Fatalf("secret %q in %s", secret, text)
		}
	}
	if !strings.Contains(text, "create:") || !strings.Contains(text, "auth:") || !strings.Contains(text, "connection refused") {
		t.Fatalf("lost context: %s", text)
	}
	if !errors.Is(RedactErr(wrapped), inner.Err.(*url.Error).Err) {
		t.Fatal("transport error no longer unwraps")
	}
}

func TestRedactErrLeavesPlainErrors(t *testing.T) {
	err := errors.New("revision conflict")
	if RedactErr(err) != err {
		t.Fatal("plain error was copied")
	}
	if RedactErr(nil) != nil {
		t.Fatal("nil")
	}
}

func TestDoJSONErrorOmitsAuthQuery(t *testing.T) {
	gw, err := New("http://127.0.0.1:1")
	if err != nil {
		t.Fatal(err)
	}
	_, _, err = gw.DoJSON("ping", url.Values{
		"u": {"alice"},
		"p": {"s3cret"},
		"t": {"tok"},
		"s": {"salt"},
	}, nil)
	if err == nil {
		t.Fatal("expected dial error")
	}
	text := err.Error()
	for _, secret := range []string{"s3cret", "tok", "salt"} {
		if strings.Contains(text, secret) {
			t.Fatalf("DoJSON error leaked %q: %s", secret, text)
		}
	}
}

func TestProxyErrorLogOmitsQuery(t *testing.T) {
	var buf bytes.Buffer
	prev := slog.Default()
	slog.SetDefault(slog.New(slog.NewJSONHandler(&buf, nil)).With(slog.String("version", "testver")))
	t.Cleanup(func() { slog.SetDefault(prev) })

	gw, err := New("http://127.0.0.1:1")
	if err != nil {
		t.Fatal(err)
	}
	req := httptest.NewRequest(http.MethodGet, "/rest/ping.view?p=s3cret&t=tok&s=salt", nil)
	req.Header.Set(ClientRequestIDHeader, "abcdef0123456789")
	rec := httptest.NewRecorder()
	gw.ServeHTTP(rec, req)
	if rec.Code != http.StatusBadGateway {
		t.Fatalf("status=%d body=%s", rec.Code, rec.Body.String())
	}
	if strings.Contains(rec.Body.String(), "s3cret") {
		t.Fatalf("body leaked secret: %s", rec.Body.String())
	}
	line := buf.String()
	if !strings.Contains(line, `"msg":"upstream"`) || !strings.Contains(line, `"version":"testver"`) || !strings.Contains(line, `"req":"abcdef0123456789"`) {
		t.Fatalf("log=%s", line)
	}
	if !strings.Contains(line, "/rest/ping.view") {
		t.Fatalf("log missing path: %s", line)
	}
	for _, secret := range []string{"s3cret", "tok", "salt"} {
		if strings.Contains(line, secret) {
			t.Fatalf("log leaked %q: %s", secret, line)
		}
	}
}
