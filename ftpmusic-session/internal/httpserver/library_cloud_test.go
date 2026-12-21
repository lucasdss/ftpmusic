package httpserver

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/cloud"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/config"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/kv"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/library"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/party"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/sse"
	"golang.org/x/oauth2"
)

func TestCloudDisabledIsCloudDisabled(t *testing.T) {
	h := newLibraryHandler(t, libraryCfg(t.TempDir(), 1<<20), libraryUpstream(t))
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusNotImplemented)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "cloudDisabled" {
		t.Fatalf("error %q", got.Error)
	}
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/callback?"+libraryUserQuery+"&state=x&code=y", nil, "", false)
	libraryWant(t, rec, http.StatusNotImplemented)
}

func TestCloudPartyTokenRejected(t *testing.T) {
	h, _ := newCloudHandler(t, true)
	req := httptest.NewRequest(http.MethodGet, "/rest/ext/library/cloud", nil)
	req.Header.Set("Origin", libraryTestOrigin)
	req.AddCookie(&http.Cookie{Name: "memberToken", Value: "not-a-subsonic-credential"})
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusUnauthorized)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "unauthorized" {
		t.Fatalf("party token %q", got.Error)
	}
}

func TestCloudListHasNoTokens(t *testing.T) {
	h, svc := newCloudHandler(t, true)
	connectCloudAlice(t, svc)
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusOK)
	var listed struct {
		Providers   []string           `json:"providers"`
		Connections []cloud.Connection `json:"connections"`
	}
	libraryDecode(t, rec, &listed)
	rows := listed.Connections
	if len(listed.Providers) != 2 || listed.Providers[0] != "google" || listed.Providers[1] != "onedrive" {
		t.Fatalf("providers %+v", listed.Providers)
	}
	if len(rows) != 1 || rows[0].Provider != "google" || rows[0].Status != "connected" {
		t.Fatalf("list %+v", rows)
	}
	var top map[string]json.RawMessage
	if err := json.Unmarshal(rec.Body.Bytes(), &top); err != nil {
		t.Fatal(err)
	}
	if len(top) != 2 || top["providers"] == nil || top["connections"] == nil {
		t.Fatalf("list keys %+v", top)
	}
	var conns []map[string]any
	if err := json.Unmarshal(top["connections"], &conns); err != nil {
		t.Fatal(err)
	}
	allowed := map[string]bool{
		"provider": true, "status": true, "folderId": true, "folderName": true,
		"imported": true, "skipped": true, "failed": true, "lastError": true, "updatedAt": true,
	}
	for _, row := range conns {
		for key := range row {
			if !allowed[key] {
				t.Fatalf("connection key %q", key)
			}
		}
	}
	body := rec.Body.String()
	for _, leak := range []string{"refresh", "access_token", "gsecret"} {
		if strings.Contains(strings.ToLower(body), leak) {
			t.Fatalf("list leaked %q: %s", leak, body)
		}
	}
}

