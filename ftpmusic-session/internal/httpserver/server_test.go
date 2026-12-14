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
	if !body.OK || body.Version != "1" || body.ProtocolVersion != 2 || body.Push != "sse" {
		t.Fatalf("%+v", body)
	}
	if body.Build == "" {
		t.Fatal("expected build stamp")
	}
	wantCaps := map[string]bool{model.CapParty: true, model.CapPartyListenAlong: true}
	if len(body.Capabilities) != 2 {
		t.Fatalf("capabilities without upload root: %+v", body.Capabilities)
	}
	for _, c := range body.Capabilities {
		if !wantCaps[c] {
			t.Fatalf("unexpected cap %q in %+v", c, body.Capabilities)
		}
	}
}

func TestPartyHealthAdvertisesLibraryWhenUploadConfigured(t *testing.T) {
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
	svc := party.NewService(store, hub, gw, auth.NewValidator(gw, time.Minute), 4*time.Hour, 45*time.Second, "http://example.test", 30)
	cfg := config.Config{
		StaticDir:       filepath.Join(dir, "static"),
		SSEHeartbeat:    time.Second,
		PublicBaseURL:   "http://example.test",
		MusicUploadRoot: filepath.Join(dir, "music"),
	}
	api := New(cfg, gw, svc, hub, slog.Default())
	srv := httptest.NewServer(api.Handler())
	t.Cleanup(srv.Close)

	res, err := http.Get(srv.URL + "/rest/ext/party/health")
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	var body model.HealthResponse
	if err := json.NewDecoder(res.Body).Decode(&body); err != nil {
		t.Fatal(err)
	}
	got := map[string]bool{}
	for _, c := range body.Capabilities {
		got[c] = true
	}
	for _, need := range []string{model.CapParty, model.CapPartyListenAlong, model.CapLibraryUpload, model.CapLibraryPair} {
		if !got[need] {
			t.Fatalf("missing %s in %+v", need, body.Capabilities)
		}
	}
}

