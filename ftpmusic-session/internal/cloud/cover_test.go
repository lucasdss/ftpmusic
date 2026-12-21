package cloud

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"golang.org/x/oauth2"
)

func TestParseKeyBase64AndOpenErrors(t *testing.T) {
	raw := base64.StdEncoding.EncodeToString(bytes32(9))
	key, err := ParseKey(raw)
	if err != nil || len(key) != 32 {
		t.Fatalf("b64 %v", err)
	}
	if _, err := ParseKey(""); err == nil {
		t.Fatal("empty key")
	}
	if _, err := openSeal(key, []byte("short")); err == nil {
		t.Fatal("short blob")
	}
	if _, err := seal([]byte("short"), []byte("x")); err == nil {
		t.Fatal("short seal key")
	}
}

func bytes32(b byte) []byte {
	out := make([]byte, 32)
	for i := range out {
		out[i] = b
	}
	return out
}

func TestOpenRejectsBadOptions(t *testing.T) {
	if _, err := Open(Options{Key: []byte("short"), DBPath: "x"}); err == nil {
		t.Fatal("short key")
	}
	if _, err := Open(Options{Key: testKey()}); err == nil {
		t.Fatal("missing db")
	}
	if err := (*Service)(nil).Close(); err != nil {
		t.Fatal(err)
	}
	if Known("dropbox") || !Known(ProviderGoogle) || !Known(ProviderOneDrive) {
		t.Fatal("known")
	}
}

func TestDriveListFolderDownloadRevoke(t *testing.T) {
	var revoked bool
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case strings.HasSuffix(r.URL.Path, "/revoke"):
			revoked = true
			w.WriteHeader(http.StatusOK)
		case strings.Contains(r.URL.Path, "/files/") && r.URL.Query().Get("alt") == "media":
			_, _ = w.Write(libraryID3())
		case strings.Contains(r.URL.Path, "/files/notfolder"):
			_ = json.NewEncoder(w).Encode(driveFile{ID: "notfolder", Name: "x", MimeType: "audio/mpeg"})
		case strings.Contains(r.URL.Path, "/files/fold1"):
			_ = json.NewEncoder(w).Encode(driveFile{ID: "fold1", Name: "Music", MimeType: "application/vnd.google-apps.folder"})
		case r.URL.Query().Get("pageToken") == "":
			_ = json.NewEncoder(w).Encode(driveList{
				NextPageToken: "n",
				Files:         []driveFile{{ID: "fold1", Name: "Music", MimeType: "application/vnd.google-apps.folder"}},
			})
		default:
			_ = json.NewEncoder(w).Encode(driveList{
				Files: []driveFile{{ID: "fold2", Name: "Live", MimeType: "application/vnd.google-apps.folder"}},
			})
		}
	}))
	defer srv.Close()
	d := &driveProvider{client: srv.Client(), api: srv.URL, revokeURL: srv.URL + "/revoke"}
	folders, err := d.ListFolders(context.Background(), staticToken("tok"), "root")
	if err != nil || len(folders) != 2 || folders[0].ID != "fold1" || folders[1].ID != "fold2" {
		t.Fatalf("folders %+v %v", folders, err)
	}
	root, err := d.Folder(context.Background(), staticToken("tok"), "root")
	if err != nil || root.Name != "My Drive" {
		t.Fatalf("root %+v %v", root, err)
	}
	got, err := d.Folder(context.Background(), staticToken("tok"), "fold1")
	if err != nil || got.Name != "Music" {
		t.Fatalf("folder %+v %v", got, err)
	}
	if _, err := d.Folder(context.Background(), staticToken("tok"), "notfolder"); err != errNotFolder {
		t.Fatalf("not folder %v", err)
	}
	body, err := d.Download(context.Background(), staticToken("tok"), "song1")
	if err != nil {
		t.Fatal(err)
	}
	b, _ := io.ReadAll(body)
	_ = body.Close()
	if string(b[:3]) != "ID3" {
		t.Fatalf("download %q", b)
	}
	if err := d.Revoke(context.Background(), "tok"); err != nil || !revoked {
		t.Fatalf("revoke %v %v", err, revoked)
	}
	if err := d.Revoke(context.Background(), ""); err != nil {
		t.Fatal(err)
	}
}