func TestCloudStartAndCallbackBind(t *testing.T) {
	h, svc := newCloudHandler(t, true)
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/start?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusFound)
	loc := rec.Header().Get("Location")
	if loc == "" || strings.Contains(loc, "gsecret") || strings.Contains(strings.ToLower(loc), "refresh") {
		t.Fatalf("start location %q", loc)
	}
	u, err := url.Parse(loc)
	if err != nil {
		t.Fatal(err)
	}
	state := u.Query().Get("state")
	if state == "" || u.Query().Get("code_challenge") == "" {
		t.Fatalf("missing pkce/state %s", loc)
	}

	req := httptest.NewRequest(http.MethodGet, "/rest/ext/library/cloud/google/callback?state="+url.QueryEscape(state)+"&code=abc", nil)
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusUnauthorized)

	req = httptest.NewRequest(http.MethodGet, "/rest/ext/library/cloud/google/callback?"+libraryUserQuery+"&state="+url.QueryEscape(state)+"&code=abc", nil)
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusBadRequest)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "invalidOAuthState" {
		t.Fatalf("replay %q", got.Error)
	}

	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/start?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusFound)
	u, _ = url.Parse(rec.Header().Get("Location"))
	state = u.Query().Get("state")
	bob := "u=bob&p=secret&v=1.16.1&c=ftpmusic"
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/callback?"+bob+"&state="+url.QueryEscape(state)+"&code=abc", nil, "", false)
	libraryWant(t, rec, http.StatusUnauthorized)
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/callback?"+libraryUserQuery+"&state="+url.QueryEscape(state)+"&code=abc", nil, "", false)
	libraryWant(t, rec, http.StatusBadRequest)
	rows, err := svc.List(context.Background(), "alice")
	if err != nil || len(rows) != 0 {
		t.Fatalf("grant after username mismatch %+v %v", rows, err)
	}

	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/start?"+libraryUserQuery, nil, "", false)
	u, _ = url.Parse(rec.Header().Get("Location"))
	state = u.Query().Get("state")
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/callback?"+libraryUserQuery+"&state="+url.QueryEscape(state)+"&code=abc", nil, "", false)
	libraryWant(t, rec, http.StatusFound)
	if rec.Header().Get("Location") != "/library" {
		t.Fatalf("callback redirect %q", rec.Header().Get("Location"))
	}
	rows, err = svc.List(context.Background(), "alice")
	if err != nil || len(rows) != 1 || rows[0].Provider != "google" {
		t.Fatalf("grant %+v %v", rows, err)
	}
}

func TestCloudFolderOpaqueAndOrigin(t *testing.T) {
	resetLibraryRedeemLimiter()
	h, svc := newCloudHandler(t, true)
	connectCloudAlice(t, svc)
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/folders?parent=../x&"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusBadRequest)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "invalidCloudFolder" {
		t.Fatalf("parent %q", got.Error)
	}

	body, _ := json.Marshal(map[string]string{"id": "https://evil", "name": "Music"})
	req := httptest.NewRequest(http.MethodPost, "/rest/ext/library/cloud/google/folder", bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Origin", libraryTestOrigin)
	req.AddCookie(&http.Cookie{Name: "libraryToken", Value: "unused"})
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusUnauthorized)

	req = httptest.NewRequest(http.MethodPost, "/rest/ext/library/cloud/google/folder?"+libraryUserQuery, bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusBadRequest)
	libraryDecode(t, rec, &got)
	if got.Error != "invalidCloudFolder" {
		t.Fatalf("folder id %q", got.Error)
	}

	okBody, _ := json.Marshal(map[string]string{"id": "fold1", "name": "Music"})
	start := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions?"+libraryUserQuery, strings.NewReader(`{"label":"Pixel"}`), "application/json", false)
	libraryWant(t, start, http.StatusOK)
	var started libraryStartResponse
	libraryDecode(t, start, &started)
	redeem := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions/redeem", strings.NewReader(`{"code":"`+started.Code+`"}`), "application/json", false)
	libraryWant(t, redeem, http.StatusNoContent)
	tok := libraryCookieFrom(t, redeem)
	req = httptest.NewRequest(http.MethodPost, "/rest/ext/library/cloud/google/folder", bytes.NewReader(okBody))
	req.Header.Set("Content-Type", "application/json")
	req.AddCookie(&http.Cookie{Name: "libraryToken", Value: tok})
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusForbidden)

	req = httptest.NewRequest(http.MethodPost, "/rest/ext/library/cloud/google/folder", bytes.NewReader(okBody))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Origin", libraryTestOrigin)
	req.AddCookie(&http.Cookie{Name: "libraryToken", Value: tok})
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusAccepted)
}

