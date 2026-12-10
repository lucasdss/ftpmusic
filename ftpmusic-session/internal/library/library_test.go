package library

import (
	"bytes"
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"testing"
	"time"
)

func TestParsePipeline(t *testing.T) {
	steps, err := ParsePipeline("", "")
	if err != nil {
		t.Fatal(err)
	}
	if len(steps) != 2 || steps[0].Kind != "validate" || steps[1].Kind != "publish" {
		t.Fatalf("%+v", steps)
	}

	dir := t.TempDir()
	writeScript(t, dir, "to-opus", "exit 0")
	steps, err = ParsePipeline("validate, script:to-opus, publish", dir)
	if err != nil {
		t.Fatal(err)
	}
	if len(steps) != 3 || steps[1].Script != "to-opus" {
		t.Fatalf("%+v", steps)
	}

	for _, spec := range []string{"publish,validate", "validate", "nope", "validate,script:../x,publish", "validate,script:a/b,publish"} {
		if _, err := ParsePipeline(spec, dir); err == nil {
			t.Fatalf("accepted %q", spec)
		}
	}
	if _, err := ParsePipeline("validate,script:missing,publish", dir); err == nil {
		t.Fatal("accepted missing script")
	}
	if _, err := ParsePipeline("validate,nope,publish", dir); err == nil {
		t.Fatal("accepted unknown step")
	}

	parent := t.TempDir()
	scripts := filepath.Join(parent, "scripts")
	writeScript(t, scripts, "ok", "exit 0")
	writeScript(t, parent, "outside", "exit 0")
	writeScript(t, filepath.Join(scripts, "sub"), "evil", "exit 0")
	if _, err := ParsePipeline("validate,script:../outside,publish", scripts); err == nil {
		t.Fatal("accepted script path escape")
	}
	if _, err := ParsePipeline("validate,script:sub/evil,publish", scripts); err == nil {
		t.Fatal("accepted nested script")
	}
}

func TestUploadRejectsTextAndMissingLibrary(t *testing.T) {
	root := t.TempDir()
	_, err := Upload(context.Background(), opt(root, nil, 1<<20), "alice", "song.mp3", bytes.NewReader(id3()))
	var le *Error
	if !errors.As(err, &le) || le.Code != codePrivateMissing || le.Status != 503 {
		t.Fatalf("%v", err)
	}
	if _, statErr := os.Stat(filepath.Join(root, "private", "alice")); !os.IsNotExist(statErr) {
		t.Fatalf("created private dir: %v", statErr)
	}

	mkPrivate(t, root, "alice")
	_, err = Upload(context.Background(), opt(root, nil, 1<<20), "alice", "note.txt", strings.NewReader("hello"))
	if !errors.As(err, &le) || le.Code != codeUnsupported || le.Status != 400 || le.Step != "" {
		t.Fatalf("%v", err)
	}
	assertEmptyDir(t, filepath.Join(root, "private", "alice"))
}

func TestUploadOversizeRemovesSpool(t *testing.T) {
	root := mkLibrary(t, "alice")
	_, err := Upload(context.Background(), opt(root, nil, 16), "alice", "song.mp3", bytes.NewReader(id3()))
	var le *Error
	if !errors.As(err, &le) || le.Code != codeFileTooLarge || le.Status != 413 {
		t.Fatalf("%v", err)
	}
	assertEmptyDir(t, filepath.Join(root, "private", "alice"))
	entries, err := os.ReadDir(filepath.Join(root, ".spool"))
	if err != nil && !os.IsNotExist(err) {
		t.Fatal(err)
	}
	if len(entries) != 0 {
		t.Fatalf("spool left %v", entries)
	}
}

