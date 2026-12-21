package cloud

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/library"
	"golang.org/x/oauth2"
)

func TestParseKeyAndSeal(t *testing.T) {
	hexKey := strings.Repeat("ab", 32)
	key, err := ParseKey(hexKey)
	if err != nil || len(key) != 32 {
		t.Fatalf("hex key: %v %d", err, len(key))
	}
	if _, err := ParseKey("short"); err == nil {
		t.Fatal("short key accepted")
	}
	blob, err := seal(key, []byte("refresh-secret"))
	if err != nil {
		t.Fatal(err)
	}
	if bytes.Contains(blob, []byte("refresh-secret")) {
		t.Fatal("ciphertext contains plaintext")
	}
	plain, err := openSeal(key, blob)
	if err != nil || string(plain) != "refresh-secret" {
		t.Fatalf("open %q %v", plain, err)
	}
	other, _ := ParseKey(strings.Repeat("cd", 32))
	if _, err := openSeal(other, blob); err == nil {
		t.Fatal("wrong key opened token")
	}
}

func TestValidIDRejectsPaths(t *testing.T) {
	for _, id := range []string{"", "..", "a/b", "https://x", "foo/../bar", "id with space"} {
		if ValidID(id) {
			t.Fatalf("accepted %q", id)
		}
	}
	if !ValidID(".hidden") {
		t.Fatal("leading dot rejected")
	}
	if !ValidID("abc_DEF-1.2!=x") {
		t.Fatal("opaque id rejected")
	}
	if parent, ok := parentID(""); !ok || parent != "root" {
		t.Fatalf("empty parent %q %v", parent, ok)
	}
	if _, ok := parentID("../x"); ok {
		t.Fatal("path parent accepted")
	}
}

func TestOAuthStateSingleUseAndExpiry(t *testing.T) {
	st, err := openStore(filepath.Join(t.TempDir(), "cloud.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = st.Close() }()
	ctx := context.Background()
	if err := st.putState(ctx, oauthState{
		State: "s1", Username: "alice", Provider: ProviderGoogle, Verifier: "v",
		ExpiresAt: time.Now().Add(time.Minute),
	}); err != nil {
		t.Fatal(err)
	}
	got, err := st.takeState(ctx, "s1")
	if err != nil || got.Username != "alice" || got.Verifier != "v" {
		t.Fatalf("take %+v %v", got, err)
	}
	if _, err := st.takeState(ctx, "s1"); err != errState {
		t.Fatalf("reuse %v", err)
	}
	if err := st.putState(ctx, oauthState{
		State: "old", Username: "alice", Provider: ProviderGoogle, Verifier: "v",
		ExpiresAt: time.Now().Add(-time.Second),
	}); err != nil {
		t.Fatal(err)
	}
	if _, err := st.takeState(ctx, "old"); err != errState {
		t.Fatalf("expired %v", err)
	}
	if _, err := st.takeState(ctx, "old"); err != errState {
		t.Fatalf("expired reuse %v", err)
	}
	if err := st.putState(ctx, oauthState{
		State: "race", Username: "alice", Provider: ProviderGoogle, Verifier: "v",
		ExpiresAt: time.Now().Add(time.Minute),
	}); err != nil {
		t.Fatal(err)
	}
	var wg sync.WaitGroup
	results := make(chan error, 2)
	for i := 0; i < 2; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			_, takeErr := st.takeState(ctx, "race")
			results <- takeErr
		}()
	}
	wg.Wait()
	close(results)
	var ok, bad int
	for err := range results {
		switch err {
		case nil:
			ok++
		case errState:
			bad++
		default:
			t.Fatalf("take race %v", err)
		}
	}
	if ok != 1 || bad != 1 {
		t.Fatalf("single-use race ok=%d bad=%d", ok, bad)
	}
}

func TestFingerprintsPreferContentHash(t *testing.T) {
	if got := fingerprintGoogle("m", "s", "9", "t"); got != "md5:m" {
		t.Fatalf("google md5 %s", got)
	}
	if got := fingerprintGoogle("", "s", "9", "t"); got != "sha256:s" {
		t.Fatalf("google sha %s", got)
	}
	if got := fingerprintGoogle("", "", "9", "t"); got != "meta:9:t" {
		t.Fatalf("google meta %s", got)
	}
	if got := fingerprintOneDrive("s", "q", "c"); got != "sha256:s" {
		t.Fatalf("onedrive sha %s", got)
	}
	if got := fingerprintOneDrive("", "q", "c"); got != "xor:q" {
		t.Fatalf("onedrive xor %s", got)
	}
	if got := fingerprintOneDrive("", "", "c"); got != "ctag:c" {
		t.Fatalf("onedrive ctag %s", got)
	}
}