func TestCloudStartRejectsCrossSite(t *testing.T) {
	h, _ := newCloudHandler(t, true)
	req := httptest.NewRequest(http.MethodGet, "/rest/ext/library/cloud/google/start?"+libraryUserQuery, nil)
	req.Header.Set("Sec-Fetch-Site", "cross-site")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusForbidden)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "forbidden" {
		t.Fatalf("cross-site %q", got.Error)
	}

	req = httptest.NewRequest(http.MethodGet, "/rest/ext/library/cloud/google/start?"+libraryUserQuery, nil)
	req.Header.Set("Origin", "https://evil.example")
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusForbidden)

	req = httptest.NewRequest(http.MethodGet, "/rest/ext/library/cloud/google/start?"+libraryUserQuery, nil)
	req.Header.Set("Sec-Fetch-Site", "same-origin")
	req.Header.Set("Origin", libraryTestOrigin)
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusFound)

	req = httptest.NewRequest(http.MethodGet, "/rest/ext/library/cloud/google/start?"+libraryUserQuery, nil)
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusFound)
}

func TestCloudStartStateCap(t *testing.T) {
	h, _ := newCloudHandler(t, true)
	for i := 0; i < 8; i++ {
		rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/start?"+libraryUserQuery, nil, "", false)
		libraryWant(t, rec, http.StatusFound)
	}
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/start?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusTooManyRequests)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "rateLimited" {
		t.Fatalf("cap error %q", got.Error)
	}
}

func TestCloudUnknownAndUnconfiguredProvider(t *testing.T) {
	h, _ := newCloudHandler(t, true)
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/dropbox/start?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusNotFound)

	h2, _ := newCloudHandler(t, false)
	rec = libraryDo(t, h2, http.MethodGet, "/rest/ext/library/cloud/onedrive/start?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusNotImplemented)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "cloudDisabled" {
		t.Fatalf("unconfigured %q", got.Error)
	}
}

func TestCloudMissingPrivateDir(t *testing.T) {
	root := prepareLibraryRoot(t, "alice", false)
	h, _ := newCloudHandlerRoot(t, root, true)
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/start?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusServiceUnavailable)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "privateLibraryNotProvisioned" {
		t.Fatalf("missing private %q", got.Error)
	}
}

func TestCloudFoldersPickDisconnectAndCookieOrigin(t *testing.T) {
	resetLibraryRedeemLimiter()
	root := prepareLibraryRoot(t, "alice", true)
	h, svc := newCloudHandlerRoot(t, root, true)
	connectCloudAlice(t, svc)
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/folders?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusOK)
	body, _ := json.Marshal(map[string]string{"id": "fold1", "name": "Music"})
	rec = libraryDo(t, h, http.MethodPost, "/rest/ext/library/cloud/google/folder?"+libraryUserQuery, bytes.NewReader(body), "application/json", false)
	libraryWant(t, rec, http.StatusAccepted)
	rec = libraryDo(t, h, http.MethodPost, "/rest/ext/library/cloud/google/disconnect?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusNoContent)

	start := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions?"+libraryUserQuery, strings.NewReader(`{"label":"Pixel"}`), "application/json", false)
	libraryWant(t, start, http.StatusOK)
	var started libraryStartResponse
	libraryDecode(t, start, &started)
	redeem := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions/redeem", strings.NewReader(`{"code":"`+started.Code+`"}`), "application/json", false)
	libraryWant(t, redeem, http.StatusNoContent)
	tok := libraryCookieFrom(t, redeem)
	req := httptest.NewRequest(http.MethodPost, "/rest/ext/library/cloud/google/disconnect", nil)
	req.AddCookie(&http.Cookie{Name: "libraryToken", Value: tok})
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusForbidden)
}