func TestGraphListWalkDownload(t *testing.T) {
	var hits int
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits++
		switch {
		case strings.HasSuffix(r.URL.Path, "/content"):
			_, _ = w.Write(libraryID3())
		case strings.Contains(r.URL.Path, "/me/drive/root") && !strings.Contains(r.URL.Path, "children"):
			_ = json.NewEncoder(w).Encode(graphItem{ID: "root", Name: "OneDrive", Folder: &struct {
				ChildCount int `json:"childCount"`
			}{}})
		case strings.Contains(r.URL.Path, "/items/file1") && !strings.Contains(r.URL.Path, "children"):
			_ = json.NewEncoder(w).Encode(graphItem{ID: "file1", Name: "a.mp3", File: &struct {
				Hashes struct {
					SHA256   string `json:"sha256Hash"`
					QuickXor string `json:"quickXorHash"`
				} `json:"hashes"`
			}{}})
		case strings.Contains(r.URL.Path, "/items/fold1") && !strings.Contains(r.URL.Path, "children"):
			_ = json.NewEncoder(w).Encode(graphItem{ID: "fold1", Name: "Music", Folder: &struct {
				ChildCount int `json:"childCount"`
			}{}})
		case strings.Contains(r.URL.Path, "/items/fold1/children"):
			_ = json.NewEncoder(w).Encode(graphList{Value: []graphItem{{
				ID: "nested", Name: "n.mp3", CTag: "cn",
				File: &struct {
					Hashes struct {
						SHA256   string `json:"sha256Hash"`
						QuickXor string `json:"quickXorHash"`
					} `json:"hashes"`
				}{},
			}}})
		case strings.Contains(r.URL.Path, "/items/fold2/children"):
			_ = json.NewEncoder(w).Encode(graphList{Value: []graphItem{}})
		case r.URL.Query().Get("page") == "2" || strings.Contains(r.URL.RawQuery, "page=2"):
			_ = json.NewEncoder(w).Encode(graphList{Value: []graphItem{{
				ID: "fold2", Name: "Live", Folder: &struct {
					ChildCount int `json:"childCount"`
				}{},
			}, {
				ID: "song2", Name: "b.mp3", CTag: "c2",
				File: &struct {
					Hashes struct {
						SHA256   string `json:"sha256Hash"`
						QuickXor string `json:"quickXorHash"`
					} `json:"hashes"`
				}{Hashes: struct {
					SHA256   string `json:"sha256Hash"`
					QuickXor string `json:"quickXorHash"`
				}{QuickXor: "qq"}},
			}}})
		default:
			next := "http://" + r.Host + r.URL.Path + "?page=2"
			_ = json.NewEncoder(w).Encode(graphList{
				NextLink: next,
				Value: []graphItem{
					{ID: "fold1", Name: "Music", Folder: &struct {
						ChildCount int `json:"childCount"`
					}{}},
					{ID: "pkg", Name: "pack", Package: &struct{}{}},
					{ID: "song1", Name: "a.mp3", File: &struct {
						Hashes struct {
							SHA256   string `json:"sha256Hash"`
							QuickXor string `json:"quickXorHash"`
						} `json:"hashes"`
					}{Hashes: struct {
						SHA256   string `json:"sha256Hash"`
						QuickXor string `json:"quickXorHash"`
					}{SHA256: "abc"}}},
				},
			})
		}
	}))
	defer srv.Close()
	g := &graphProvider{client: srv.Client(), api: srv.URL}
	folders, err := g.ListFolders(context.Background(), staticToken("tok"), "root")
	if err != nil || len(folders) != 2 || folders[0].ID != "fold1" || folders[1].ID != "fold2" {
		t.Fatalf("folders %+v %v hits %d", folders, err, hits)
	}
	if _, err := g.Folder(context.Background(), staticToken("tok"), "root"); err != nil {
		t.Fatal(err)
	}
	if _, err := g.Folder(context.Background(), staticToken("tok"), "fold1"); err != nil {
		t.Fatal(err)
	}
	if _, err := g.Folder(context.Background(), staticToken("tok"), "file1"); err != errNotFolder {
		t.Fatalf("file as folder %v", err)
	}
	var seen []Item
	if err := g.WalkFiles(context.Background(), staticToken("tok"), "root", func(it Item) error {
		seen = append(seen, it)
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	var skip, hash, xor bool
	for _, it := range seen {
		if it.ID == "pkg" && it.Skip {
			skip = true
		}
		if it.Fingerprint == "sha256:abc" {
			hash = true
		}
		if it.Fingerprint == "xor:qq" {
			xor = true
		}
	}
	var nested bool
	for _, it := range seen {
		if it.ID == "nested" && it.Fingerprint == "ctag:cn" {
			nested = true
		}
	}
	if !skip || !hash || !xor || !nested {
		t.Fatalf("seen %+v", seen)
	}
	body, err := g.Download(context.Background(), staticToken("tok"), "song1")
	if err != nil {
		t.Fatal(err)
	}
	_ = body.Close()
	if err := g.Revoke(context.Background(), "tok"); err != nil {
		t.Fatal(err)
	}
}

func TestProviderStatusMapping(t *testing.T) {
	if providerStatus(200) != nil || providerStatus(401) != errUnauthorized || providerStatus(403) != errTransient || providerStatus(429) != errRateLimited || providerStatus(503) != errTransient || providerStatus(404) != errNotFolder {
		t.Fatal("status map")
	}
	if providerStatus(403) == errInvalidGrant {
		t.Fatal("403 treated as invalid_grant")
	}
	if !allowedDownloadHost("www.googleapis.com") || allowedDownloadHost("evil.example") || allowedDownloadHost("") {
		t.Fatal("host allow")
	}
}

func TestServiceFoldersRefreshAndGrantErrors(t *testing.T) {
	root := prepareRoot(t)
	fake := &fakeProvider{folder: Item{ID: "fold1", Name: "Music", Folder: true}}
	svc := openTestService(t, fake, root)
	if !svc.EnabledProvider(ProviderGoogle) || svc.EnabledProvider("dropbox") {
		t.Fatal("enabled")
	}
	connectAlice(t, svc)
	ctx := context.Background()
	folders, err := svc.Folders(ctx, "alice", ProviderGoogle, "")
	if err != nil || len(folders) != 1 {
		t.Fatalf("folders %+v %v", folders, err)
	}
	fake.listErr = errInvalidGrant
	if _, err := svc.Folders(ctx, "alice", ProviderGoogle, ""); !IsInvalidGrant(err) {
		t.Fatalf("grant %v", err)
	}
	rows, _ := svc.List(ctx, "alice")
	if rows[0].Status != StatusReconnect {
		t.Fatalf("reconnect %+v", rows[0])
	}

	connectAlice(t, svc)
	c, err := svc.store.get(ctx, "alice", ProviderGoogle)
	if err != nil {
		t.Fatal(err)
	}
	tok, err := openToken(svc.opt.Key, c.Token)
	if err != nil {
		t.Fatal(err)
	}
	tok.Expiry = time.Now().Add(-time.Hour)
	tok.AccessToken = "stale"
	blob, err := sealToken(svc.opt.Key, tok)
	if err != nil {
		t.Fatal(err)
	}
	if err := svc.store.saveToken(ctx, c.ID, c.Generation, blob); err != nil {
		t.Fatal(err)
	}
	fake.listErr = nil
	if _, err := svc.Folders(ctx, "alice", ProviderGoogle, "child"); err != nil {
		t.Fatal(err)
	}
	got, err := svc.store.get(ctx, "alice", ProviderGoogle)
	if err != nil {
		t.Fatal(err)
	}
	fresh, err := openToken(svc.opt.Key, got.Token)
	if err != nil || fresh.AccessToken != "access" {
		t.Fatalf("refresh writeback %+v %v", fresh, err)
	}
}

func TestImportRateLimitPrivateMissingAndRestart(t *testing.T) {
	root := prepareRoot(t)
	fake := &fakeProvider{
		folder:  Item{ID: "fold1", Name: "Music", Folder: true},
		files:   []Item{{ID: "ok", Name: "song.mp3", Fingerprint: "md5:ok"}},
		bodies:  map[string][]byte{"ok": libraryID3()},
		downErr: errRateLimited,
	}
	svc := openTestService(t, fake, root)
	connectAlice(t, svc)
	ctx := context.Background()
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	rows, _ := svc.List(ctx, "alice")
	if rows[0].Status != StatusImporting {
		t.Fatalf("rate %+v", rows[0])
	}

	fake.downErr = errTransient
	svc.ImportDue(ctx)
	rows, _ = svc.List(ctx, "alice")
	if rows[0].Status != StatusImporting {
		t.Fatalf("transient %+v", rows[0])
	}

	fake.downErr = nil
	if err := os.RemoveAll(filepath.Join(root, "private", "alice")); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	rows, _ = svc.List(ctx, "alice")
	if rows[0].Status != StatusConnected || rows[0].LastError == "" {
		t.Fatalf("missing private %+v", rows[0])
	}

	if err := os.MkdirAll(filepath.Join(root, "private", "alice"), 0o755); err != nil {
		t.Fatal(err)
	}
	fake.files = []Item{
		{ID: "a", Name: "a.mp3", Fingerprint: "md5:a"},
		{ID: "b", Name: "b.mp3", Fingerprint: "md5:b"},
	}
	fake.bodies["a"] = libraryID3()
	fake.bodies["b"] = libraryID3()
	fake.walkHook = func() {
		fake.walkHook = nil
		_ = svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music")
	}
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "a.mp3")); err == nil {
		t.Fatal("generation change published a.mp3")
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "b.mp3")); err == nil {
		t.Fatal("generation change published b.mp3")
	}
	rows, _ = svc.List(ctx, "alice")
	if rows[0].Status != StatusImporting {
		t.Fatalf("aborted pass %+v", rows[0])
	}
	svc.ImportDue(ctx)
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "a.mp3")); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "b.mp3")); err != nil {
		t.Fatal(err)
	}
}

