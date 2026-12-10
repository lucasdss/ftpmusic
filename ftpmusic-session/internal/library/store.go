package library

import (
	"context"
	"errors"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

var segmentRE = regexp.MustCompile(`^[A-Za-z0-9._-]+$`)

// Options configures one upload or share call.
type Options struct {
	Root          string
	MaxBytes      int64
	ScriptsDir    string
	ScriptTimeout time.Duration
	Steps         []Step
}

// Result is a published private file, or a public hard link.
type Result struct {
	Filename string
	Shared   bool
}

// Upload spools one audio body, runs the pipeline, and links the result into
// private/{username}/. It does not create that directory.
func Upload(ctx context.Context, opt Options, username, clientFilename string, r io.Reader) (Result, error) {
	if strings.TrimSpace(opt.Root) == "" {
		return Result{}, coded(codeUploadDisabled, 501, nil)
	}
	if err := checkUsername(username); err != nil {
		return Result{}, err
	}
	filename, err := cleanBasename(clientFilename)
	if err != nil {
		return Result{}, err
	}
	if _, err := privateDir(opt.Root, username); err != nil {
		return Result{}, err
	}
	steps := opt.Steps
	if len(steps) == 0 {
		steps, err = ParsePipeline("", opt.ScriptsDir)
		if err != nil {
			return Result{}, err
		}
	}
	max := opt.MaxBytes
	if max <= 0 {
		max = 104857600
	}
	spool, artifact, err := writeSpool(opt.Root, filename, r, max)
	if err != nil {
		return Result{}, err
	}
	defer os.RemoveAll(spool)

	published, err := runPipeline(ctx, opt, steps, username, filename, spool, artifact)
	if err != nil {
		return Result{}, err
	}
	return Result{Filename: published}, nil
}

// Share hard-links a private file into public/shared/{username}/.
func Share(ctx context.Context, opt Options, username, filename string) (Result, error) {
	if err := ctx.Err(); err != nil {
		return Result{}, err
	}
	if strings.TrimSpace(opt.Root) == "" {
		return Result{}, coded(codeUploadDisabled, 501, nil)
	}
	if err := checkUsername(username); err != nil {
		return Result{}, err
	}
	name, err := cleanBasename(filename)
	if err != nil {
		return Result{}, err
	}
	dir, err := privateDir(opt.Root, username)
	if err != nil {
		return Result{}, err
	}
	src := filepath.Join(dir, name)
	st, err := os.Lstat(src)
	if err != nil {
		if os.IsNotExist(err) {
			return Result{}, coded(codeNotFound, 404, err)
		}
		return Result{}, coded(codeMisconfigured, 500, err)
	}
	if st.Mode()&os.ModeSymlink != 0 || !st.Mode().IsRegular() {
		return Result{}, coded(codeInvalidFilename, 400, errors.New("not a regular file"))
	}
	shareDir, err := shareDir(opt.Root, username)
	if err != nil {
		return Result{}, err
	}
	linked, err := linkInto(shareDir, name, src)
	if err != nil {
		return Result{}, err
	}
	return Result{Filename: linked, Shared: true}, nil
}

// Unshare removes one name under public/shared/{username}/ and leaves the private file.
func Unshare(ctx context.Context, opt Options, username, filename string) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	if strings.TrimSpace(opt.Root) == "" {
		return coded(codeUploadDisabled, 501, nil)
	}
	if err := checkUsername(username); err != nil {
		return err
	}
	name, err := cleanBasename(filename)
	if err != nil {
		return err
	}
	dir, err := joinSegment(filepath.Join(opt.Root, "public", "shared"), username)
	if err != nil {
		return err
	}
	target := filepath.Join(dir, name)
	rel, err := filepath.Rel(dir, target)
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(os.PathSeparator)) || strings.Contains(rel, string(os.PathSeparator)) {
		return coded(codeInvalidFilename, 400, errors.New("path escapes share dir"))
	}
	st, err := os.Lstat(target)
	if err != nil {
		if os.IsNotExist(err) {
			return coded(codeNotFound, 404, err)
		}
		return coded(codeMisconfigured, 500, err)
	}
	if st.Mode()&os.ModeSymlink != 0 || !st.Mode().IsRegular() {
		return coded(codeInvalidFilename, 400, errors.New("not a regular file"))
	}
	if err := os.Remove(target); err != nil {
		return coded(codeMisconfigured, 500, err)
	}
	return nil
}