func TestCloudHandlerErrorMapping(t *testing.T) {
	h, svc := newCloudHandler(t, true)
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/folders?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusConflict)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "cloudNotConnected" {
		t.Fatalf("not connected %q", got.Error)
	}
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/start?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusFound)
	u, _ := url.Parse(rec.Header().Get("Location"))
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/callback?"+libraryUserQuery+"&state="+url.QueryEscape(u.Query().Get("state"))+"&code=bad", nil, "", false)
	libraryWant(t, rec, http.StatusFound)
	if rec.Header().Get("Location") != "/library" {
		t.Fatalf("exchange fail redirect %q", rec.Header().Get("Location"))
	}
	rows, err := svc.List(context.Background(), "alice")
	if err != nil || len(rows) != 0 {
		t.Fatalf("grant after exchange fail %+v %v", rows, err)
	}
	connectCloudAlice(t, svc)
	rec = libraryDo(t, h, http.MethodPost, "/rest/ext/library/cloud/google/folder?"+libraryUserQuery, strings.NewReader(`{`), "application/json", false)
	libraryWant(t, rec, http.StatusBadRequest)
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/callback?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusBadRequest)
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/dropbox/callback?"+libraryUserQuery+"&state=x&code=y", nil, "", false)
	libraryWant(t, rec, http.StatusNotFound)
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/dropbox/folders?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusNotFound)
	rec = libraryDo(t, h, http.MethodPost, "/rest/ext/library/cloud/dropbox/folder?"+libraryUserQuery, strings.NewReader(`{"id":"fold1"}`), "application/json", false)
	libraryWant(t, rec, http.StatusNotFound)
	rec = libraryDo(t, h, http.MethodPost, "/rest/ext/library/cloud/dropbox/disconnect?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusNotFound)
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/start", nil, "", false)
	libraryWant(t, rec, http.StatusUnauthorized)
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/folders", nil, "", false)
	libraryWant(t, rec, http.StatusUnauthorized)
	rec = libraryDo(t, h, http.MethodPost, "/rest/ext/library/cloud/google/disconnect?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusNoContent)

	hOff, _ := newCloudHandler(t, false)
	rec = libraryDo(t, hOff, http.MethodGet, "/rest/ext/library/cloud/onedrive/callback?"+libraryUserQuery+"&state=x&code=y", nil, "", false)
	libraryWant(t, rec, http.StatusNotImplemented)

	root := prepareLibraryRoot(t, "alice", true)
	hMiss, svcMiss := newCloudHandlerRoot(t, root, true)
	connectCloudAlice(t, svcMiss)
	if err := os.RemoveAll(filepath.Join(root, "private", "alice")); err != nil {
		t.Fatal(err)
	}
	body, _ := json.Marshal(map[string]string{"id": "fold1", "name": "Music"})
	rec = libraryDo(t, hMiss, http.MethodPost, "/rest/ext/library/cloud/google/folder?"+libraryUserQuery, bytes.NewReader(body), "application/json", false)
	libraryWant(t, rec, http.StatusServiceUnavailable)
	libraryDecode(t, rec, &got)
	if got.Error != "privateLibraryNotProvisioned" {
		t.Fatalf("folder missing private %q", got.Error)
	}
}

func TestCloudAccessDeniedRedirects(t *testing.T) {
	h, svc := newCloudHandler(t, true)
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/start?"+libraryUserQuery, nil, "", false)
	u, _ := url.Parse(rec.Header().Get("Location"))
	state := u.Query().Get("state")
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/callback?"+libraryUserQuery+"&state="+url.QueryEscape(state)+"&error=access_denied", nil, "", false)
	libraryWant(t, rec, http.StatusFound)
	if rec.Header().Get("Location") != "/library" {
		t.Fatalf("deny redirect %q", rec.Header().Get("Location"))
	}
	rows, _ := svc.List(context.Background(), "alice")
	if len(rows) != 0 {
		t.Fatalf("grant after deny %+v", rows)
	}
}

func TestCloudListUnauthorizedAndReconnectRequired(t *testing.T) {
	h, _ := newCloudHandler(t, true)
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud", nil, "", false)
	libraryWant(t, rec, http.StatusUnauthorized)

	h, svc := newCloudHandlerProvider(t, grantFake{})
	connectCloudAlice(t, svc)
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/folders?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusConflict)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "reconnectRequired" {
		t.Fatalf("reconnect %q", got.Error)
	}
}

type grantFake struct{ cloudFake }

func (grantFake) ListFolders(context.Context, cloud.TokenFunc, string) ([]cloud.Item, error) {
	return nil, errors.New("invalid_grant")
}