func TestConsumeStateAndRunCancel(t *testing.T) {
	root := prepareRoot(t)
	svc := openTestService(t, &fakeProvider{}, root)
	ctx := context.Background()
	start, err := svc.StartURL(ctx, "alice", ProviderOneDrive)
	if err != nil {
		t.Fatal(err)
	}
	req, _ := http.NewRequest(http.MethodGet, start, nil)
	state := req.URL.Query().Get("state")
	svc.ConsumeState(ctx, state)
	svc.ConsumeState(ctx, "")
	if err := svc.Callback(ctx, "alice", ProviderOneDrive, state, "code"); err != errState {
		t.Fatalf("consumed %v", err)
	}
	runCtx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		svc.Run(runCtx)
		close(done)
	}()
	cancel()
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("run did not stop")
	}
}

func TestAllowedRedirectFollowsProviderHost(t *testing.T) {
	final := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(libraryID3())
	}))
	defer final.Close()
	finalURL, err := url.Parse(final.URL)
	if err != nil {
		t.Fatal(err)
	}
	src := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, "http://www.googleapis.com/id3", http.StatusFound)
	}))
	defer src.Close()
	client := src.Client()
	client.Transport = allowHostTransport{host: "www.googleapis.com", to: finalURL, base: http.DefaultTransport}
	d := &driveProvider{client: client, api: src.URL}
	body, err := d.Download(context.Background(), staticToken("tok"), "f")
	if err != nil {
		t.Fatal(err)
	}
	got, _ := io.ReadAll(body)
	_ = body.Close()
	if string(got[:3]) != "ID3" {
		t.Fatalf("followed %q", got)
	}
}

