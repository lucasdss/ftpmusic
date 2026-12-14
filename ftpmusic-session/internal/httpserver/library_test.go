package httpserver

import (
	"bytes"
	"encoding/json"
	"io"
	"log/slog"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"syscall"
	"testing"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/config"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/kv"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/party"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/sse"
)

const libraryUserQuery = "u=alice&p=secret&v=1.16.1&c=ftpmusic"

func TestLibraryDisabledDoesNotReadBody(t *testing.T) {
	h := newLibraryHandler(t, config.Config{}, "http://127.0.0.1:9")
	body := &countReader{r: bytes.NewReader([]byte("should-not-be-read"))}
	targets := []struct {
		method string
		path   string
	}{
		{http.MethodPost, "/rest/ext/library/upload"},
		{http.MethodGet, "/rest/ext/library/shares"},
		{http.MethodPost, "/rest/ext/library/shares"},
		{http.MethodDelete, "/rest/ext/library/shares/song.mp3"},
		{http.MethodPost, "/rest/ext/library/sessions"},
		{http.MethodGet, "/rest/ext/library/sessions"},
		{http.MethodPost, "/rest/ext/library/sessions/redeem"},
		{http.MethodDelete, "/rest/ext/library/sessions"},
	}
	for _, tc := range targets {
		t.Run(tc.method+" "+tc.path, func(t *testing.T) {
			before := body.n
			rec := libraryDo(t, h, tc.method, tc.path, body, "application/json", false)
			libraryWant(t, rec, http.StatusNotImplemented)
			var got libraryErrBody
			libraryDecode(t, rec, &got)
			if got.Error != "uploadDisabled" {
				t.Fatalf("error %q", got.Error)
			}
			if body.n != before {
				t.Fatalf("handler read the body (%d reads)", body.n-before)
			}
		})
	}
}

func TestLibraryUploadRequiresSubsonicCreds(t *testing.T) {
	root := t.TempDir()
	h := newLibraryHandler(t, config.Config{MusicUploadRoot: root}, "http://127.0.0.1:9")

	rec := libraryDo(t, h, http.MethodPost, "/rest/ext/library/upload", nil, "", false)
	libraryWant(t, rec, http.StatusUnauthorized)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "unauthorized" {
		t.Fatalf("error %q", got.Error)
	}

	req := httptest.NewRequest(http.MethodPost, "/rest/ext/library/upload", nil)
	req.Header.Set("Origin", libraryTestOrigin)
	req.AddCookie(&http.Cookie{Name: "memberToken", Value: "not-a-subsonic-credential"})
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	libraryWant(t, rec, http.StatusUnauthorized)
	libraryDecode(t, rec, &got)
	if got.Error != "unauthorized" {
		t.Fatalf("memberToken error %q", got.Error)
	}
}

func TestLibraryUploadPrivateDirNotProvisioned(t *testing.T) {
	root := prepareLibraryRoot(t, "alice", false)
	h := newLibraryHandler(t, libraryCfg(root, 1<<20), libraryUpstream(t))
	var buf bytes.Buffer
	mw := multipart.NewWriter(&buf)
	part, err := mw.CreateFormFile("file", "song.mp3")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := part.Write(libraryID3()); err != nil {
		t.Fatal(err)
	}
	if err := mw.Close(); err != nil {
		t.Fatal(err)
	}
	unread := buf.Len()
	rec := libraryDo(t, h, http.MethodPost, "/rest/ext/library/upload?"+libraryUserQuery, &buf, mw.FormDataContentType(), false)
	if buf.Len() != unread {
		t.Fatal("503 read the upload body")
	}
	libraryWant(t, rec, http.StatusServiceUnavailable)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "privateLibraryNotProvisioned" {
		t.Fatalf("error %q body %s", got.Error, rec.Body.Bytes())
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice")); !os.IsNotExist(err) {
		t.Fatalf("private/alice was created: %v", err)
	}
}