func TestDrivePaginationAndGoogleDocsSkip(t *testing.T) {
	var pages []string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		parent := r.URL.Query().Get("q")
		if strings.Contains(parent, "'dir1'") {
			pages = append(pages, "nested")
			_ = json.NewEncoder(w).Encode(driveList{
				Files: []driveFile{{ID: "song2", Name: "b.mp3", MimeType: "audio/mpeg", SHA256Checksum: "zz", Size: "4"}},
			})
			return
		}
		if r.URL.Query().Get("pageToken") == "" {
			pages = append(pages, "1")
			_ = json.NewEncoder(w).Encode(driveList{
				NextPageToken: "p2",
				Files: []driveFile{
					{ID: "doc1", Name: "Notes", MimeType: "application/vnd.google-apps.document"},
					{ID: "dir1", Name: "Nested", MimeType: "application/vnd.google-apps.folder"},
				},
			})
			return
		}
		pages = append(pages, "2")
		_ = json.NewEncoder(w).Encode(driveList{
			Files: []driveFile{{ID: "song1", Name: "a.mp3", MimeType: "audio/mpeg", MD5Checksum: "abc", Size: "4"}},
		})
	}))
	defer srv.Close()
	d := &driveProvider{client: srv.Client(), api: srv.URL}
	var seen []Item
	if err := d.WalkFiles(context.Background(), staticToken("tok"), "folder1", func(it Item) error {
		seen = append(seen, it)
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	if strings.Join(pages, ",") != "1,2,nested" {
		t.Fatalf("pages %v", pages)
	}
	var skipped, audio, nested bool
	for _, it := range seen {
		if it.ID == "doc1" && it.Skip {
			skipped = true
		}
		if it.ID == "song1" && it.Fingerprint == "md5:abc" {
			audio = true
		}
		if it.ID == "song2" && it.Fingerprint == "sha256:zz" {
			nested = true
		}
	}
	if !skipped || !audio || !nested {
		t.Fatalf("seen %+v pages %v", seen, pages)
	}
}

func TestGraphNextLinkHostRejected(t *testing.T) {
	var stolen int
	evil := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		stolen++
		_ = json.NewEncoder(w).Encode(graphList{Value: []graphItem{}})
	}))
	defer evil.Close()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(graphList{
			NextLink: evil.URL + "/steal",
			Value:    []graphItem{},
		})
	}))
	defer srv.Close()
	g := &graphProvider{client: srv.Client(), api: srv.URL}
	err := g.WalkFiles(context.Background(), staticToken("tok"), "folder1", func(Item) error { return nil })
	if !errors.Is(err, errTransient) {
		t.Fatalf("nextLink %v", err)
	}
	if stolen != 0 {
		t.Fatalf("evil nextLink fetched %d", stolen)
	}
}

func TestDownloadRedirectHostRejected(t *testing.T) {
	evil := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte("nope"))
	}))
	defer evil.Close()
	src := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, evil.URL+"/file", http.StatusFound)
	}))
	defer src.Close()
	d := &driveProvider{client: src.Client(), api: src.URL}
	_, err := d.Download(context.Background(), staticToken("tok"), "file1")
	if err == nil {
		t.Fatal("off-allowlist redirect followed")
	}
}

type fakeProvider struct {
	mu       sync.Mutex
	files    []Item
	bodies   map[string][]byte
	folder   Item
	listErr  error
	downErr  error
	downErrs map[string]error
	readers  map[string]io.ReadCloser
	walkHook func()
	downHook func(string)
	walked   []string
	revokes  int
}

func staticToken(tok string) TokenFunc {
	return func(context.Context, bool) (string, error) { return tok, nil }
}

func (f *fakeProvider) ListFolders(ctx context.Context, token TokenFunc, _ string) ([]Item, error) {
	if err := useToken(ctx, token); err != nil {
		return nil, err
	}
	return []Item{{ID: "child", Name: "Albums", Folder: true}}, f.listErr
}

func (f *fakeProvider) Folder(ctx context.Context, token TokenFunc, id string) (Item, error) {
	if err := useToken(ctx, token); err != nil {
		return Item{}, err
	}
	if f.folder.ID == "" {
		return Item{ID: id, Name: "Music", Folder: true}, nil
	}
	if id != f.folder.ID && id != "root" {
		return Item{}, errNotFolder
	}
	return f.folder, nil
}