func TestCloudListStoreErrorAndPrivateFile(t *testing.T) {
	h, svc := newCloudHandler(t, true)
	if err := svc.Close(); err != nil {
		t.Fatal(err)
	}
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusInternalServerError)
	rec = libraryDo(t, h, http.MethodPost, "/rest/ext/library/cloud/google/disconnect?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusInternalServerError)
	rec = libraryDo(t, h, http.MethodPost, "/rest/ext/library/cloud/google/disconnect", nil, "", false)
	libraryWant(t, rec, http.StatusUnauthorized)

	root := prepareLibraryRoot(t, "alice", true)
	if err := os.RemoveAll(filepath.Join(root, "private", "alice")); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "private", "alice"), []byte("nope"), 0o644); err != nil {
		t.Fatal(err)
	}
	h, _ = newCloudHandlerRoot(t, root, true)
	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/start?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusInternalServerError)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "misconfigured" {
		t.Fatalf("private file %q", got.Error)
	}
}

func TestCloudFolderProviderInternal(t *testing.T) {
	h, svc := newCloudHandlerProvider(t, boomFake{})
	connectCloudAlice(t, svc)
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud/google/folders?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusInternalServerError)
}

type boomFake struct{ cloudFake }

func (boomFake) ListFolders(context.Context, cloud.TokenFunc, string) ([]cloud.Item, error) {
	return nil, errors.New("provider down")
}

func TestCloudGoogleOnlyProvidersAndFolderErrors(t *testing.T) {
	h, svc := newCloudHandler(t, false)
	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/cloud?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusOK)
	var listed struct {
		Providers   []string           `json:"providers"`
		Connections []cloud.Connection `json:"connections"`
	}
	libraryDecode(t, rec, &listed)
	if len(listed.Providers) != 1 || listed.Providers[0] != "google" {
		t.Fatalf("providers %+v", listed.Providers)
	}
	body, _ := json.Marshal(map[string]string{"id": "fold1", "name": "Music"})
	rec = libraryDo(t, h, http.MethodPost, "/rest/ext/library/cloud/google/folder?"+libraryUserQuery, bytes.NewReader(body), "application/json", false)
	libraryWant(t, rec, http.StatusConflict)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "cloudNotConnected" {
		t.Fatalf("pick without grant %q", got.Error)
	}
	connectCloudAlice(t, svc)
	fileBody, _ := json.Marshal(map[string]string{"id": "file1", "name": "song"})
	rec = libraryDo(t, h, http.MethodPost, "/rest/ext/library/cloud/google/folder?"+libraryUserQuery, bytes.NewReader(fileBody), "application/json", false)
	libraryWant(t, rec, http.StatusBadRequest)
	libraryDecode(t, rec, &got)
	if got.Error != "invalidCloudFolder" {
		t.Fatalf("file id %q", got.Error)
	}
}

type cloudFake struct{}

func (cloudFake) ListFolders(context.Context, cloud.TokenFunc, string) ([]cloud.Item, error) {
	return []cloud.Item{{ID: "fold1", Name: "Music", Folder: true}}, nil
}
func (cloudFake) Folder(_ context.Context, _ cloud.TokenFunc, id string) (cloud.Item, error) {
	if id == "fold1" || id == "root" {
		return cloud.Item{ID: id, Name: "Music", Folder: true}, nil
	}
	return cloud.Item{}, cloud.ErrNotFolder
}

func (cloudFake) WalkFiles(context.Context, cloud.TokenFunc, string, func(cloud.Item) error) error {
	return nil
}
func (cloudFake) Download(context.Context, cloud.TokenFunc, string) (io.ReadCloser, error) {
	return io.NopCloser(bytes.NewReader(libraryID3())), nil
}
func (cloudFake) Revoke(context.Context, string) error { return nil }

func newCloudHandler(t *testing.T, both bool) (http.Handler, *cloud.Service) {
	t.Helper()
	return newCloudHandlerRoot(t, prepareLibraryRoot(t, "alice", true), both)
}