type allowHostTransport struct {
	host string
	to   *url.URL
	base http.RoundTripper
}

func (t allowHostTransport) RoundTrip(req *http.Request) (*http.Response, error) {
	if req.URL.Hostname() == t.host {
		clone := req.Clone(req.Context())
		u := *clone.URL
		u.Scheme = t.to.Scheme
		u.Host = t.to.Host
		clone.URL = &u
		clone.Host = t.to.Host
		req = clone
	}
	base := t.base
	if base == nil {
		base = http.DefaultTransport
	}
	return base.RoundTrip(req)
}

func TestIsInvalidGrantRetrieveError(t *testing.T) {
	err := &oauth2.RetrieveError{ErrorCode: "invalid_grant"}
	if !isInvalidGrant(err) || !IsInvalidGrant(err) {
		t.Fatal("retrieve")
	}
}

func TestEmptyFolderFingerprintChangeAndCloudDelete(t *testing.T) {
	root := prepareRoot(t)
	fake := &fakeProvider{folder: Item{ID: "fold1", Name: "Music", Folder: true}}
	svc := openTestService(t, fake, root)
	connectAlice(t, svc)
	ctx := context.Background()
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	rows, err := svc.List(ctx, "alice")
	if err != nil || len(rows) != 1 {
		t.Fatalf("empty %+v %v", rows, err)
	}
	if rows[0].Status != StatusConnected || rows[0].Imported != 0 || rows[0].Skipped != 0 || rows[0].Failed != 0 {
		t.Fatalf("empty counts %+v", rows[0])
	}

	fake.files = []Item{{ID: "ok", Name: "song.mp3", Fingerprint: "md5:ok"}}
	fake.bodies = map[string][]byte{"ok": libraryID3()}
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "song.mp3")); err != nil {
		t.Fatal(err)
	}

	fake.files[0].Fingerprint = "md5:changed"
	svc.ImportDue(ctx)
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "song.mp3")); err != nil {
		t.Fatal("old private copy missing")
	}
	matches, err := filepath.Glob(filepath.Join(root, "private", "alice", "song*.mp3"))
	if err != nil || len(matches) != 2 {
		t.Fatalf("fingerprint republish %v %v", matches, err)
	}

	fake.files = nil
	svc.ImportDue(ctx)
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "song.mp3")); err != nil {
		t.Fatal("cloud delete removed private copy")
	}
}

