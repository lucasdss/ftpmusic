package httpserver

import (
	"bytes"
	"encoding/json"
	"log/slog"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/config"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/kv"
)

func TestLibraryStartRequiresSubsonic(t *testing.T) {
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryPairCfg(root), libraryUpstream(t))
	rec := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions", strings.NewReader(`{}`), "application/json", false)
	libraryWant(t, rec, http.StatusUnauthorized)
	req := httptest.NewRequest(http.MethodPost, "/rest/ext/library/sessions", strings.NewReader(`{}`))
	req.Header.Set("Content-Type", "application/json")
	req.AddCookie(&http.Cookie{Name: "memberToken", Value: "guest"})
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusUnauthorized)
}

func TestLibraryPairRedeemCookieUpload(t *testing.T) {
	resetLibraryRedeemLimiter()
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryPairCfg(root), libraryUpstream(t))
	start := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions?"+libraryUserQuery, strings.NewReader(`{"label":"Pixel"}`), "application/json", false)
	libraryWant(t, start, http.StatusOK)
	var body libraryStartResponse
	libraryDecode(t, start, &body)
	if body.Code == "" || !strings.Contains(body.Code, "-") || body.PageURL == "" {
		t.Fatalf("start %+v", body)
	}
	if strings.Contains(strings.ToLower(start.Body.String()), "hash") {
		t.Fatal("start leaked hash")
	}
	redeem := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions/redeem", strings.NewReader(`{"code":"`+body.Code+`"}`), "application/json", false)
	libraryWant(t, redeem, http.StatusNoContent)
	tok := libraryCookieFrom(t, redeem)
	up := libraryUploadCookie(t, h, tok, "song.mp3", libraryID3())
	libraryWant(t, up, http.StatusAccepted)

	list := libraryDoCookie(t, h, http.MethodGet, "/rest/ext/library/sessions", tok)
	libraryWant(t, list, http.StatusOK)
	var rows []kv.LibrarySessionRow
	libraryDecode(t, list, &rows)
	raw := list.Body.String()
	if strings.Contains(raw, body.Code) || strings.Contains(raw, "code_hash") {
		t.Fatalf("list leaked code: %s", raw)
	}
	if len(rows) != 1 || !rows[0].Current || rows[0].Status != "active" {
		t.Fatalf("rows %+v", rows)
	}
}

func TestLibraryPairMemberTokenRejected(t *testing.T) {
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryPairCfg(root), libraryUpstream(t))
	req := httptest.NewRequest(http.MethodGet, "/rest/ext/library/sessions", nil)
	req.AddCookie(&http.Cookie{Name: "memberToken", Value: "party"})
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusUnauthorized)
}

func TestLibraryPairStartKeepsActiveReplacesPending(t *testing.T) {
	resetLibraryRedeemLimiter()
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryPairCfg(root), libraryUpstream(t))
	a := startLibraryCode(t, h)
	redeemOK(t, h, a.Code)
	_ = startLibraryCode(t, h)
	_ = startLibraryCode(t, h)
	list := libraryDo(t, h, http.MethodGet, "/rest/ext/library/sessions?"+libraryUserQuery, nil, "", false)
	var rows []kv.LibrarySessionRow
	libraryDecode(t, list, &rows)
	var active, pending int
	for _, row := range rows {
		switch row.Status {
		case "active":
			active++
		case "pending":
			pending++
		}
	}
	if active != 1 || pending != 1 {
		t.Fatalf("active=%d pending=%d rows=%+v", active, pending, rows)
	}
}

func TestLibraryPairDeleteIdAndStopAll(t *testing.T) {
	resetLibraryRedeemLimiter()
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryPairCfg(root), libraryUpstream(t))
	a := startLibraryCode(t, h)
	redeemOK(t, h, a.Code)
	b := startLibraryCode(t, h)
	del := libraryDo(t, h, http.MethodDelete, "/rest/ext/library/sessions/"+b.ID+"?"+libraryUserQuery, nil, "", false)
	libraryWant(t, del, http.StatusNoContent)
	all := libraryDo(t, h, http.MethodDelete, "/rest/ext/library/sessions?"+libraryUserQuery, nil, "", false)
	libraryWant(t, all, http.StatusNoContent)
	list := libraryDo(t, h, http.MethodGet, "/rest/ext/library/sessions?"+libraryUserQuery, nil, "", false)
	var rows []kv.LibrarySessionRow
	libraryDecode(t, list, &rows)
	if len(rows) != 0 {
		t.Fatalf("rows %+v", rows)
	}
}