func TestLibraryUploadRejectsUnsafeFilename(t *testing.T) {
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryCfg(root, 1<<20), libraryUpstream(t))
	for _, name := range []string{"../x.mp3", "x/y.mp3", ".song.mp3"} {
		t.Run(name, func(t *testing.T) {
			rec := libraryUpload(t, h, name, libraryID3())
			libraryWant(t, rec, http.StatusBadRequest)
			var got libraryErrBody
			libraryDecode(t, rec, &got)
			if got.Error != "invalidFilename" {
				t.Fatalf("error %q", got.Error)
			}
			entries, err := os.ReadDir(filepath.Join(root, "private", "alice"))
			if err != nil {
				t.Fatal(err)
			}
			if len(entries) != 0 {
				t.Fatalf("private/alice not empty: %v", entries)
			}
		})
	}
}

func TestLibraryUploadRejectsNonAudio(t *testing.T) {
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryCfg(root, 1<<20), libraryUpstream(t))
	rec := libraryUpload(t, h, "note.txt", []byte("hello"))
	libraryWant(t, rec, http.StatusBadRequest)
	var got libraryErrBody
	libraryDecode(t, rec, &got)
	if got.Error != "unsupportedMediaType" || got.Step != "" {
		t.Fatalf("error %q step %q body %s", got.Error, got.Step, rec.Body.Bytes())
	}
	entries, err := os.ReadDir(filepath.Join(root, "private", "alice"))
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != 0 {
		t.Fatalf("private/alice not empty: %v", entries)
	}
}

func TestLibraryUploadShareAndUnshare(t *testing.T) {
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryCfg(root, 1<<20), libraryUpstream(t))
	payload := libraryID3()

	rec := libraryDo(t, h, http.MethodGet, "/rest/ext/library/shares?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusOK)
	var listed []string
	libraryDecode(t, rec, &listed)
	if listed == nil {
		t.Fatal("share list is null")
	}
	if len(listed) != 0 {
		t.Fatalf("shares %+v", listed)
	}

	rec = libraryUpload(t, h, "song.mp3", payload)
	libraryWant(t, rec, http.StatusAccepted)
	var uploaded libraryUploadBody
	libraryDecode(t, rec, &uploaded)
	if uploaded.Message != libraryQueuedMessage {
		t.Fatalf("message %q", uploaded.Message)
	}
	if uploaded.Filename == "" {
		t.Fatal("empty filename")
	}
	privatePath := filepath.Join(root, "private", "alice", uploaded.Filename)
	got, err := os.ReadFile(privatePath)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(got, payload) {
		t.Fatalf("private bytes %q", got)
	}

	rec = libraryShare(t, h, uploaded.Filename)
	libraryWant(t, rec, http.StatusAccepted)
	var shared libraryShareBody
	libraryDecode(t, rec, &shared)
	if !shared.Shared {
		t.Fatalf("shared %+v", shared)
	}
	if shared.Filename == "" {
		t.Fatal("empty public filename")
	}
	publicPath := libraryPublicPath(root, "alice", shared.Filename)
	librarySameInode(t, privatePath, publicPath)

	rec = libraryShare(t, h, uploaded.Filename)
	libraryWant(t, rec, http.StatusAccepted)
	var again libraryShareBody
	libraryDecode(t, rec, &again)
	if again.Filename != shared.Filename || !again.Shared {
		t.Fatalf("second share %+v want filename %s", again, shared.Filename)
	}
	librarySameInode(t, privatePath, libraryPublicPath(root, "alice", again.Filename))

	rec = libraryDo(t, h, http.MethodGet, "/rest/ext/library/shares?"+libraryUserQuery, nil, "", false)
	libraryWant(t, rec, http.StatusOK)
	libraryDecode(t, rec, &listed)
	if len(listed) != 1 || listed[0] != shared.Filename {
		t.Fatalf("list %+v", listed)
	}

	unshareURL := "/rest/ext/library/shares/" + url.PathEscape(shared.Filename) + "?" + libraryUserQuery
	rec = libraryDo(t, h, http.MethodDelete, unshareURL, nil, "", false)
	libraryWant(t, rec, http.StatusNoContent)
	if rec.Body.Len() != 0 {
		t.Fatalf("unshare body %q", rec.Body.Bytes())
	}
	if _, err := os.Stat(publicPath); !os.IsNotExist(err) {
		t.Fatalf("public name remains: %v", err)
	}
	after, err := os.ReadFile(privatePath)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(after, payload) {
		t.Fatal("private file changed")
	}
}