func (f *fakeProvider) WalkFiles(ctx context.Context, token TokenFunc, folderID string, fn func(Item) error) error {
	if err := useToken(ctx, token); err != nil {
		return err
	}
	f.mu.Lock()
	want := f.folder.ID
	files := append([]Item(nil), f.files...)
	hook := f.walkHook
	f.walked = append(f.walked, folderID)
	f.mu.Unlock()
	if hook != nil {
		hook()
	}
	if want != "" && folderID != want {
		return nil
	}
	for _, it := range files {
		if err := fn(it); err != nil {
			return err
		}
	}
	return nil
}

func useToken(ctx context.Context, token TokenFunc) error {
	if token == nil {
		return nil
	}
	_, err := token(ctx, false)
	return err
}

func (f *fakeProvider) Download(ctx context.Context, token TokenFunc, id string) (io.ReadCloser, error) {
	if err := useToken(ctx, token); err != nil {
		return nil, err
	}
	f.mu.Lock()
	hook := f.downHook
	err := f.downErr
	if f.downErrs != nil && f.downErrs[id] != nil {
		err = f.downErrs[id]
	}
	body := f.bodies[id]
	reader := f.readers[id]
	f.mu.Unlock()
	if hook != nil {
		hook(id)
	}
	if err != nil {
		return nil, err
	}
	if reader != nil {
		return reader, nil
	}
	return io.NopCloser(bytes.NewReader(body)), nil
}

func (f *fakeProvider) Revoke(context.Context, string) error {
	f.mu.Lock()
	f.revokes++
	f.mu.Unlock()
	return nil
}

func testKey() []byte { return bytes.Repeat([]byte{7}, 32) }

func libraryID3() []byte {
	body := make([]byte, 3+32)
	copy(body, "ID3")
	return body
}

func prepareRoot(t *testing.T) string {
	t.Helper()
	root := t.TempDir()
	if err := os.MkdirAll(filepath.Join(root, "private", "alice"), 0o755); err != nil {
		t.Fatal(err)
	}
	return root
}

func openTestService(t *testing.T, fake Provider, root string) *Service {
	t.Helper()
	tokenSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, `{"access_token":"access","refresh_token":"refresh","token_type":"Bearer","expires_in":3600}`)
	}))
	t.Cleanup(tokenSrv.Close)
	svc, err := Open(Options{
		DBPath:        filepath.Join(t.TempDir(), "cloud.db"),
		Key:           testKey(),
		PublicBaseURL: "https://music.example.com",
		Google:        Client{ID: "gid", Secret: "gsecret"},
		OneDrive:      Client{ID: "oid", Secret: "osecret"},
		Library: library.Options{
			Root:     root,
			MaxBytes: 64,
		},
		HTTPClient: tokenSrv.Client(),
		Providers:  map[string]Provider{ProviderGoogle: fake, ProviderOneDrive: fake},
		GoogleEndpoint: oauth2.Endpoint{
			AuthURL:  "https://accounts.example/auth",
			TokenURL: tokenSrv.URL,
		},
		OneDriveEndpoint: oauth2.Endpoint{
			AuthURL:  "https://login.example/auth",
			TokenURL: tokenSrv.URL,
		},
		GoogleRevokeURL: tokenSrv.URL,
	})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = svc.Close() })
	return svc
}

func connectAlice(t *testing.T, svc *Service) {
	t.Helper()
	ctx := context.Background()
	start, err := svc.StartURL(ctx, "alice", ProviderGoogle)
	if err != nil {
		t.Fatal(err)
	}
	u, err := http.NewRequest(http.MethodGet, start, nil)
	if err != nil {
		t.Fatal(err)
	}
	q := u.URL.Query()
	if q.Get("code_challenge") == "" || q.Get("access_type") != "offline" || q.Get("prompt") != "consent" {
		t.Fatalf("authorize url %s", start)
	}
	if q.Get("redirect_uri") != "https://music.example.com/rest/ext/library/cloud/google/callback" {
		t.Fatalf("redirect %q", q.Get("redirect_uri"))
	}
	if !strings.Contains(q.Get("scope"), "https://www.googleapis.com/auth/drive.readonly") {
		t.Fatalf("scope %q", q.Get("scope"))
	}
	state := u.URL.Query().Get("state")
	if err := svc.Callback(ctx, "alice", ProviderGoogle, state, "code"); err != nil {
		t.Fatal(err)
	}
}