func TestLibraryPairSessionLimit(t *testing.T) {
	resetLibraryRedeemLimiter()
	root := prepareLibraryRoot(t, "alice", true)
	cfg := libraryPairCfg(root)
	cfg.LibrarySessionLimit = 2
	h := newLibraryHandler(t, cfg, libraryUpstream(t))
	a := startLibraryCode(t, h)
	redeemOK(t, h, a.Code)
	_ = startLibraryCode(t, h)
	// pending + active = 2; new start replaces pending so still 2; need two actives then pending
	redeemOK(t, h, startLibraryCode(t, h).Code)
	rec := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions?"+libraryUserQuery, strings.NewReader(`{}`), "application/json", false)
	libraryWant(t, rec, http.StatusConflict)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "sessionLimit" {
		t.Fatalf("error %q", got.Error)
	}
}

func TestLibraryPairRedeemWrongCode(t *testing.T) {
	resetLibraryRedeemLimiter()
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryPairCfg(root), libraryUpstream(t))
	_ = startLibraryCode(t, h)
	rec := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions/redeem", strings.NewReader(`{"code":"AAAA-AAAA"}`), "application/json", false)
	libraryWant(t, rec, http.StatusUnauthorized)
	if strings.Contains(rec.Body.String(), "AAAA") {
		t.Fatal("echoed code")
	}
}

func TestLibraryPairLogsOmitCode(t *testing.T) {
	resetLibraryRedeemLimiter()
	var buf bytes.Buffer
	prev := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&buf, nil)))
	t.Cleanup(func() { slog.SetDefault(prev) })
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryPairCfg(root), libraryUpstream(t))
	start := startLibraryCode(t, h)
	rec := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions/redeem", strings.NewReader(`{"code":`+jsonString(start.Code)+`}`), "application/json", false)
	libraryWant(t, rec, http.StatusNoContent)
	bad := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions/redeem", strings.NewReader(`{"code":`+jsonString(start.Code)+`}`), "application/json", false)
	libraryWant(t, bad, http.StatusUnauthorized)
	got := buf.String()
	if strings.Contains(got, start.Code) || strings.Contains(got, strings.ReplaceAll(start.Code, "-", "")) {
		t.Fatalf("log leaked code: %s", got)
	}
}

func TestLibraryPairCookieSlidesOnUse(t *testing.T) {
	resetLibraryRedeemLimiter()
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryPairCfg(root), libraryUpstream(t))
	tok := redeemOK(t, h, startLibraryCode(t, h).Code)
	list := libraryDoCookie(t, h, http.MethodGet, "/rest/ext/library/sessions", tok)
	libraryWant(t, list, http.StatusOK)
	found := false
	for _, c := range list.Result().Cookies() {
		if c.Name == libraryCookie && c.Value == tok && c.MaxAge > 0 {
			found = true
		}
	}
	if !found {
		t.Fatal("list did not slide libraryToken")
	}
}

func TestLibraryPairIdleCookieUnauthorized(t *testing.T) {
	resetLibraryRedeemLimiter()
	root := prepareLibraryRoot(t, "alice", true)
	cfg := libraryPairCfg(root)
	cfg.LibrarySessionIdle = 8 * time.Millisecond
	h := newLibraryHandler(t, cfg, libraryUpstream(t))
	tok := redeemOK(t, h, startLibraryCode(t, h).Code)
	time.Sleep(20 * time.Millisecond)
	list := libraryDoCookie(t, h, http.MethodGet, "/rest/ext/library/sessions", tok)
	libraryWant(t, list, http.StatusUnauthorized)
}

func TestLibraryPairWrongGuessesDoNotBurnLiveCode(t *testing.T) {
	resetLibraryRedeemLimiter()
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryPairCfg(root), libraryUpstream(t))
	start := startLibraryCode(t, h)
	for i := 0; i < 5; i++ {
		rec := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions/redeem", strings.NewReader(`{"code":"AAAA-AAAA"}`), "application/json", false)
		libraryWant(t, rec, http.StatusUnauthorized)
	}
	redeemOK(t, h, start.Code)
}

func TestLibraryPairCookieSignOutAndRevokeSelf(t *testing.T) {
	resetLibraryRedeemLimiter()
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryPairCfg(root), libraryUpstream(t))
	start := startLibraryCode(t, h)
	tok := redeemOK(t, h, start.Code)
	delSelf := libraryDoCookie(t, h, http.MethodDelete, "/rest/ext/library/sessions/"+start.ID, tok)
	libraryWant(t, delSelf, http.StatusNoContent)
	cleared := false
	for _, c := range delSelf.Result().Cookies() {
		if c.Name == libraryCookie && c.MaxAge < 0 {
			cleared = true
		}
	}
	if !cleared {
		t.Fatal("expected cookie clear")
	}
	start2 := startLibraryCode(t, h)
	tok2 := redeemOK(t, h, start2.Code)
	signOut := libraryDoCookie(t, h, http.MethodDelete, "/rest/ext/library/sessions", tok2)
	libraryWant(t, signOut, http.StatusNoContent)
	list := libraryDo(t, h, http.MethodGet, "/rest/ext/library/sessions?"+libraryUserQuery, nil, "", false)
	var rows []kv.LibrarySessionRow
	libraryDecode(t, list, &rows)
	if len(rows) != 0 {
		t.Fatalf("rows %+v", rows)
	}
}