func TestMetricsEndpoint(t *testing.T) {
	srv := testServer(t)
	// Drive a JSON route so gzip + HTTP RED series exist.
	_, _ = http.Get(srv.URL + "/healthz")
	res, err := http.Get(srv.URL + "/metrics")
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		t.Fatalf("metrics %d", res.StatusCode)
	}
	raw, err := io.ReadAll(res.Body)
	if err != nil {
		t.Fatal(err)
	}
	text := string(raw)
	for _, needle := range []string{
		"ftpmusic_session_gzip_responses_total",
		"ftpmusic_session_http_requests_total",
		"ftpmusic_session_party_sessions_active",
		"ftpmusic_session_nd_reachable",
	} {
		if !strings.Contains(text, needle) {
			t.Fatalf("missing %s in /metrics", needle)
		}
	}
	if strings.Contains(res.Header.Get("Content-Encoding"), "gzip") {
		t.Fatal("/metrics must not be gzipped")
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
	var resolved model.ResolveResponse
	if err := json.NewDecoder(res.Body).Decode(&resolved); err != nil {
		t.Fatal(err)
	}
	_ = res.Body.Close()
	if resolved.PinRequired {
		t.Fatalf("expected pinRequired false: %+v", resolved)
	}

	// Join guest
	joinBody := `{"joinCode":"deadbeef01","displayName":"Ada"}`
	req, _ := http.NewRequest(http.MethodPost, srv.URL+"/rest/ext/party/sessions/sess1/join", strings.NewReader(joinBody))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Origin", "http://example.test")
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
	if joinResp.MemberToken == "" || joinResp.MemberID == "" || joinResp.Session.Revision < 2 {
		t.Fatalf("%+v", joinResp)
	}
	if !strings.Contains(res.Header.Get("Set-Cookie"), "memberToken=") {
		t.Fatalf("missing memberToken cookie: %s", res.Header.Get("Set-Cookie"))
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

func TestResolveReportsPinRequired(t *testing.T) {
	srv, store, _ := testServerParts(t)
	ctx := context.Background()
	hash, err := auth.HashPIN("9999")
	if err != nil {
		t.Fatal(err)
	}
	now := time.Now().UTC()
	doc := model.SessionDocument{
		ID: "pin1", JoinCode: "pinjoin001", HostUser: "host", Revision: 1, PinRequired: true,
		Transport: model.Transport{State: model.TransportStopped, UpdatedAt: now},
		CreatedAt: now, ExpiresAt: now.Add(time.Hour), LastActivityAt: now,
	}
	if err := store.PutSession(ctx, doc, hash, model.HostCreds{User: "host"}); err != nil {
		t.Fatal(err)
	}
	res, err := http.Get(srv.URL + "/rest/ext/party/resolve?code=pinjoin001")
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	var body model.ResolveResponse
	if err := json.NewDecoder(res.Body).Decode(&body); err != nil {
		t.Fatal(err)
	}
	if !body.PinRequired {
		t.Fatalf("pinRequired=%v", body.PinRequired)
	}
}

func TestPlaybackNodeRequiresSubsonicAndHost(t *testing.T) {
	nd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","user":{"username":"host"}}}`))
	}))
	t.Cleanup(nd.Close)

	dir := t.TempDir()
	store, err := kv.Open(filepath.Join(dir, "s.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = store.Close() })
	gw, err := proxy.New(nd.URL)
	if err != nil {
		t.Fatal(err)
	}
	hub := sse.NewHub()
	svc := party.NewService(store, hub, gw, auth.NewValidator(gw, time.Minute), 4*time.Hour, 45*time.Second, "http://example.test", 30)
	api := New(config.Config{StaticDir: filepath.Join(dir, "static"), SSEHeartbeat: time.Second}, gw, svc, hub, slog.Default())
	srv := httptest.NewServer(api.Handler())
	t.Cleanup(srv.Close)

	ctx := context.Background()
	now := time.Now().UTC()
	doc := model.SessionDocument{
		ID: "sess1", JoinCode: "deadbeef01", HostUser: "host", Revision: 1,
		Members: []model.Member{
			{MemberID: "host1", Username: "host", DisplayName: "Host", Role: model.RoleHost, JoinedAt: now},
			{MemberID: "g1", Username: "guest:g1", DisplayName: "Guest", Role: model.RoleGuest, JoinedAt: now},
		},
		Transport: model.Transport{State: model.TransportStopped, UpdatedAt: now},
		CreatedAt: now, ExpiresAt: now.Add(time.Hour), LastActivityAt: now,
	}
	if err := store.PutSession(ctx, doc, "", model.HostCreds{User: "host"}); err != nil {
		t.Fatal(err)
	}
	hostTok, _ := auth.NewMemberToken()
	guestTok, _ := auth.NewMemberToken()
	_ = store.PutMember(ctx, kv.MemberRecord{SessionID: "sess1", MemberID: "host1", Username: "host", Role: model.RoleHost, TokenHash: auth.HashToken(hostTok)})
	_ = store.PutMember(ctx, kv.MemberRecord{SessionID: "sess1", MemberID: "g1", Username: "guest:g1", Role: model.RoleGuest, TokenHash: auth.HashToken(guestTok)})

	post := func(token, query string) *http.Response {
		t.Helper()
		req, _ := http.NewRequest(http.MethodPost, srv.URL+"/rest/ext/party/sessions/sess1/playback-node"+query, strings.NewReader(`{"deviceId":"phone-1"}`))
		req.Header.Set("Content-Type", "application/json")
		if token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
		}
		res, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		return res
	}

	res := post(hostTok, "")
	if res.StatusCode != http.StatusUnauthorized {
		t.Fatalf("no ND auth: %d", res.StatusCode)
	}
	_ = res.Body.Close()

	res = post(guestTok, "?u=host&p=secret&v=1.16.1&c=test")
	if res.StatusCode != http.StatusForbidden {
		b, _ := io.ReadAll(res.Body)
		t.Fatalf("guest: %d %s", res.StatusCode, b)
	}
	_ = res.Body.Close()

	res = post(hostTok, "?u=host&p=secret&v=1.16.1&c=test")
	if res.StatusCode != http.StatusOK {
		b, _ := io.ReadAll(res.Body)
		t.Fatalf("host: %d %s", res.StatusCode, b)
	}
	_ = res.Body.Close()
}