// List returns regular-file basenames in the user's share directory.
func List(ctx context.Context, opt Options, username string) ([]string, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if strings.TrimSpace(opt.Root) == "" {
		return nil, coded(codeUploadDisabled, 501, nil)
	}
	if err := checkUsername(username); err != nil {
		return nil, err
	}
	if _, err := privateDir(opt.Root, username); err != nil {
		return nil, err
	}
	dir, err := joinSegment(filepath.Join(opt.Root, "public", "shared"), username)
	if err != nil {
		return nil, err
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		if os.IsNotExist(err) {
			return []string{}, nil
		}
		return nil, coded(codeMisconfigured, 500, err)
	}
	names := make([]string, 0, len(entries))
	for _, entry := range entries {
		info, err := entry.Info()
		if err != nil {
			continue
		}
		if info.Mode()&os.ModeSymlink != 0 || !info.Mode().IsRegular() {
			continue
		}
		names = append(names, entry.Name())
	}
	sort.Strings(names)
	return names, nil
}

func runPipeline(ctx context.Context, opt Options, steps []Step, username, clientName, spool, artifact string) (string, error) {
	cur := artifact
	var source string
	var mime string
	for _, step := range steps {
		if err := ctx.Err(); err != nil {
			return "", err
		}
		switch step.Kind {
		case "validate":
			got, err := sniff(cur)
			if err != nil {
				if errors.Is(err, errNotAudio) || errors.Is(err, errEmptyFile) {
					return "", mediaRejected(err)
				}
				return "", coded(codeMisconfigured, 500, err)
			}
			mime = got
		case "script":
			out, err := runScript(ctx, opt, step, username, clientName, mime, spool, cur)
			if err != nil {
				return "", err
			}
			if out.artifact != "" {
				cur = out.artifact
				clientName = filepath.Base(out.artifact)
			}
			if out.source != "" {
				source = out.source
			}
		case "publish":
			return publish(opt.Root, username, clientName, cur, source)
		default:
			return "", stepFailed(step.Kind, errors.New("unknown step"))
		}
	}
	return "", stepFailed("publish", errors.New("publish missing"))
}

func publish(root, username, name, artifact, source string) (string, error) {
	dir, err := privateDir(root, username)
	if err != nil {
		return "", err
	}
	if source != "" {
		return linkFromPublic(root, source, dir, name)
	}
	src := artifact
	st, err := os.Lstat(src)
	if err != nil {
		return "", coded(codeMisconfigured, 500, err)
	}
	if st.Mode()&os.ModeSymlink != 0 || !st.Mode().IsRegular() {
		return "", coded(codeInvalidFilename, 400, errors.New("publish source is not a regular file"))
	}
	return linkInto(dir, name, src)
}

func privateDir(root, username string) (string, error) {
	dir, err := joinSegment(filepath.Join(root, "private"), username)
	if err != nil {
		return "", err
	}
	st, err := os.Lstat(dir)
	if err != nil {
		if os.IsNotExist(err) {
			return "", coded(codePrivateMissing, 503, err)
		}
		return "", coded(codeMisconfigured, 500, err)
	}
	if st.Mode()&os.ModeSymlink != 0 || !st.IsDir() {
		return "", coded(codeMisconfigured, 500, errors.New("private library is not a directory"))
	}
	return dir, nil
}

func shareDir(root, username string) (string, error) {
	public := filepath.Join(root, "public")
	st, err := os.Lstat(public)
	if err != nil {
		if os.IsNotExist(err) {
			return "", coded(codeMisconfigured, 500, err)
		}
		return "", coded(codeMisconfigured, 500, err)
	}
	if st.Mode()&os.ModeSymlink != 0 || !st.IsDir() {
		return "", coded(codeMisconfigured, 500, errors.New("public library is not a directory"))
	}
	dir, err := joinSegment(filepath.Join(public, "shared"), username)
	if err != nil {
		return "", err
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return "", coded(codeMisconfigured, 500, err)
	}
	return dir, nil
}