func TestOAuthStateCapAndExpirySweep(t *testing.T) {
	root := prepareRoot(t)
	svc := openTestService(t, &fakeProvider{}, root)
	ctx := context.Background()
	for i := 0; i < maxOAuthStates; i++ {
		if _, err := svc.StartURL(ctx, "alice", ProviderGoogle); err != nil {
			t.Fatalf("start %d: %v", i, err)
		}
	}
	if _, err := svc.StartURL(ctx, "alice", ProviderGoogle); !errors.Is(err, errStateLimit) {
		t.Fatalf("ninth start %v", err)
	}
	if _, err := svc.StartURL(ctx, "bob", ProviderGoogle); err != nil {
		t.Fatalf("other user blocked: %v", err)
	}
	past := time.Now().Add(-time.Second).UTC().Format(time.RFC3339Nano)
	if _, err := svc.store.db.ExecContext(ctx, `UPDATE oauth_states SET expires_at = ? WHERE username = ?`, past, "alice"); err != nil {
		t.Fatal(err)
	}
	if _, err := svc.StartURL(ctx, "alice", ProviderGoogle); err != nil {
		t.Fatalf("start after expiry: %v", err)
	}
	n, err := svc.store.countStates(ctx, "alice")
	if err != nil || n != 1 {
		t.Fatalf("expired states left %d %v", n, err)
	}
}

func TestCallbackBindAndMissingRefresh(t *testing.T) {
	root := prepareRoot(t)
	svc := openTestService(t, &fakeProvider{}, root)
	ctx := context.Background()
	start, err := svc.StartURL(ctx, "alice", ProviderGoogle)
	if err != nil {
		t.Fatal(err)
	}
	req, _ := http.NewRequest(http.MethodGet, start, nil)
	state := req.URL.Query().Get("state")
	if err := svc.Callback(ctx, "bob", ProviderGoogle, state, "code"); err != errBind {
		t.Fatalf("mismatch %v", err)
	}
	if err := svc.Callback(ctx, "alice", ProviderGoogle, state, "code"); err != errState {
		t.Fatalf("consumed mismatch still usable: %v", err)
	}

	deny := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, `{"access_token":"access","token_type":"Bearer","expires_in":3600}`)
	}))
	defer deny.Close()
	svc.oauth[ProviderGoogle].Endpoint.TokenURL = deny.URL
	svc.client = deny.Client()
	start, err = svc.StartURL(ctx, "alice", ProviderGoogle)
	if err != nil {
		t.Fatal(err)
	}
	req, _ = http.NewRequest(http.MethodGet, start, nil)
	if err := svc.Callback(ctx, "alice", ProviderGoogle, req.URL.Query().Get("state"), "code"); err == nil {
		t.Fatal("missing refresh stored")
	}
	rows, err := svc.List(ctx, "alice")
	if err != nil || len(rows) != 0 {
		t.Fatalf("grant after missing refresh %+v %v", rows, err)
	}
}

func TestImportSkipPublishLedgerAndReplace(t *testing.T) {
	root := prepareRoot(t)
	fake := &fakeProvider{
		folder: Item{ID: "fold1", Name: "Music", Folder: true},
		files: []Item{
			{ID: "skip", Name: "Notes", Skip: true},
			{ID: "bad", Name: "../x.mp3", Fingerprint: "md5:bad"},
			{ID: "big", Name: "big.mp3", Fingerprint: "md5:big"},
			{ID: "ok", Name: "song.mp3", Fingerprint: "md5:ok"},
		},
		bodies: map[string][]byte{
			"bad": libraryID3(),
			"big": append(libraryID3(), bytes.Repeat([]byte("x"), 80)...),
			"ok":  libraryID3(),
		},
	}
	svc := openTestService(t, fake, root)
	connectAlice(t, svc)
	ctx := context.Background()
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	rows, err := svc.List(ctx, "alice")
	if err != nil || len(rows) != 1 {
		t.Fatalf("list %+v %v", rows, err)
	}
	got := rows[0]
	if got.Imported != 1 || got.Skipped != 1 || got.Failed != 2 || got.Status != StatusConnected {
		t.Fatalf("counts %+v", got)
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "song.mp3")); err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"../x.mp3", "x.mp3", "big.mp3", "Notes"} {
		if _, err := os.Stat(filepath.Join(root, "private", "alice", name)); err == nil {
			t.Fatalf("rejected file published %s", name)
		}
	}
	svc.ImportDue(ctx)
	rows, _ = svc.List(ctx, "alice")
	if rows[0].Imported != 0 || rows[0].Skipped != 2 || rows[0].Failed != 2 || rows[0].Status != StatusConnected {
		t.Fatalf("second pass %+v", rows[0])
	}
	matches, err := filepath.Glob(filepath.Join(root, "private", "alice", "song*.mp3"))
	if err != nil || len(matches) != 1 {
		t.Fatalf("ledger skip republished %v %v", matches, err)
	}
	var ledger int
	if err := svc.store.db.QueryRow(`SELECT COUNT(*) FROM ingest_ledger`).Scan(&ledger); err != nil || ledger != 1 {
		t.Fatalf("ledger after skip %d %v", ledger, err)
	}
	fake.mu.Lock()
	fake.folder = Item{ID: "fold2", Name: "Other", Folder: true}
	fake.files = []Item{{ID: "ok2", Name: "two.mp3", Fingerprint: "md5:two"}}
	fake.bodies["ok2"] = libraryID3()
	fake.mu.Unlock()
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold2", "Other"); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "two.mp3")); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "song.mp3")); err != nil {
		t.Fatal("folder replace deleted the prior private copy")
	}
	rows, _ = svc.List(ctx, "alice")
	if rows[0].FolderName != "Other" || rows[0].FolderID != "fold2" || rows[0].Imported != 1 {
		t.Fatalf("replace %+v", rows[0])
	}
	fake.mu.Lock()
	walked := append([]string(nil), fake.walked...)
	fake.mu.Unlock()
	if len(walked) == 0 || walked[len(walked)-1] != "fold2" {
		t.Fatalf("worker walked %v", walked)
	}
}