func TestSuggestionsListenAlongFlow(t *testing.T) {
	nd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.Contains(r.URL.Path, "getSong") {
			w.Header().Set("Content-Type", "application/json")
			_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","version":"1.16.1","song":{"id":"t1","title":"Song","artist":"Art","album":"A","coverArt":"c1","duration":120}}}`))
			return
		}
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","version":"1.16.1"}}`))
	}))
	t.Cleanup(nd.Close)

	dir := t.TempDir()
	store, err := kv.Open(filepath.Join(dir, "s.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = store.Close() })
	gw, err := proxy.New(nd.URL)
	if err != nil {
		t.Fatal(err)
	}
	hub := sse.NewHub()
	svc := party.NewService(store, hub, gw, auth.NewValidator(gw, time.Minute), 4*time.Hour, 45*time.Second, "http://example.test", 30)
	api := New(config.Config{StaticDir: filepath.Join(dir, "static"), SSEHeartbeat: time.Second}, gw, svc, hub, slog.Default())
	srv := httptest.NewServer(api.Handler())
	t.Cleanup(srv.Close)

	ctx := context.Background()
	now := time.Now().UTC()
	doc := model.SessionDocument{
		ID: "sessB", JoinCode: "deadbeef02", HostUser: "host", Revision: 1,
		ListeningMode: model.ListeningModeListenAlong,
		Permissions:   model.Permissions{GuestsCanControlPlayback: true, GuestsCanReorder: true, GuestsCanSkip: true},
		Members: []model.Member{
			{MemberID: "host1", Username: "host", DisplayName: "Host", Role: model.RoleHost, JoinedAt: now},
			{MemberID: "g1", Username: "guest", DisplayName: "Ada", Role: model.RoleGuest, JoinedAt: now},
		},
		Queue:     []model.QueueEntry{{EntryID: "e0", TrackID: "t0", Title: "Old"}},
		Transport: model.Transport{State: model.TransportPlaying, EntryID: "e0", TrackID: "t0", UpdatedAt: now},
		CreatedAt: now, ExpiresAt: now.Add(time.Hour), LastActivityAt: now,
	}
	if err := store.PutSession(ctx, doc, "", model.HostCreds{User: "host", Password: "x", Client: "test", Version: "1.16.1"}); err != nil {
		t.Fatal(err)
	}
	hostTok, _ := auth.NewMemberToken()
	guestTok, _ := auth.NewMemberToken()
	_ = store.PutMember(ctx, kv.MemberRecord{SessionID: "sessB", MemberID: "host1", Username: "host", Role: model.RoleHost, TokenHash: auth.HashToken(hostTok)})
	_ = store.PutMember(ctx, kv.MemberRecord{SessionID: "sessB", MemberID: "g1", Username: "guest", Role: model.RoleGuest, TokenHash: auth.HashToken(guestTok)})

	// Mode A suggest forbidden
	docA := doc
	docA.ID = "sessA"
	docA.JoinCode = "deadbeef0a"
	docA.ListeningMode = model.ListeningModeHostSpeaker
	_ = store.PutSession(ctx, docA, "", model.HostCreds{User: "host", Password: "x", Client: "test", Version: "1.16.1"})
	guestTokA, _ := auth.NewMemberToken()
	_ = store.PutMember(ctx, kv.MemberRecord{SessionID: "sessA", MemberID: "g1", Username: "guest", Role: model.RoleGuest, TokenHash: auth.HashToken(guestTokA)})
	reqA, _ := http.NewRequest(http.MethodPost, srv.URL+"/rest/ext/party/sessions/sessA/suggestions", strings.NewReader(`{"trackId":"t1"}`))
	reqA.Header.Set("Authorization", "Bearer "+guestTokA)
	reqA.Header.Set("Content-Type", "application/json")
	resA, err := http.DefaultClient.Do(reqA)
	if err != nil {
		t.Fatal(err)
	}
	_ = resA.Body.Close()
	if resA.StatusCode != http.StatusForbidden {
		t.Fatalf("mode A suggest: %d", resA.StatusCode)
	}

	req, _ := http.NewRequest(http.MethodPost, srv.URL+"/rest/ext/party/sessions/sessB/suggestions", strings.NewReader(`{"trackId":"t1"}`))
	req.Header.Set("Authorization", "Bearer "+guestTok)
	req.Header.Set("Content-Type", "application/json")
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusCreated {
		b, _ := io.ReadAll(res.Body)
		t.Fatalf("suggest: %d %s", res.StatusCode, b)
	}
	var sug model.Suggestion
	if err := json.NewDecoder(res.Body).Decode(&sug); err != nil {
		t.Fatal(err)
	}
	if sug.TrackID != "t1" || sug.Status != model.SuggestionPending {
		t.Fatalf("%+v", sug)
	}

	body := `{"action":"decline","expectedRevision":1}`
	req2, _ := http.NewRequest(http.MethodPost, srv.URL+"/rest/ext/party/sessions/sessB/suggestions/"+sug.ID+"/resolve", strings.NewReader(body))
	req2.Header.Set("Authorization", "Bearer "+hostTok)
	req2.Header.Set("Content-Type", "application/json")
	res2, err := http.DefaultClient.Do(req2)
	if err != nil {
		t.Fatal(err)
	}
	defer res2.Body.Close()
	if res2.StatusCode != http.StatusOK {
		b, _ := io.ReadAll(res2.Body)
		t.Fatalf("decline: %d %s", res2.StatusCode, b)
	}
}

func TestLibraryStreamListenAlongACL(t *testing.T) {
	nd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.Contains(r.URL.Path, "stream") {
			if r.Header.Get("Range") != "" {
				w.Header().Set("Content-Range", "bytes 0-3/4")
				w.Header().Set("Accept-Ranges", "bytes")
				w.Header().Set("Content-Type", "audio/mpeg")
				w.WriteHeader(http.StatusPartialContent)
				_, _ = w.Write([]byte("abcd"))
				return
			}
			w.Header().Set("Content-Type", "audio/mpeg")
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte("abcd"))
			return
		}
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","version":"1.16.1"}}`))
	}))
	t.Cleanup(nd.Close)

	dir := t.TempDir()
	store, err := kv.Open(filepath.Join(dir, "s.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = store.Close() })
	gw, err := proxy.New(nd.URL)
	if err != nil {
		t.Fatal(err)
	}
	hub := sse.NewHub()
	svc := party.NewService(store, hub, gw, auth.NewValidator(gw, time.Minute), 4*time.Hour, 45*time.Second, "http://example.test", 30)
	api := New(config.Config{StaticDir: filepath.Join(dir, "static"), SSEHeartbeat: time.Second}, gw, svc, hub, slog.Default())
	srv := httptest.NewServer(api.Handler())
	t.Cleanup(srv.Close)

	ctx := context.Background()
	now := time.Now().UTC()
	put := func(id, mode string) string {
		t.Helper()
		doc := model.SessionDocument{
			ID: id, JoinCode: id + "code12", HostUser: "host", Revision: 1,
			ListeningMode: model.ListeningMode(mode),
			Queue:         []model.QueueEntry{{EntryID: "e1", TrackID: "t1"}},
			Members:       []model.Member{{MemberID: "g1", Username: "guest", DisplayName: "G", Role: model.RoleGuest, JoinedAt: now}},
			Transport:     model.Transport{State: model.TransportPlaying, EntryID: "e1", TrackID: "t1", UpdatedAt: now},
			CreatedAt:     now, ExpiresAt: now.Add(time.Hour), LastActivityAt: now,
		}
		if err := store.PutSession(ctx, doc, "", model.HostCreds{User: "host", Password: "x", Client: "test", Version: "1.16.1"}); err != nil {
			t.Fatal(err)
		}
		tok, _ := auth.NewMemberToken()
		_ = store.PutMember(ctx, kv.MemberRecord{
			SessionID: id, MemberID: "g1", Username: "guest", Role: model.RoleGuest, TokenHash: auth.HashToken(tok),
		})
		return tok
	}

	getStream := func(sessionID, token, trackID string, withRange bool) *http.Response {
		t.Helper()
		req, _ := http.NewRequest(http.MethodGet, srv.URL+"/rest/ext/party/sessions/"+sessionID+"/library/stream/"+trackID, nil)
		req.Header.Set("Authorization", "Bearer "+token)
		if withRange {
			req.Header.Set("Range", "bytes=0-3")
		}
		res, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		return res
	}

	tokA := put("modeA", string(model.ListeningModeHostSpeaker))
	res := getStream("modeA", tokA, "t1", false)
	body, _ := io.ReadAll(res.Body)
	_ = res.Body.Close()
	if res.StatusCode != http.StatusForbidden {
		t.Fatalf("mode A stream: %d %s", res.StatusCode, body)
	}

	tokB := put("modeB", string(model.ListeningModeListenAlong))
	res = getStream("modeB", tokB, "other", false)
	body, _ = io.ReadAll(res.Body)
	_ = res.Body.Close()
	if res.StatusCode != http.StatusForbidden {
		t.Fatalf("non-queued: %d %s", res.StatusCode, body)
	}

	res = getStream("modeB", tokB, "t1", false)
	body, _ = io.ReadAll(res.Body)
	_ = res.Body.Close()
	if res.StatusCode != http.StatusOK || string(body) != "abcd" {
		t.Fatalf("mode B stream: %d %s", res.StatusCode, body)
	}

	res = getStream("modeB", tokB, "t1", true)
	body, _ = io.ReadAll(res.Body)
	_ = res.Body.Close()
	if res.StatusCode != http.StatusPartialContent {
		t.Fatalf("range: %d %s", res.StatusCode, body)
	}
}

func TestMemberCookieSecureOnForwardedHTTPS(t *testing.T) {
	srv, store, _ := testServerParts(t)
	ctx := context.Background()
	now := time.Now().UTC()
	doc := model.SessionDocument{
		ID: "sess1", JoinCode: "deadbeef01", HostUser: "host", Revision: 1,
		Members:   []model.Member{{MemberID: "host1", Username: "host", DisplayName: "Host", Role: model.RoleHost, JoinedAt: now}},
		Transport: model.Transport{State: model.TransportStopped, UpdatedAt: now},
		CreatedAt: now, ExpiresAt: now.Add(time.Hour), LastActivityAt: now,
	}
	if err := store.PutSession(ctx, doc, "", model.HostCreds{User: "host"}); err != nil {
		t.Fatal(err)
	}
	req, _ := http.NewRequest(http.MethodPost, srv.URL+"/rest/ext/party/sessions/sess1/join", strings.NewReader(`{"joinCode":"deadbeef01","displayName":"Ada"}`))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Origin", "http://example.test")
	req.Header.Set("X-Forwarded-Proto", "https")
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	cookie := res.Header.Get("Set-Cookie")
	if !strings.Contains(cookie, "Secure") {
		t.Fatalf("expected Secure cookie, got %q", cookie)
	}
}

func TestHeartbeatJSONRejectsStaleTransportUpdatedAt(t *testing.T) {
	srv, store, _ := testServerParts(t)
	ctx := context.Background()
	seekAt := time.Now().UTC().Truncate(time.Millisecond)
	const positionMs int64 = 128_885
	doc := model.SessionDocument{
		ID: "sess1", JoinCode: "deadbeef01", HostUser: "host", Revision: 4,
		Members:      []model.Member{{MemberID: "host1", Username: "host", DisplayName: "Host", Role: model.RoleHost, JoinedAt: seekAt}},
		PlaybackNode: &model.PlaybackNode{DeviceID: "phone-1", LastSeen: seekAt},
		Transport: model.Transport{
			State: model.TransportPlaying, EntryID: "e1", TrackID: "t1",
			PositionMs: positionMs, UpdatedAt: seekAt,
		},
		CreatedAt: seekAt, ExpiresAt: seekAt.Add(time.Hour), LastActivityAt: seekAt,
	}
	if err := store.PutSession(ctx, doc, "", model.HostCreds{User: "host"}); err != nil {
		t.Fatal(err)
	}
	hostTok, err := auth.NewMemberToken()
	if err != nil {
		t.Fatal(err)
	}
	if err := store.PutMember(ctx, kv.MemberRecord{
		SessionID: "sess1", MemberID: "host1", Username: "host", Role: model.RoleHost,
		TokenHash: auth.HashToken(hostTok),
	}); err != nil {
		t.Fatal(err)
	}

	// Literal wire names: marshaling HeartbeatRequest would hide a json tag typo.
	body, err := json.Marshal(struct {
		PositionMs         int64     `json:"positionMs"`
		TransportUpdatedAt time.Time `json:"transportUpdatedAt"`
	}{
		PositionMs:         1000,
		TransportUpdatedAt: seekAt.Add(-2 * time.Second),
	})
	if err != nil {
		t.Fatal(err)
	}
	req, err := http.NewRequest(http.MethodPost, srv.URL+"/rest/ext/party/sessions/sess1/playback-node/heartbeat", strings.NewReader(string(body)))
	if err != nil {
		t.Fatal(err)
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer "+hostTok)
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusNoContent {
		b, _ := io.ReadAll(res.Body)
		t.Fatalf("heartbeat %d %s", res.StatusCode, b)
	}
	got, _, err := store.GetSession(ctx, "sess1")
	if err != nil {
		t.Fatal(err)
	}
	if got.Transport.PositionMs != positionMs {
		t.Fatalf("stale transportUpdatedAt moved position to %d", got.Transport.PositionMs)
	}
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
		StaticDir:     filepath.Join(dir, "static"),
		SSEHeartbeat:  time.Second,
		PublicBaseURL: "http://example.test",
	}
	api := New(cfg, gw, svc, hub, slog.Default())
	srv := httptest.NewServer(api.Handler())
	t.Cleanup(srv.Close)
	return srv, store, svc
}