func linkInto(dir, preferred, src string) (string, error) {
	destfd, err := unix.Open(dir, unix.O_RDONLY|unix.O_NOFOLLOW|unix.O_DIRECTORY, 0)
	if err != nil {
		return "", coded(codeMisconfigured, 500, err)
	}
	defer unix.Close(destfd)
	if name, ok := findSameInode(dir, src); ok {
		return name, nil
	}
	ext := filepath.Ext(preferred)
	stem := strings.TrimSuffix(preferred, ext)
	var last error
	for n := 1; n <= 100; n++ {
		name := preferred
		if n > 1 {
			name = stem + "-" + itoa(n) + ext
		}
		dest := filepath.Join(dir, name)
		err := unix.Linkat(unix.AT_FDCWD, src, destfd, name, 0)
		if err == nil {
			if err := ensureRegular(destfd, name); err != nil {
				return "", err
			}
			return name, nil
		}
		last = err
		if errors.Is(err, os.ErrExist) {
			if same, sameErr := sameFile(src, dest); sameErr == nil && same {
				return name, nil
			}
			continue
		}
		if mapped := mapLinkErr(err); mapped != err {
			return "", mapped
		}
		return "", coded(codeMisconfigured, 500, err)
	}
	return "", coded(codeMisconfigured, 500, last)
}

func linkFromPublic(root, rel, destDir, preferred string) (string, error) {
	parent, final, st, err := openPublicFile(filepath.Join(root, "public"), rel)
	if err != nil {
		return "", err
	}
	defer unix.Close(parent)
	if name, ok := findSameDevIno(destDir, st); ok {
		return name, nil
	}
	destfd, err := unix.Open(destDir, unix.O_RDONLY|unix.O_NOFOLLOW|unix.O_DIRECTORY, 0)
	if err != nil {
		return "", coded(codeMisconfigured, 500, err)
	}
	defer unix.Close(destfd)

	ext := filepath.Ext(preferred)
	stem := strings.TrimSuffix(preferred, ext)
	var last error
	for n := 1; n <= 100; n++ {
		name := preferred
		if n > 1 {
			name = stem + "-" + itoa(n) + ext
		}
		err := unix.Linkat(parent, final, destfd, name, 0)
		if err == nil {
			if err := ensureRegular(destfd, name); err != nil {
				return "", err
			}
			return name, nil
		}
		last = err
		if errors.Is(err, os.ErrExist) {
			if sameDevIno(st, filepath.Join(destDir, name)) {
				return name, nil
			}
			continue
		}
		if mapped := mapLinkErr(err); mapped != err {
			return "", mapped
		}
		return "", coded(codeMisconfigured, 500, err)
	}
	return "", coded(codeMisconfigured, 500, last)
}

func findSameDevIno(dir string, st unix.Stat_t) (string, bool) {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return "", false
	}
	for _, entry := range entries {
		if sameDevIno(st, filepath.Join(dir, entry.Name())) {
			return entry.Name(), true
		}
	}
	return "", false
}

func sameDevIno(st unix.Stat_t, path string) bool {
	info, err := os.Lstat(path)
	if err != nil || info.Mode()&os.ModeSymlink != 0 || !info.Mode().IsRegular() {
		return false
	}
	sys, ok := info.Sys().(*syscall.Stat_t)
	if !ok {
		return false
	}
	return uint64(sys.Ino) == uint64(st.Ino) && int64(sys.Dev) == int64(st.Dev)
}

