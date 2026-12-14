package httpserver

import (
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/config"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/kv"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/party"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/sse"
)

func TestLibraryIndexFallbackAndNoStore(t *testing.T) {
	srv := testServer(t)
	res, err := http.Get(srv.URL + "/library")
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
	body, _ := io.ReadAll(res.Body)
	if !strings.Contains(string(body), "Library SPA not built") {
		t.Fatalf("body=%s", body)
	}
	res2, err := http.Get(srv.URL + "/library/")
	if err != nil {
		t.Fatal(err)
	}
	defer res2.Body.Close()
	if res2.StatusCode != http.StatusOK {
		t.Fatalf("slash status=%d", res2.StatusCode)
	}
	if res.Header.Get("Content-Security-Policy") == "" {
		t.Fatal("missing document CSP")
	}
	if res.Header.Get("Cross-Origin-Resource-Policy") != "same-origin" {
		t.Fatalf("CORP=%q", res.Header.Get("Cross-Origin-Resource-Policy"))
	}
}

func TestLibraryServesIndexAndJailsAssets(t *testing.T) {
	dir := t.TempDir()
	if err := os.MkdirAll(filepath.Join(dir, "assets"), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "index.html"), []byte("<!doctype html><title>lib</title>"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "assets", "ok.js"), []byte("ok"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "secret.txt"), []byte("nope"), 0o644); err != nil {
		t.Fatal(err)
	}

	api := libraryStaticServer(t, dir)
	res, err := http.Get(api.URL + "/library/")
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	body, _ := io.ReadAll(res.Body)
	if !strings.Contains(string(body), "<title>lib</title>") {
		t.Fatalf("index=%s", body)
	}

	ok, err := http.Get(api.URL + "/library/assets/ok.js")
	if err != nil {
		t.Fatal(err)
	}
	defer ok.Body.Close()
	if ok.StatusCode != http.StatusOK {
		t.Fatalf("asset status=%d", ok.StatusCode)
	}

	// ServeMux cleans .. before routing. Hit the asset handler with a raw path.
	h := New(config.Config{LibraryStaticDir: dir}, nil, nil, nil, slog.Default())
	req := httptest.NewRequest(http.MethodGet, "/library/assets/ok.js", nil)
	req.URL.Path = "/library/assets/../secret.txt"
	rec := httptest.NewRecorder()
	h.handleLibraryAssets(rec, req)
	if rec.Code != http.StatusNotFound {
		t.Fatalf("escape status=%d body=%s", rec.Code, rec.Body.String())
	}
	if strings.Contains(rec.Body.String(), "nope") {
		t.Fatal("escaped jail")
	}

	empty := httptest.NewRecorder()
	h.handleLibraryAssets(empty, httptest.NewRequest(http.MethodGet, "/library/assets/", nil))
	if empty.Code != http.StatusNotFound {
		t.Fatalf("empty assets status=%d", empty.Code)
	}
}

func libraryStaticServer(t *testing.T, static string) *httptest.Server {
	t.Helper()
	dir := t.TempDir()
	store, err := kv.Open(filepath.Join(dir, "s.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = store.Close() })
	gw, err := proxy.New("http://127.0.0.1:9")
	if err != nil {
		t.Fatal(err)
	}
	hub := sse.NewHub()
	validator := auth.NewValidator(gw, time.Minute)
	svc := party.NewService(store, hub, gw, validator, 4*time.Hour, 45*time.Second, "http://example.test", 30)
	cfg := config.Config{
		StaticDir:        filepath.Join(dir, "party"),
		LibraryStaticDir: static,
		SSEHeartbeat:     time.Second,
	}
	api := New(cfg, gw, svc, hub, slog.Default())
	srv := httptest.NewServer(api.Handler())
	t.Cleanup(srv.Close)
	return srv
}