func TestDriveForbiddenDoesNotRequireReconnect(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusForbidden)
	}))
	defer srv.Close()
	d := &driveProvider{client: srv.Client(), api: srv.URL}
	_, err := d.Download(context.Background(), staticToken("tok"), "file1")
	if !errors.Is(err, errTransient) || errors.Is(err, errInvalidGrant) {
		t.Fatalf("403 download %v", err)
	}

	root := prepareRoot(t)
	fake := &fakeProvider{
		folder:  Item{ID: "fold1", Name: "Music", Folder: true},
		downErr: errTransient,
		files:   []Item{{ID: "ok", Name: "song.mp3", Fingerprint: "md5:ok"}},
		bodies:  map[string][]byte{"ok": libraryID3()},
	}
	svc := openTestService(t, fake, root)
	connectAlice(t, svc)
	ctx := context.Background()
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	rows, _ := svc.List(ctx, "alice")
	if rows[0].Status != StatusImporting {
		t.Fatalf("403-equivalent %+v", rows[0])
	}
}

func TestDisconnectDuringImportStopsLaterFiles(t *testing.T) {
	root := prepareRoot(t)
	started := make(chan struct{})
	release := make(chan struct{})
	fake := &fakeProvider{
		folder: Item{ID: "fold1", Name: "Music", Folder: true},
		files: []Item{
			{ID: "a", Name: "a.mp3", Fingerprint: "md5:a"},
			{ID: "b", Name: "b.mp3", Fingerprint: "md5:b"},
		},
		bodies:  map[string][]byte{"b": libraryID3()},
		readers: map[string]io.ReadCloser{"a": &gateBody{started: started, release: release, body: libraryID3()}},
	}
	svc := openTestService(t, fake, root)
	connectAlice(t, svc)
	ctx := context.Background()
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); err != nil {
		t.Fatal(err)
	}
	done := make(chan struct{})
	go func() {
		svc.ImportDue(ctx)
		close(done)
	}()
	select {
	case <-started:
	case <-time.After(2 * time.Second):
		t.Fatal("upload did not start")
	}
	if err := svc.Disconnect(ctx, "alice", ProviderGoogle); err != nil {
		t.Fatal(err)
	}
	close(release)
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("import hung after disconnect")
	}
	rows, err := svc.List(ctx, "alice")
	if err != nil || len(rows) != 0 {
		t.Fatalf("grant after disconnect %+v %v", rows, err)
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "a.mp3")); err != nil {
		t.Fatal("in-flight file missing after disconnect")
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "b.mp3")); err == nil {
		t.Fatal("later file published after disconnect")
	}
}