func TestLibraryPairDeleteIdNotYours(t *testing.T) {
	resetLibraryRedeemLimiter()
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryPairCfg(root), libraryUpstream(t))
	a := startLibraryCode(t, h)
	rec := libraryDo(t, h, http.MethodDelete, "/rest/ext/library/sessions/"+a.ID+"?u=bob&p=secret&v=1.16.1&c=ftpmusic", nil, "", false)
	libraryWant(t, rec, http.StatusNotFound)
}

func TestLibraryPairRedeemRateLimit(t *testing.T) {
	resetLibraryRedeemLimiter()
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryPairCfg(root), libraryUpstream(t))
	_ = startLibraryCode(t, h)
	var last *httptest.ResponseRecorder
	for i := 0; i < 11; i++ {
		last = libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions/redeem", strings.NewReader(`{"code":"AAAA-AAAA"}`), "application/json", false)
	}
	libraryWant(t, last, http.StatusTooManyRequests)
}

func TestLibraryPairInvalidJSON(t *testing.T) {
	resetLibraryRedeemLimiter()
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryPairCfg(root), libraryUpstream(t))
	rec := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions?"+libraryUserQuery, strings.NewReader(`{`), "application/json", false)
	libraryWant(t, rec, http.StatusBadRequest)
	rec = libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions/redeem", strings.NewReader(`{`), "application/json", false)
	libraryWant(t, rec, http.StatusBadRequest)
}

func TestClientIPForwardedFor(t *testing.T) {
	req := httptest.NewRequest(http.MethodGet, "/", nil)
	// Spoofed leftmost + proxy-appended rightmost: rate limit must key on the
	// rightmost hop Traefik (or similar) appended.
	req.Header.Set("X-Forwarded-For", " 1.2.3.4, 5.6.7.8")
	if got := clientIP(req); got != "5.6.7.8" {
		t.Fatalf("got %q", got)
	}
}

func libraryPairCfg(root string) config.Config {
	return config.Config{
		MusicUploadRoot:     root,
		UploadMaxBytes:      1 << 20,
		UploadPipeline:      "validate,publish",
		PublicBaseURL:       "https://music.example.com",
		LibraryPairTTL:      3 * time.Minute,
		LibrarySessionIdle:  15 * time.Minute,
		LibrarySessionMax:   6 * time.Hour,
		LibrarySessionLimit: 8,
	}
}

func startLibraryCode(t *testing.T, h http.Handler) libraryStartResponse {
	t.Helper()
	rec := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions?"+libraryUserQuery, strings.NewReader(`{"label":"Phone"}`), "application/json", false)
	libraryWant(t, rec, http.StatusOK)
	var body libraryStartResponse
	libraryDecode(t, rec, &body)
	return body
}

func redeemOK(t *testing.T, h http.Handler, code string) string {
	t.Helper()
	rec := libraryDo(t, h, http.MethodPost, "/rest/ext/library/sessions/redeem", strings.NewReader(`{"code":`+jsonString(code)+`}`), "application/json", false)
	libraryWant(t, rec, http.StatusNoContent)
	return libraryCookieFrom(t, rec)
}

func jsonString(s string) string {
	b, _ := json.Marshal(s)
	return string(b)
}

func libraryCookieFrom(t *testing.T, rec *httptest.ResponseRecorder) string {
	t.Helper()
	for _, c := range rec.Result().Cookies() {
		if c.Name == libraryCookie && c.Value != "" {
			if c.Path != "/rest/ext/library" {
				t.Fatalf("cookie path %q", c.Path)
			}
			if !c.HttpOnly {
				t.Fatal("cookie not httponly")
			}
			return c.Value
		}
	}
	t.Fatal("missing libraryToken")
	return ""
}

func libraryDoCookie(t *testing.T, h http.Handler, method, target, tok string) *httptest.ResponseRecorder {
	t.Helper()
	req := httptest.NewRequest(method, target, nil)
	req.Header.Set("Origin", libraryTestOrigin)
	req.AddCookie(&http.Cookie{Name: libraryCookie, Value: tok})
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func libraryUploadCookie(t *testing.T, h http.Handler, tok, filename string, content []byte) *httptest.ResponseRecorder {
	t.Helper()
	var buf bytes.Buffer
	w := multipart.NewWriter(&buf)
	part, err := w.CreateFormFile("file", filename)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := part.Write(content); err != nil {
		t.Fatal(err)
	}
	if err := w.Close(); err != nil {
		t.Fatal(err)
	}
	req := httptest.NewRequest(http.MethodPost, "/rest/ext/library/upload", &buf)
	req.Header.Set("Content-Type", w.FormDataContentType())
	req.Header.Set("Origin", libraryTestOrigin)
	req.AddCookie(&http.Cookie{Name: libraryCookie, Value: tok})
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}