func TestInvalidGrantStopsImport(t *testing.T) {
	root := prepareRoot(t)
	fake := &fakeProvider{
		folder:  Item{ID: "fold1", Name: "Music", Folder: true},
		downErr: errInvalidGrant,
		files:   []Item{{ID: "ok", Name: "song.mp3", Fingerprint: "md5:ok"}},
		bodies:  map[string][]byte{"ok": libraryID3()},
	}
	svc := openTestService(t, fake, root)
	connectAlice(t, svc)
	ctx := context.Background()
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", ""); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	rows, _ := svc.List(ctx, "alice")
	if rows[0].Status != StatusReconnect {
		t.Fatalf("status %+v", rows[0])
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "song.mp3")); err == nil {
		t.Fatal("invalid grant published")
	}
	fake.downErr = nil
	svc.ImportDue(ctx)
	rows, _ = svc.List(ctx, "alice")
	if rows[0].Status != StatusReconnect {
		t.Fatalf("second pass %+v", rows[0])
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "song.mp3")); err == nil {
		t.Fatal("reconnectRequired imported")
	}
}

func TestDisconnectRemovesGrant(t *testing.T) {
	root := prepareRoot(t)
	fake := &fakeProvider{
		folder: Item{ID: "fold1", Name: "Music", Folder: true},
		files:  []Item{{ID: "ok", Name: "song.mp3", Fingerprint: "md5:ok"}},
		bodies: map[string][]byte{"ok": libraryID3()},
	}
	svc := openTestService(t, fake, root)
	connectAlice(t, svc)
	ctx := context.Background()
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); err != nil {
		t.Fatal(err)
	}
	svc.ImportDue(ctx)
	var ledger int
	if err := svc.store.db.QueryRow(`SELECT COUNT(*) FROM ingest_ledger`).Scan(&ledger); err != nil || ledger != 1 {
		t.Fatalf("ledger before disconnect %d %v", ledger, err)
	}
	if err := svc.Disconnect(ctx, "alice", ProviderGoogle); err != nil {
		t.Fatal(err)
	}
	if fake.revokes != 1 {
		t.Fatalf("revoke calls %d", fake.revokes)
	}
	if err := svc.store.db.QueryRow(`SELECT COUNT(*) FROM ingest_ledger`).Scan(&ledger); err != nil || ledger != 0 {
		t.Fatalf("ledger after disconnect %d %v", ledger, err)
	}
	if _, err := os.Stat(filepath.Join(root, "private", "alice", "song.mp3")); err != nil {
		t.Fatal("disconnect deleted private copy")
	}
	rows, err := svc.List(ctx, "alice")
	if err != nil || len(rows) != 0 {
		t.Fatalf("after disconnect %+v %v", rows, err)
	}
	if err := svc.PickFolder(ctx, "alice", ProviderGoogle, "fold1", "Music"); !IsNotConnected(err) {
		t.Fatalf("pick after disconnect %v", err)
	}
}

func TestFoldersRejectOpaqueParent(t *testing.T) {
	root := prepareRoot(t)
	svc := openTestService(t, &fakeProvider{}, root)
	connectAlice(t, svc)
	_, err := svc.Folders(context.Background(), "alice", ProviderGoogle, "https://evil")
	if !IsNotFolder(err) {
		t.Fatalf("parent %v", err)
	}
}