type gateBody struct {
	started chan struct{}
	release chan struct{}
	body    []byte
	once    sync.Once
	off     int
}

func (g *gateBody) Read(p []byte) (int, error) {
	g.once.Do(func() { close(g.started) })
	<-g.release
	if g.off >= len(g.body) {
		return 0, io.EOF
	}
	n := copy(p, g.body[g.off:])
	g.off += n
	return n, nil
}

func (g *gateBody) Close() error { return nil }

func TestImportContinuesAfterPerFileFailures(t *testing.T) {
	root := prepareRoot(t)
	fake := &fakeProvider{
		folder: Item{ID: "fold1", Name: "Music", Folder: true},
		files: []Item{
			{ID: "slow", Name: "slow.mp3", Fingerprint: "md5:slow"},
			{ID: "gone", Name: "gone.mp3", Fingerprint: "md5:gone"},
			{ID: "ok", Name: "ok.mp3", Fingerprint: "md5:ok"},
		},
		bodies: map[string][]byte{"ok": libraryID3()},
		downErrs: map[string]error{
			"slow": errRateLimited,
			"gone": errNotFolder,
		},
	}
	svc := openTestService(t, fake, root)
	connectAlice(t, svc)
	ctx := context.Background()
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "ok.mp3")); err != nil {
		t.Fatal("later file blocked by earlier download failure")
	}
	rows, _ := svc.List(ctx, "alice")
	if rows[0].Status != StatusImporting || rows[0].Imported != 1 || rows[0].Failed != 1 {
		t.Fatalf("partial %+v", rows[0])
	}

	fake.downErrs = map[string]error{"slow": errTransient}
	svc.ImportDue(ctx)
	rows, _ = svc.List(ctx, "alice")
	if rows[0].Status != StatusImporting {
		t.Fatalf("transient %+v", rows[0])
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "ok.mp3")); err != nil {
		t.Fatal("ledger skip lost published file")
	}
}

func TestImportContinuesAfterStreamError(t *testing.T) {
	root := prepareRoot(t)
	fake := &fakeProvider{
		folder: Item{ID: "fold1", Name: "Music", Folder: true},
		files: []Item{
			{ID: "bad", Name: "bad.mp3", Fingerprint: "md5:bad"},
			{ID: "ok", Name: "ok.mp3", Fingerprint: "md5:ok"},
		},
		bodies:  map[string][]byte{"ok": libraryID3()},
		readers: map[string]io.ReadCloser{"bad": breakBody{}},
	}
	svc := openTestService(t, fake, root)
	connectAlice(t, svc)
	ctx := context.Background()
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "ok.mp3")); err != nil {
		t.Fatal("stream error blocked later file")
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "bad.mp3")); err == nil {
		t.Fatal("broken stream published")
	}
	rows, _ := svc.List(ctx, "alice")
	if rows[0].Status != StatusImporting || rows[0].Imported != 1 {
		t.Fatalf("stream %+v", rows[0])
	}
}