func TestLibraryUnshareTraversalDoesNotEscape(t *testing.T) {
	root := prepareLibraryRoot(t, "alice", true)
	canaries := []string{
		filepath.Join(root, "public", "shared", "something"),
		filepath.Join(root, "public", "something"),
		filepath.Join(root, "something"),
	}
	for _, path := range canaries {
		if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte("canary:"+path), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	h := newLibraryHandler(t, libraryCfg(root, 1<<20), libraryUpstream(t))
	target := "/rest/ext/library/shares/" + url.PathEscape("../something") + "?" + libraryUserQuery
	rec := libraryDo(t, h, http.MethodDelete, target, nil, "", false)
	if rec.Code == http.StatusNoContent || rec.Code < 400 {
		t.Fatalf("status %d body %s", rec.Code, rec.Body.Bytes())
	}
	for _, path := range canaries {
		got, err := os.ReadFile(path)
		if err != nil {
			t.Fatalf("canary %s: %v", path, err)
		}
		if string(got) != "canary:"+path {
			t.Fatalf("canary %s changed to %q", path, got)
		}
	}
}

func TestLibraryUploadRejectsSecondFileWithoutPublishing(t *testing.T) {
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryCfg(root, 1<<20), libraryUpstream(t))
	var buf bytes.Buffer
	w := multipart.NewWriter(&buf)
	for _, name := range []string{"one.mp3", "two.mp3"} {
		part, err := w.CreateFormFile("file", name)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := part.Write(libraryID3()); err != nil {
			t.Fatal(err)
		}
	}
	if err := w.Close(); err != nil {
		t.Fatal(err)
	}
	rec := libraryDo(t, h, http.MethodPost, "/rest/ext/library/upload?"+libraryUserQuery, &buf, w.FormDataContentType(), false)
	libraryWant(t, rec, http.StatusBadRequest)
	entries, err := os.ReadDir(filepath.Join(root, "private", "alice"))
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != 0 {
		t.Fatalf("published before rejecting the second file: %v", entries)
	}
}

func TestLibraryUploadRejectsSymlinkLibrary(t *testing.T) {
	root := t.TempDir()
	if err := os.MkdirAll(filepath.Join(root, "public"), 0o755); err != nil {
		t.Fatal(err)
	}
	outside := t.TempDir()
	if err := os.MkdirAll(filepath.Join(root, "private"), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(outside, filepath.Join(root, "private", "alice")); err != nil {
		t.Fatal(err)
	}
	h := newLibraryHandler(t, libraryCfg(root, 1<<20), libraryUpstream(t))
	rec := libraryUpload(t, h, "song.mp3", libraryID3())
	libraryWant(t, rec, http.StatusInternalServerError)
	entries, err := os.ReadDir(outside)
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != 0 {
		t.Fatalf("followed private symlink: %v", entries)
	}
}

func TestLibraryUploadTooLarge(t *testing.T) {
	root := prepareLibraryRoot(t, "alice", true)
	h := newLibraryHandler(t, libraryCfg(root, 16), libraryUpstream(t))
	rec := libraryUpload(t, h, "song.mp3", libraryID3())
	libraryWant(t, rec, http.StatusRequestEntityTooLarge)
	entries, err := os.ReadDir(filepath.Join(root, "private", "alice"))
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != 0 {
		t.Fatalf("leftover in private/alice: %v", entries)
	}
}

func libraryCfg(root string, maxBytes int64) config.Config {
	return config.Config{
		MusicUploadRoot:     root,
		UploadMaxBytes:      maxBytes,
		UploadPipeline:      "validate,publish",
		UploadScriptTimeout: 2 * time.Minute,
	}
}

func libraryID3() []byte {
	body := make([]byte, 3+128)
	copy(body, "ID3")
	return body
}

func prepareLibraryRoot(t *testing.T, user string, private bool) string {
	t.Helper()
	root := t.TempDir()
	public := filepath.Join(root, "public")
	if err := os.MkdirAll(public, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(public, ".keep"), []byte("keep"), 0o644); err != nil {
		t.Fatal(err)
	}
	if private {
		if err := os.MkdirAll(filepath.Join(root, "private", user), 0o755); err != nil {
			t.Fatal(err)
		}
	}
	return root
}

func libraryUpstream(t *testing.T) string {
	t.Helper()
	nd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, `{"subsonic-response":{"status":"ok","version":"1.16.1"}}`)
	}))
	t.Cleanup(nd.Close)
	return nd.URL
}