func TestUploadAndShareHardLink(t *testing.T) {
	root := mkLibrary(t, "alice")
	body := id3()
	got, err := Upload(context.Background(), opt(root, nil, 1<<20), "alice", "song.mp3", bytes.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	if got.Filename != "song.mp3" {
		t.Fatalf("name %s", got.Filename)
	}
	privatePath := filepath.Join(root, "private", "alice", got.Filename)
	onDisk, err := os.ReadFile(privatePath)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(onDisk, body) {
		t.Fatal("bytes differ")
	}
	if nlink(t, privatePath) != 1 {
		t.Fatalf("nlink %d", nlink(t, privatePath))
	}

	shared, err := Share(context.Background(), opt(root, nil, 1<<20), "alice", got.Filename)
	if err != nil {
		t.Fatal(err)
	}
	if !shared.Shared || shared.Filename != "song.mp3" {
		t.Fatalf("%+v", shared)
	}
	publicPath := filepath.Join(root, "public", "shared", "alice", shared.Filename)
	if !sameInode(t, privatePath, publicPath) || nlink(t, privatePath) < 2 {
		t.Fatalf("nlink %d", nlink(t, privatePath))
	}
	again, err := Share(context.Background(), opt(root, nil, 1<<20), "alice", got.Filename)
	if err != nil {
		t.Fatal(err)
	}
	if again.Filename != shared.Filename {
		t.Fatalf("second share %s", again.Filename)
	}
	if err := Unshare(context.Background(), opt(root, nil, 1<<20), "alice", shared.Filename); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(publicPath); !os.IsNotExist(err) {
		t.Fatalf("public remains: %v", err)
	}
	if nlink(t, privatePath) != 1 {
		t.Fatalf("nlink after unshare %d", nlink(t, privatePath))
	}
	left, err := os.ReadFile(privatePath)
	if err != nil || !bytes.Equal(left, body) {
		t.Fatalf("private changed %v", err)
	}
}

func TestUploadCollisionDoesNotOverwrite(t *testing.T) {
	root := mkLibrary(t, "alice")
	first := id3()
	first[10] = 1
	second := id3()
	second[10] = 2
	if _, err := Upload(context.Background(), opt(root, nil, 1<<20), "alice", "song.mp3", bytes.NewReader(first)); err != nil {
		t.Fatal(err)
	}
	got, err := Upload(context.Background(), opt(root, nil, 1<<20), "alice", "song.mp3", bytes.NewReader(second))
	if err != nil {
		t.Fatal(err)
	}
	if got.Filename != "song-2.mp3" {
		t.Fatalf("name %s", got.Filename)
	}
	onDisk, err := os.ReadFile(filepath.Join(root, "private", "alice", "song.mp3"))
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(onDisk, first) {
		t.Fatal("first file overwritten")
	}
}

func TestShareRejectsSymlinkAndUnshareEscape(t *testing.T) {
	root := mkLibrary(t, "alice")
	real := filepath.Join(root, "private", "alice", "song.mp3")
	if err := os.WriteFile(real, id3(), 0o644); err != nil {
		t.Fatal(err)
	}
	link := filepath.Join(root, "private", "alice", "link.mp3")
	if err := os.Symlink(real, link); err != nil {
		t.Fatal(err)
	}
	_, err := Share(context.Background(), opt(root, nil, 1<<20), "alice", "link.mp3")
	var le *Error
	if !errors.As(err, &le) || le.Status != 400 {
		t.Fatalf("%v", err)
	}

	canary := filepath.Join(root, "public", "something")
	if err := os.WriteFile(canary, []byte("canary"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := Unshare(context.Background(), opt(root, nil, 1<<20), "alice", "../something"); err == nil {
		t.Fatal("unshare escaped")
	}
	got, err := os.ReadFile(canary)
	if err != nil || string(got) != "canary" {
		t.Fatalf("canary %q %v", got, err)
	}
}

func TestUploadRejectsUnsafeNames(t *testing.T) {
	root := mkLibrary(t, "alice")
	for _, name := range []string{"../x.mp3", `x/y.mp3`, ".hidden.mp3"} {
		_, err := Upload(context.Background(), opt(root, nil, 1<<20), "alice", name, bytes.NewReader(id3()))
		var le *Error
		if !errors.As(err, &le) || le.Code != codeInvalidFilename {
			t.Fatalf("%s: %v", name, err)
		}
	}
	_, err := Upload(context.Background(), opt(root, nil, 1<<20), "a/b", "song.mp3", bytes.NewReader(id3()))
	var le *Error
	if !errors.As(err, &le) || le.Code != codeInvalidUsername {
		t.Fatalf("%v", err)
	}
	if _, statErr := os.Stat(filepath.Join(root, "private", "a")); !os.IsNotExist(statErr) {
		t.Fatalf("created private/a: %v", statErr)
	}
}

func TestScriptRewritesArtifact(t *testing.T) {
	root := mkLibrary(t, "alice")
	dir := t.TempDir()
	writeScript(t, dir, "to-opus", `
printf 'OPUS-BYTES' > "$FTPMUSIC_UPLOAD_DIR/track.opus"
echo "artifact:track.opus"
`)
	steps := []Step{{Kind: "validate"}, {Kind: "script", Script: "to-opus"}, {Kind: "publish"}}
	got, err := Upload(context.Background(), optDir(root, dir, steps, time.Minute, 1<<20), "alice", "song.mp3", bytes.NewReader(id3()))
	if err != nil {
		t.Fatal(err)
	}
	if got.Filename != "track.opus" {
		t.Fatalf("name %s", got.Filename)
	}
	body, err := os.ReadFile(filepath.Join(root, "private", "alice", got.Filename))
	if err != nil {
		t.Fatal(err)
	}
	if string(body) != "OPUS-BYTES" {
		t.Fatalf("body %q", body)
	}
}

func TestScriptSourceHardLink(t *testing.T) {
	root := mkLibrary(t, "alice")
	public := filepath.Join(root, "public", "catalog", "song.flac")
	if err := os.MkdirAll(filepath.Dir(public), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(public, []byte("PUBLIC-BYTES"), 0o644); err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	writeScript(t, dir, "dedupe", `echo "source:catalog/song.flac"`)
	steps := []Step{{Kind: "validate"}, {Kind: "script", Script: "dedupe"}, {Kind: "publish"}}
	got, err := Upload(context.Background(), optDir(root, dir, steps, time.Minute, 1<<20), "alice", "song.mp3", bytes.NewReader(id3()))
	if err != nil {
		t.Fatal(err)
	}
	privatePath := filepath.Join(root, "private", "alice", got.Filename)
	body, err := os.ReadFile(privatePath)
	if err != nil {
		t.Fatal(err)
	}
	if string(body) != "PUBLIC-BYTES" {
		t.Fatalf("stored upload bytes %q", body)
	}
	if !sameInode(t, public, privatePath) || nlink(t, public) < 2 {
		t.Fatal("not a hard link")
	}
}

func TestScriptSourceEscape(t *testing.T) {
	root := mkLibrary(t, "alice")
	secret := filepath.Join(root, "secret")
	if err := os.WriteFile(secret, []byte("SECRET"), 0o644); err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	writeScript(t, dir, "bad", `echo "source:../secret"`)
	steps := []Step{{Kind: "validate"}, {Kind: "script", Script: "bad"}, {Kind: "publish"}}
	_, err := Upload(context.Background(), optDir(root, dir, steps, time.Minute, 1<<20), "alice", "song.mp3", bytes.NewReader(id3()))
	var le *Error
	if !errors.As(err, &le) || le.Code != codePipelineFailed {
		t.Fatalf("%v", err)
	}
	assertEmptyDir(t, filepath.Join(root, "private", "alice"))
	got, err := os.ReadFile(secret)
	if err != nil || string(got) != "SECRET" {
		t.Fatalf("secret %q %v", got, err)
	}
}

func TestScriptHidesParentEnv(t *testing.T) {
	t.Setenv("ND_PASSWORD", "super-secret")
	root := mkLibrary(t, "alice")
	dir := t.TempDir()
	writeScript(t, dir, "env", `
test "$FTPMUSIC_UPLOAD_USER" = "alice" || exit 1
env | grep -q '^ND_PASSWORD=' && exit 1
exit 0
`)
	steps := []Step{{Kind: "validate"}, {Kind: "script", Script: "env"}, {Kind: "publish"}}
	if _, err := Upload(context.Background(), optDir(root, dir, steps, time.Minute, 1<<20), "alice", "song.mp3", bytes.NewReader(id3())); err != nil {
		t.Fatal(err)
	}
}

func TestScriptFailureAndTimeout(t *testing.T) {
	root := mkLibrary(t, "alice")
	dir := t.TempDir()
	writeScript(t, dir, "boom", "exit 1")
	steps := []Step{{Kind: "validate"}, {Kind: "script", Script: "boom"}, {Kind: "publish"}}
	_, err := Upload(context.Background(), optDir(root, dir, steps, time.Minute, 1<<20), "alice", "song.mp3", bytes.NewReader(id3()))
	var le *Error
	if !errors.As(err, &le) || le.Step != "script:boom" {
		t.Fatalf("%v", err)
	}
	assertEmptyDir(t, filepath.Join(root, "private", "alice"))

	writeScript(t, dir, "slow", "sleep 5")
	steps = []Step{{Kind: "validate"}, {Kind: "script", Script: "slow"}, {Kind: "publish"}}
	_, err = Upload(context.Background(), optDir(root, dir, steps, 200*time.Millisecond, 1<<20), "alice", "song.mp3", bytes.NewReader(id3()))
	if !errors.As(err, &le) || le.Step != "script:slow" {
		t.Fatalf("%v", err)
	}
	assertEmptyDir(t, filepath.Join(root, "private", "alice"))
}

func TestDotDotUsernameDoesNotEscape(t *testing.T) {
	root := mkLibrary(t, "alice")
	keep := filepath.Join(root, "public", "keep.mp3")
	if err := os.WriteFile(keep, id3(), 0o644); err != nil {
		t.Fatal(err)
	}
	planted := filepath.Join(root, "song.mp3")
	if err := os.WriteFile(planted, id3(), 0o644); err != nil {
		t.Fatal(err)
	}
	for _, user := range []string{".", ".."} {
		err := Unshare(context.Background(), opt(root, nil, 1<<20), user, "keep.mp3")
		var le *Error
		if !errors.As(err, &le) || le.Code != codeInvalidUsername {
			t.Fatalf("%s unshare %v", user, err)
		}
		if _, err := Share(context.Background(), opt(root, nil, 1<<20), user, "song.mp3"); !errors.As(err, &le) || le.Code != codeInvalidUsername {
			t.Fatalf("%s share %v", user, err)
		}
	}
	got, err := os.ReadFile(keep)
	if err != nil || !bytes.Equal(got, id3()) {
		t.Fatalf("public file changed %q %v", got, err)
	}
	if _, err := os.Stat(filepath.Join(root, "public", "song.mp3")); !os.IsNotExist(err) {
		t.Fatalf("share wrote into public/: %v", err)
	}
}

func TestSourceDoesNotFollowSymlink(t *testing.T) {
	outside := t.TempDir()
	outsideFile := filepath.Join(outside, "song.flac")
	if err := os.WriteFile(outsideFile, []byte("OUTSIDE"), 0o644); err != nil {
		t.Fatal(err)
	}
	root := t.TempDir()
	if err := os.Symlink(outside, filepath.Join(root, "public")); err != nil {
		t.Fatal(err)
	}
	mkPrivate(t, root, "alice")
	dir := t.TempDir()
	writeScript(t, dir, "bad", `echo "source:song.flac"`)
	steps := []Step{{Kind: "validate"}, {Kind: "script", Script: "bad"}, {Kind: "publish"}}
	_, err := Upload(context.Background(), optDir(root, dir, steps, time.Minute, 1<<20), "alice", "song.mp3", bytes.NewReader(id3()))
	var le *Error
	if !errors.As(err, &le) || le.Code != codePipelineFailed {
		t.Fatalf("%v", err)
	}
	assertEmptyDir(t, filepath.Join(root, "private", "alice"))
	if nlink(t, outsideFile) != 1 {
		t.Fatal("outside file was linked")
	}

	root = mkLibrary(t, "alice")
	if err := os.Symlink(outside, filepath.Join(root, "public", "alias")); err != nil {
		t.Fatal(err)
	}
	writeScript(t, dir, "nested", `echo "source:alias/song.flac"`)
	steps = []Step{{Kind: "validate"}, {Kind: "script", Script: "nested"}, {Kind: "publish"}}
	_, err = Upload(context.Background(), optDir(root, dir, steps, time.Minute, 1<<20), "alice", "song.mp3", bytes.NewReader(id3()))
	if !errors.As(err, &le) || le.Code != codePipelineFailed {
		t.Fatalf("nested %v", err)
	}
	assertEmptyDir(t, filepath.Join(root, "private", "alice"))
	if nlink(t, outsideFile) != 1 {
		t.Fatal("nested symlink was linked")
	}
}

func TestMapLinkErrEXDEV(t *testing.T) {
	err := mapLinkErr(syscall.EXDEV)
	var le *Error
	if !errors.As(err, &le) || le.Code != codeCrossDevice || le.Status != 409 {
		t.Fatalf("%v", err)
	}
}

func opt(root string, steps []Step, max int64) Options {
	if steps == nil {
		steps = []Step{{Kind: "validate"}, {Kind: "publish"}}
	}
	return Options{Root: root, MaxBytes: max, ScriptTimeout: time.Minute, Steps: steps}
}

func optDir(root, scripts string, steps []Step, timeout time.Duration, max int64) Options {
	return Options{Root: root, MaxBytes: max, ScriptsDir: scripts, ScriptTimeout: timeout, Steps: steps}
}

func mkLibrary(t *testing.T, user string) string {
	t.Helper()
	root := t.TempDir()
	if err := os.MkdirAll(filepath.Join(root, "public"), 0o755); err != nil {
		t.Fatal(err)
	}
	mkPrivate(t, root, user)
	return root
}

func mkPrivate(t *testing.T, root, user string) {
	t.Helper()
	if err := os.MkdirAll(filepath.Join(root, "private", user), 0o755); err != nil {
		t.Fatal(err)
	}
}

func writeScript(t *testing.T, dir, name, body string) {
	t.Helper()
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, name)
	if err := os.WriteFile(path, []byte("#!/bin/sh\n"+body+"\n"), 0o755); err != nil {
		t.Fatal(err)
	}
}

func id3() []byte {
	body := make([]byte, 3+128)
	copy(body, "ID3")
	return body
}

func assertEmptyDir(t *testing.T, dir string) {
	t.Helper()
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != 0 {
		t.Fatalf("%s not empty: %v", dir, entries)
	}
}

func nlink(t *testing.T, path string) uint16 {
	t.Helper()
	info, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	st, ok := info.Sys().(*syscall.Stat_t)
	if !ok {
		t.Fatal("stat type")
	}
	return st.Nlink
}

func sameInode(t *testing.T, a, b string) bool {
	t.Helper()
	ai, err := os.Lstat(a)
	if err != nil {
		t.Fatal(err)
	}
	bi, err := os.Lstat(b)
	if err != nil {
		t.Fatal(err)
	}
	if ai.Mode()&os.ModeSymlink != 0 || bi.Mode()&os.ModeSymlink != 0 {
		t.Fatal("symlink is not a hard link")
	}
	return os.SameFile(ai, bi)
}