type breakBody struct{}

func (breakBody) Read([]byte) (int, error) { return 0, errors.New("stream broke") }
func (breakBody) Close() error             { return nil }

func TestReconnectDuringImportStopsLaterFiles(t *testing.T) {
	root := prepareRoot(t)
	fake := &fakeProvider{
		folder: Item{ID: "fold1", Name: "Music", Folder: true},
		files: []Item{
			{ID: "a", Name: "a.mp3", Fingerprint: "md5:a"},
			{ID: "b", Name: "b.mp3", Fingerprint: "md5:b"},
		},
		bodies: map[string][]byte{"a": libraryID3(), "b": libraryID3()},
	}
	svc := openTestService(t, fake, root)
	connectAlice(t, svc)
	ctx := context.Background()
	fake.downHook = func(id string) {
		if id == "a" {
			fake.mu.Lock()
			fake.listErr = errInvalidGrant
			fake.mu.Unlock()
			_, _ = svc.Folders(ctx, "alice", ProviderGoogle, "")
		}
	}
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	rows, _ := svc.List(ctx, "alice")
	if rows[0].Status != StatusReconnect {
		t.Fatalf("reconnect overwritten %+v", rows[0])
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "b.mp3")); err == nil {
		t.Fatal("later file published after reconnect")
	}
}

func TestReconnectBumpsGenerationAndRejectsStaleToken(t *testing.T) {
	root := prepareRoot(t)
	svc := openTestService(t, &fakeProvider{}, root)
	connectAlice(t, svc)
	ctx := context.Background()
	before, err := svc.store.get(ctx, "alice", ProviderGoogle)
	if err != nil {
		t.Fatal(err)
	}
	connectAlice(t, svc)
	after, err := svc.store.get(ctx, "alice", ProviderGoogle)
	if err != nil {
		t.Fatal(err)
	}
	if after.Generation <= before.Generation {
		t.Fatalf("generation %d -> %d", before.Generation, after.Generation)
	}
	stale, err := sealToken(svc.opt.Key, &oauth2.Token{AccessToken: "old", RefreshToken: "old-refresh"})
	if err != nil {
		t.Fatal(err)
	}
	if err := svc.store.saveToken(ctx, before.ID, before.Generation, stale); !errors.Is(err, errRestart) {
		t.Fatalf("stale save %v", err)
	}
	got, err := openToken(svc.opt.Key, after.Token)
	if err != nil || got.RefreshToken != "refresh" {
		t.Fatalf("grant overwritten %+v %v", got, err)
	}
}

func TestEmptyWalkDoesNotClobberNewerPick(t *testing.T) {
	root := prepareRoot(t)
	fake := &fakeProvider{folder: Item{ID: "fold1", Name: "Music", Folder: true}}
	svc := openTestService(t, fake, root)
	connectAlice(t, svc)
	ctx := context.Background()
	fake.walkHook = func() {
		fake.walkHook = nil
		fake.mu.Lock()
		fake.folder = Item{ID: "fold2", Name: "Other", Folder: true}
		fake.files = []Item{{ID: "ok", Name: "ok.mp3", Fingerprint: "md5:ok"}}
		fake.bodies = map[string][]byte{"ok": libraryID3()}
		fake.mu.Unlock()
		_ = svc.PickFolder(ctx, "alice", ProviderGoogle, "fold2", "Other")
	}
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	rows, _ := svc.List(ctx, "alice")
	if rows[0].Status != StatusImporting || rows[0].FolderID != "fold2" {
		t.Fatalf("empty walk %+v", rows[0])
	}
	svc.ImportDue(ctx)
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "ok.mp3")); err != nil {
		t.Fatal(err)
	}
}