func newCloudHandlerProvider(t *testing.T, provider cloud.Provider) (http.Handler, *cloud.Service) {
	t.Helper()
	return newCloudHandlerRootProvider(t, prepareLibraryRoot(t, "alice", true), true, provider)
}

func newCloudHandlerRoot(t *testing.T, root string, both bool) (http.Handler, *cloud.Service) {
	t.Helper()
	return newCloudHandlerRootProvider(t, root, both, cloudFake{})
}

func newCloudHandlerRootProvider(t *testing.T, root string, both bool, provider cloud.Provider) (http.Handler, *cloud.Service) {
	t.Helper()
	_ = os.MkdirAll(filepath.Join(root, "private", "bob"), 0o755)
	tokenSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_ = r.ParseForm()
		if r.Form.Get("code") == "bad" {
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusBadRequest)
			_, _ = io.WriteString(w, `{"error":"invalid_grant"}`)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, `{"access_token":"access","refresh_token":"refresh","token_type":"Bearer","expires_in":3600}`)
	}))
	t.Cleanup(tokenSrv.Close)
	opt := cloud.Options{
		DBPath:        filepath.Join(t.TempDir(), "cloud.db"),
		Key:           bytes.Repeat([]byte{3}, 32),
		PublicBaseURL: libraryTestOrigin,
		Google:        cloud.Client{ID: "gid", Secret: "gsecret"},
		Library:       library.Options{Root: root, MaxBytes: 1 << 20},
		HTTPClient:    tokenSrv.Client(),
		Providers:     map[string]cloud.Provider{cloud.ProviderGoogle: provider, cloud.ProviderOneDrive: provider},
		GoogleEndpoint: oauth2.Endpoint{
			AuthURL:  "https://accounts.example/auth",
			TokenURL: tokenSrv.URL,
		},
		GoogleRevokeURL: tokenSrv.URL,
	}
	if both {
		opt.OneDrive = cloud.Client{ID: "oid", Secret: "osecret"}
		opt.OneDriveEndpoint = oauth2.Endpoint{AuthURL: "https://login.example/auth", TokenURL: tokenSrv.URL}
	}
	svc, err := cloud.Open(opt)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = svc.Close() })

	cfg := libraryCfg(root, 1<<20)
	cfg.PublicBaseURL = libraryTestOrigin
	srv := mustLibraryServer(t, cfg, libraryUpstream(t))
	srv.SetCloud(svc)
	return srv.Handler(), svc
}

func connectCloudAlice(t *testing.T, svc *cloud.Service) {
	t.Helper()
	start, err := svc.StartURL(context.Background(), "alice", cloud.ProviderGoogle)
	if err != nil {
		t.Fatal(err)
	}
	u, err := url.Parse(start)
	if err != nil {
		t.Fatal(err)
	}
	if err := svc.Callback(context.Background(), "alice", cloud.ProviderGoogle, u.Query().Get("state"), "code"); err != nil {
		t.Fatal(err)
	}
}

func mustLibraryServer(t *testing.T, cfg config.Config, upstream string) *Server {
	t.Helper()
	dir := t.TempDir()
	store, err := kv.Open(filepath.Join(dir, "s.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = store.Close() })
	gw, err := proxy.New(upstream)
	if err != nil {
		t.Fatal(err)
	}
	hub := sse.NewHub()
	validator := auth.NewValidator(gw, time.Minute)
	svc := party.NewService(store, hub, gw, validator, 4*time.Hour, 45*time.Second, "http://example.test", 30)
	if cfg.StaticDir == "" {
		cfg.StaticDir = filepath.Join(dir, "static")
	}
	if cfg.SSEHeartbeat == 0 {
		cfg.SSEHeartbeat = time.Second
	}
	if cfg.PublicBaseURL == "" {
		cfg.PublicBaseURL = libraryTestOrigin
	}
	return New(cfg, gw, svc, hub, slog.Default())
}
