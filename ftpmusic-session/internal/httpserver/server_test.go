package httpserver

import (
	"context"
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/config"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/kv"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/model"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/party"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/sse"
)

func TestHealthEndpoints(t *testing.T) {
	srv := testServer(t)
	res, err := http.Get(srv.URL + "/healthz")
	if err != nil {
		t.Fatal(err)
	}
	if res.StatusCode != 200 {
		t.Fatalf("healthz %d", res.StatusCode)
	}
	_ = res.Body.Close()
	res, err = http.Get(srv.URL + "/rest/ext/party/health")
	if err != nil {
		t.Fatal(err)
	}
	if res.StatusCode != 200 {
		t.Fatalf("party health %d", res.StatusCode)
	}
	var body model.HealthResponse
	if err := json.NewDecoder(res.Body).Decode(&body); err != nil {
		t.Fatal(err)
	}
	_ = res.Body.Close()
	if !body.OK || body.Version != "1" || body.Push != "sse" {
		t.Fatalf("%+v", body)
	}
}

func TestJoinQueueAndSnapshotWithoutNDValidateOnJoin(t *testing.T) {
	srv, store, svc := testServerParts(t)
	ctx := context.Background()
	now := time.Now().UTC()
	doc := model.SessionDocument{
		ID: "sess1", JoinCode: "deadbeef01", HostUser: "host", Revision: 1,
		Permissions: model.Permissions{GuestsCanControlPlayback: true, GuestsCanReorder: true, GuestsCanSkip: true},
		Members:     []model.Member{{MemberID: "host1", Username: "host", DisplayName: "Host", Role: model.RoleHost, JoinedAt: now}},
		Transport:   model.Transport{State: model.TransportStopped, UpdatedAt: now},
		CreatedAt:   now, ExpiresAt: now.Add(time.Hour), LastActivityAt: now,
	}
	if err := store.PutSession(ctx, doc, "", model.HostCreds{User: "host", Password: "x", Client: "test", Version: "1.16.1"}); err != nil {
		t.Fatal(err)
	}
	hostTok, _ := auth.NewMemberToken()
	_ = store.PutMember(ctx, kv.MemberRecord{
		SessionID: "sess1", MemberID: "host1", Username: "host", Role: model.RoleHost, TokenHash: auth.HashToken(hostTok),
	})

	// Resolve
	res, err := http.Get(srv.URL + "/rest/ext/party/resolve?code=deadbeef01")
	if err != nil {
		t.Fatal(err)
	}
	if res.StatusCode != 200 {
		t.Fatalf("resolve %d", res.StatusCode)
	}
	_ = res.Body.Close()

	// Join guest
	joinBody := `{"joinCode":"deadbeef01","displayName":"Ada"}`
	req, _ := http.NewRequest(http.MethodPost, srv.URL+"/rest/ext/party/sessions/sess1/join", strings.NewReader(joinBody))
	req.Header.Set("Content-Type", "application/json")
	res, err = http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		b, _ := io.ReadAll(res.Body)
		t.Fatalf("join %d %s", res.StatusCode, b)
	}
	var joinResp model.JoinResponse
	if err := json.NewDecoder(res.Body).Decode(&joinResp); err != nil {
		t.Fatal(err)
	}
	if joinResp.MemberToken == "" || joinResp.Session.Revision < 2 {
		t.Fatalf("%+v", joinResp)
	}

	// Snapshot with member token
	req, _ = http.NewRequest(http.MethodGet, srv.URL+"/rest/ext/party/sessions/sess1", nil)
	req.Header.Set("Authorization", "Bearer "+joinResp.MemberToken)
	res, err = http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		t.Fatalf("snapshot %d", res.StatusCode)
	}

	_ = svc // keep wired
}

func testServer(t *testing.T) *httptest.Server {
	s, _, _ := testServerParts(t)
	return s
}

func testServerParts(t *testing.T) (*httptest.Server, *kv.Store, *party.Service) {
	t.Helper()
	dir := t.TempDir()
	store, err := kv.Open(filepath.Join(dir, "s.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = store.Close() })
	gw, err := proxy.New("http://127.0.0.1:9") // intentionally unreachable for health
	if err != nil {
		t.Fatal(err)
	}
	hub := sse.NewHub()
	validator := auth.NewValidator(gw, time.Minute)
	svc := party.NewService(store, hub, gw, validator, 4*time.Hour, 45*time.Second, "http://example.test", 30)
	cfg := config.Config{
		StaticDir:    filepath.Join(dir, "static"),
		SSEHeartbeat: time.Second,
	}
	api := New(cfg, gw, svc, hub, slog.Default())
	srv := httptest.NewServer(api.Handler())
	t.Cleanup(srv.Close)
	return srv, store, svc
}