func ensureRegular(dirfd int, name string) error {
	fd, err := unix.Openat(dirfd, name, unix.O_RDONLY|unix.O_NOFOLLOW, 0)
	if err != nil {
		_ = unix.Unlinkat(dirfd, name, 0)
		return coded(codeInvalidFilename, 400, err)
	}
	var st unix.Stat_t
	ferr := unix.Fstat(fd, &st)
	unix.Close(fd)
	if ferr != nil || st.Mode&unix.S_IFMT != unix.S_IFREG {
		_ = unix.Unlinkat(dirfd, name, 0)
		if ferr != nil {
			return coded(codeMisconfigured, 500, ferr)
		}
		return coded(codeInvalidFilename, 400, errors.New("linked name is not a regular file"))
	}
	return nil
}

func mapLinkErr(err error) error {
	if err == nil {
		return nil
	}
	if errors.Is(err, syscall.EXDEV) {
		return coded(codeCrossDevice, 409, err)
	}
	return err
}

func findSameInode(dir, src string) (string, bool) {
	srcInfo, err := os.Lstat(src)
	if err != nil {
		return "", false
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		return "", false
	}
	for _, entry := range entries {
		info, err := entry.Info()
		if err != nil || info.Mode()&os.ModeSymlink != 0 || !info.Mode().IsRegular() {
			continue
		}
		if os.SameFile(srcInfo, info) {
			return entry.Name(), true
		}
	}
	return "", false
}

func sameFile(a, b string) (bool, error) {
	ai, err := os.Lstat(a)
	if err != nil {
		return false, err
	}
	bi, err := os.Lstat(b)
	if err != nil {
		return false, err
	}
	return os.SameFile(ai, bi), nil
}

func writeSpool(root, filename string, r io.Reader, max int64) (string, string, error) {
	parent := filepath.Join(root, ".spool")
	if err := os.MkdirAll(parent, 0o700); err != nil {
		return "", "", coded(codeMisconfigured, 500, err)
	}
	dir, err := os.MkdirTemp(parent, "up-")
	if err != nil {
		return "", "", coded(codeMisconfigured, 500, err)
	}
	ext := filepath.Ext(filename)
	artifact := filepath.Join(dir, "payload"+ext)
	f, err := os.OpenFile(artifact, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
	if err != nil {
		_ = os.RemoveAll(dir)
		return "", "", coded(codeMisconfigured, 500, err)
	}
	n, copyErr := io.Copy(f, io.LimitReader(r, max+1))
	closeErr := f.Close()
	if copyErr != nil {
		_ = os.RemoveAll(dir)
		return "", "", coded(codeMisconfigured, 500, copyErr)
	}
	if closeErr != nil {
		_ = os.RemoveAll(dir)
		return "", "", coded(codeMisconfigured, 500, closeErr)
	}
	if n > max {
		_ = os.RemoveAll(dir)
		return "", "", coded(codeFileTooLarge, 413, nil)
	}
	return dir, artifact, nil
}

func checkUsername(username string) error {
	if !safeSegment(username) {
		return coded(codeInvalidUsername, 400, errors.New("username is not a safe path segment"))
	}
	return nil
}

func joinSegment(parent, name string) (string, error) {
	if !safeSegment(name) {
		return "", coded(codeInvalidUsername, 400, errors.New("username is not a safe path segment"))
	}
	dir := filepath.Join(parent, name)
	rel, err := filepath.Rel(parent, dir)
	if err != nil || rel != name {
		return "", coded(codeInvalidUsername, 400, errors.New("username escapes"))
	}
	return dir, nil
}

func safeSegment(name string) bool {
	return name != "." && name != ".." && segmentRE.MatchString(name)
}

func cleanBasename(name string) (string, error) {
	if strings.ContainsAny(name, "/\\\x00") || strings.Contains(name, "..") {
		return "", coded(codeInvalidFilename, 400, errors.New("unsafe filename"))
	}
	base := filepath.Base(name)
	if base != name || base == "" || base == "." || base == ".." || strings.HasPrefix(base, ".") {
		return "", coded(codeInvalidFilename, 400, errors.New("unsafe filename"))
	}
	return base, nil
}

func itoa(n int) string {
	if n == 0 {
		return "0"
	}
	var buf [16]byte
	i := len(buf)
	for n > 0 {
		i--
		buf[i] = byte('0' + n%10)
		n /= 10
	}
	return string(buf[i:])
}