func TestSniffRenameAndDuplicateBasename(t *testing.T) {
	root := prepareRoot(t)
	fake := &fakeProvider{
		folder: Item{ID: "fold1", Name: "Music", Folder: true},
		files: []Item{
			{ID: "txt", Name: "notes.mp3", Fingerprint: "md5:txt"},
			{ID: "one", Name: "song.mp3", Fingerprint: "md5:one"},
			{ID: "two", Name: "song.mp3", Fingerprint: "md5:two"},
		},
		bodies: map[string][]byte{
			"txt": []byte("not audio"),
			"one": libraryID3(),
			"two": libraryID3(),
		},
	}
	svc := openTestService(t, fake, root)
	connectAlice(t, svc)
	ctx := context.Background()
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "notes.mp3")); err == nil {
		t.Fatal("sniff failure published")
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "song.mp3")); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "song-2.mp3")); err != nil {
		t.Fatal("duplicate basename not renamed")
	}
	rows, _ := svc.List(ctx, "alice")
	if rows[0].Imported != 2 || rows[0].Failed != 1 {
		t.Fatalf("sniff counts %+v", rows[0])
	}

	fake.files = []Item{{ID: "one", Name: "renamed.mp3", Fingerprint: "md5:one"}}
	svc.ImportDue(ctx)
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "renamed.mp3")); err == nil {
		t.Fatal("rename republished")
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "song.mp3")); err != nil {
		t.Fatal("rename dropped old basename")
	}
}

func TestDriveUnauthorizedRefreshesOnce(t *testing.T) {
	var hits int
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits++
		if r.Header.Get("Authorization") != "Bearer fresh" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		if r.URL.Query().Get("alt") == "media" {
			_, _ = w.Write(libraryID3())
			return
		}
		_ = json.NewEncoder(w).Encode(driveList{Files: []driveFile{{ID: "song1", Name: "a.mp3", MimeType: "audio/mpeg", MD5Checksum: "abc"}}})
	}))
	defer srv.Close()
	var forced int
	token := func(_ context.Context, force bool) (string, error) {
		if force {
			forced++
			return "fresh", nil
		}
		return "stale", nil
	}
	d := &driveProvider{client: srv.Client(), api: srv.URL}
	var seen int
	if err := d.WalkFiles(context.Background(), token, "folder1", func(Item) error {
		seen++
		return nil
	}); err != nil || seen != 1 || forced == 0 {
		t.Fatalf("walk retry seen=%d forced=%d err=%v hits=%d", seen, forced, err, hits)
	}
	body, err := d.Download(context.Background(), token, "song1")
	if err != nil {
		t.Fatal(err)
	}
	_ = body.Close()

	dead := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusUnauthorized)
	}))
	defer dead.Close()
	d = &driveProvider{client: dead.Client(), api: dead.URL}
	_, err = d.Download(context.Background(), token, "song1")
	if !errors.Is(err, errUnauthorized) || errors.Is(err, errInvalidGrant) {
		t.Fatalf("repeated 401 %v", err)
	}
}

func TestGraphUnauthorizedRefreshesOnce(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer fresh" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		_ = json.NewEncoder(w).Encode(graphList{Value: []graphItem{}})
	}))
	defer srv.Close()
	g := &graphProvider{client: srv.Client(), api: srv.URL}
	token := func(_ context.Context, force bool) (string, error) {
		if force {
			return "fresh", nil
		}
		return "stale", nil
	}
	if err := g.WalkFiles(context.Background(), token, "root", func(Item) error { return nil }); err != nil {
		t.Fatal(err)
	}
}

func TestProvidersListsConfiguredClients(t *testing.T) {
	root := prepareRoot(t)
	svc := openTestService(t, &fakeProvider{}, root)
	got := svc.Providers()
	if len(got) != 2 || got[0] != ProviderGoogle || got[1] != ProviderOneDrive {
		t.Fatalf("providers %v", got)
	}
}