// newLibraryHandler wires a Server the same way as testServerParts, with a
// caller-supplied config and upstream. It does not edit that helper.
func newLibraryHandler(t *testing.T, cfg config.Config, upstream string) http.Handler {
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
	return New(cfg, gw, svc, hub, slog.Default()).Handler()
}

func libraryUpload(t *testing.T, h http.Handler, filename string, content []byte) *httptest.ResponseRecorder {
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
	return libraryDo(t, h, http.MethodPost, "/rest/ext/library/upload?"+libraryUserQuery, &buf, w.FormDataContentType(), false)
}

func libraryShare(t *testing.T, h http.Handler, filename string) *httptest.ResponseRecorder {
	t.Helper()
	payload, err := json.Marshal(libraryShareRequest{Filename: filename})
	if err != nil {
		t.Fatal(err)
	}
	return libraryDo(t, h, http.MethodPost, "/rest/ext/library/shares?"+libraryUserQuery, bytes.NewReader(payload), "application/json", false)
}

func libraryPublicPath(root, user, filename string) string {
	return filepath.Join(root, "public", "shared", user, filename)
}

func librarySameInode(t *testing.T, privatePath, publicPath string) {
	t.Helper()
	priv, err := os.Stat(privatePath)
	if err != nil {
		t.Fatal(err)
	}
	pub, err := os.Stat(publicPath)
	if err != nil {
		t.Fatal(err)
	}
	if !os.SameFile(priv, pub) {
		t.Fatalf("%s and %s are not the same file", privatePath, publicPath)
	}
	st, ok := priv.Sys().(*syscall.Stat_t)
	if !ok {
		t.Fatal("stat is not syscall.Stat_t")
	}
	if st.Nlink < 2 {
		t.Fatalf("nlink %d", st.Nlink)
	}
}

const libraryTestOrigin = "https://music.example.com"

func libraryDo(t *testing.T, h http.Handler, method, target string, body io.Reader, contentType string, cookie bool) *httptest.ResponseRecorder {
	t.Helper()
	req := httptest.NewRequest(method, target, body)
	if contentType != "" {
		req.Header.Set("Content-Type", contentType)
	}
	req.Header.Set("Origin", libraryTestOrigin)
	if cookie {
		req.AddCookie(&http.Cookie{Name: "memberToken", Value: "not-a-subsonic-credential"})
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func libraryWant(t *testing.T, rec *httptest.ResponseRecorder, status int) {
	t.Helper()
	if rec.Code != status {
		t.Fatalf("status %d body %s", rec.Code, rec.Body.Bytes())
	}
}

func libraryDecode(t *testing.T, rec *httptest.ResponseRecorder, dst any) {
	t.Helper()
	if err := json.Unmarshal(rec.Body.Bytes(), dst); err != nil {
		t.Fatalf("decode %s: %v", rec.Body.Bytes(), err)
	}
}

type countReader struct {
	n int
	r io.Reader
}

func (c *countReader) Read(p []byte) (int, error) {
	c.n++
	return c.r.Read(p)
}
