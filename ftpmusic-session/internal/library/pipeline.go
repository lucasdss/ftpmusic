package library

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"

	"golang.org/x/sys/unix"
)

// Step is one configured pipeline stage.
type Step struct {
	Kind   string // validate, publish, or script
	Script string
}

// ParsePipeline checks a comma-separated pipeline. An empty spec is validate,publish.
// Script basenames must be a single safe path segment, and the file must be an
// executable regular file inside scriptsDir.
func ParsePipeline(spec, scriptsDir string) ([]Step, error) {
	spec = strings.TrimSpace(spec)
	if spec == "" {
		spec = "validate,publish"
	}
	var steps []Step
	sawValidate := false
	for _, raw := range strings.Split(spec, ",") {
		tok := strings.TrimSpace(raw)
		switch {
		case tok == "validate":
			steps = append(steps, Step{Kind: "validate"})
			sawValidate = true
		case tok == "publish":
			steps = append(steps, Step{Kind: "publish"})
		case strings.HasPrefix(tok, "script:"):
			base := strings.TrimPrefix(tok, "script:")
			if !safeSegment(base) {
				return nil, fmt.Errorf("pipeline: invalid script name %q", base)
			}
			if !sawValidate {
				return nil, fmt.Errorf("pipeline: validate must appear before script %s", base)
			}
			steps = append(steps, Step{Kind: "script", Script: base})
		default:
			return nil, fmt.Errorf("pipeline: unknown step %q", tok)
		}
	}
	if !sawValidate {
		return nil, fmt.Errorf("pipeline: validate is required")
	}
	if len(steps) == 0 || steps[len(steps)-1].Kind != "publish" {
		return nil, fmt.Errorf("pipeline: publish must be last")
	}
	for _, step := range steps[:len(steps)-1] {
		if step.Kind == "publish" {
			return nil, fmt.Errorf("pipeline: publish must be last")
		}
	}
	for _, step := range steps {
		if step.Kind != "script" {
			continue
		}
		if strings.TrimSpace(scriptsDir) == "" {
			return nil, fmt.Errorf("pipeline: UPLOAD_SCRIPTS_DIR is required")
		}
		if err := checkScript(scriptsDir, step.Script); err != nil {
			return nil, err
		}
	}
	return steps, nil
}

func checkScript(dir, base string) error {
	root, err := filepath.Abs(dir)
	if err != nil {
		return fmt.Errorf("pipeline: scripts dir: %w", err)
	}
	info, err := os.Lstat(root)
	if err != nil {
		return fmt.Errorf("pipeline: scripts dir: %w", err)
	}
	if !info.IsDir() || info.Mode()&os.ModeSymlink != 0 {
		return fmt.Errorf("pipeline: scripts dir is not a directory")
	}
	path := filepath.Join(root, base)
	rel, err := filepath.Rel(root, path)
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(os.PathSeparator)) {
		return fmt.Errorf("pipeline: script escapes scripts dir")
	}
	st, err := os.Lstat(path)
	if err != nil {
		return fmt.Errorf("pipeline: script %s: %w", base, err)
	}
	if st.Mode()&os.ModeSymlink != 0 || !st.Mode().IsRegular() {
		return fmt.Errorf("pipeline: script %s is not a regular file", base)
	}
	if st.Mode()&0o111 == 0 {
		return fmt.Errorf("pipeline: script %s is not executable", base)
	}
	return nil
}

func sniff(path string) (string, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer f.Close()
	buf := make([]byte, 512)
	n, err := f.Read(buf)
	if n == 0 {
		return "", errEmptyFile
	}
	if err != nil && !errors.Is(err, io.EOF) {
		return "", err
	}
	b := buf[:n]
	switch {
	case bytes.HasPrefix(b, []byte("ID3")):
		return "audio/mpeg", nil
	case bytes.HasPrefix(b, []byte("fLaC")):
		return "audio/flac", nil
	case bytes.HasPrefix(b, []byte("OggS")):
		return "audio/ogg", nil
	case n >= 12 && bytes.Equal(b[:4], []byte("RIFF")) && bytes.Equal(b[8:12], []byte("WAVE")):
		return "audio/wav", nil
	case n >= 8 && bytes.Equal(b[4:8], []byte("ftyp")):
		return "audio/mp4", nil
	case n >= 2 && b[0] == 0xFF && b[1]&0xF6 == 0xF0:
		return "audio/aac", nil
	case n >= 2 && b[0] == 0xFF && b[1]&0xE0 == 0xE0:
		return "audio/mpeg", nil
	default:
		return "", errNotAudio
	}
}

var (
	errEmptyFile = errors.New("empty file")
	errNotAudio  = errors.New("not audio")
)

type scriptOutcome struct {
	artifact string
	source   string
}

func runScript(ctx context.Context, opt Options, step Step, username, clientName, mime, spool, artifact string) (scriptOutcome, error) {
	stepName := "script:" + step.Script
	if !safeSegment(step.Script) {
		return scriptOutcome{}, stepFailed(stepName, errors.New("invalid script name"))
	}
	timeout := opt.ScriptTimeout
	if timeout <= 0 {
		timeout = 2 * time.Minute
	}
	ctx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()

	cmd := exec.CommandContext(ctx, filepath.Join(opt.ScriptsDir, step.Script), artifact)
	cmd.Env = []string{
		"PATH=" + os.Getenv("PATH"),
		"FTPMUSIC_UPLOAD_USER=" + username,
		"FTPMUSIC_UPLOAD_FILENAME=" + clientName,
		"FTPMUSIC_UPLOAD_MIME=" + mime,
		"FTPMUSIC_UPLOAD_DIR=" + spool,
		"FTPMUSIC_PUBLIC_ROOT=" + filepath.Join(opt.Root, "public"),
	}
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	err := cmd.Run()
	if stderr.Len() > 0 {
		msg := stderr.String()
		if len(msg) > 512 {
			msg = msg[:512]
		}
		slog.Warn("upload script", "step", stepName, "stderr", msg)
	}
	if ctx.Err() != nil {
		return scriptOutcome{}, stepFailed(stepName, ctx.Err())
	}
	if err != nil {
		return scriptOutcome{}, stepFailed(stepName, errors.New("script failed"))
	}
	return parseScriptStdout(stepName, opt.Root, spool, stdout.String())
}

func parseScriptStdout(stepName, root, spool, text string) (scriptOutcome, error) {
	var out scriptOutcome
	var saw bool
	for _, line := range strings.Split(text, "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		if saw {
			return scriptOutcome{}, stepFailed(stepName, errors.New("multiple script directives"))
		}
		saw = true
		switch {
		case strings.HasPrefix(line, "artifact:"):
			name := strings.TrimPrefix(line, "artifact:")
			path, err := artifactInSpool(spool, name)
			if err != nil {
				return scriptOutcome{}, stepFailed(stepName, err)
			}
			out.artifact = path
		case strings.HasPrefix(line, "source:"):
			rel := strings.TrimPrefix(line, "source:")
			path, err := resolvePublicSource(filepath.Join(root, "public"), rel)
			if err != nil {
				if le, ok := err.(*Error); ok {
					return scriptOutcome{}, le
				}
				return scriptOutcome{}, stepFailed(stepName, err)
			}
			out.source = path
		default:
			return scriptOutcome{}, stepFailed(stepName, errors.New("unknown script directive"))
		}
	}
	return out, nil
}

func artifactInSpool(spool, name string) (string, error) {
	if strings.ContainsAny(name, "/\\\x00") || strings.Contains(name, "..") || name == "" || strings.HasPrefix(name, ".") {
		return "", errors.New("artifact name escapes spool")
	}
	path := filepath.Join(spool, name)
	rel, err := filepath.Rel(spool, path)
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(os.PathSeparator)) {
		return "", errors.New("artifact name escapes spool")
	}
	st, err := os.Lstat(path)
	if err != nil {
		return "", err
	}
	if st.Mode()&os.ModeSymlink != 0 || !st.Mode().IsRegular() {
		return "", errors.New("artifact is not a regular file")
	}
	return path, nil
}

func resolvePublicSource(publicRoot, rel string) (string, error) {
	rel, err := cleanPublicRel(rel)
	if err != nil {
		return "", err
	}
	parent, _, _, err := openPublicFile(publicRoot, rel)
	if err != nil {
		return "", err
	}
	unix.Close(parent)
	return rel, nil
}

func cleanPublicRel(rel string) (string, error) {
	rel = filepath.Clean(rel)
	if rel == "" || rel == "." || filepath.IsAbs(rel) || rel == ".." || strings.HasPrefix(rel, ".."+string(os.PathSeparator)) {
		return "", errors.New("source path escapes public library")
	}
	for _, part := range strings.Split(rel, string(os.PathSeparator)) {
		if part == "" || part == "." || part == ".." {
			return "", errors.New("source path escapes public library")
		}
	}
	return rel, nil
}

// openPublicFile walks rel under publicRoot without following symlinks.
// The returned parent descriptor is the directory that contains name, and the
// caller must unix.Close it. linkat uses that descriptor so the later hard
// link cannot be retargeted by a symlink on the path.
func openPublicFile(publicRoot, rel string) (parent int, name string, st unix.Stat_t, err error) {
	rel, err = cleanPublicRel(rel)
	if err != nil {
		return -1, "", unix.Stat_t{}, err
	}
	rootfd, err := unix.Open(publicRoot, unix.O_RDONLY|unix.O_NOFOLLOW|unix.O_DIRECTORY, 0)
	if err != nil {
		if os.IsNotExist(err) {
			return -1, "", unix.Stat_t{}, coded(codeMisconfigured, 500, err)
		}
		return -1, "", unix.Stat_t{}, errors.New("source path escapes public library")
	}
	dirfd := rootfd
	parts := strings.Split(rel, string(os.PathSeparator))
	for i, part := range parts {
		last := i == len(parts)-1
		flags := unix.O_RDONLY | unix.O_NOFOLLOW
		if !last {
			flags |= unix.O_DIRECTORY
		}
		fd, oerr := unix.Openat(dirfd, part, flags, 0)
		if oerr != nil {
			unix.Close(dirfd)
			return -1, "", unix.Stat_t{}, errors.New("source path escapes public library")
		}
		var fst unix.Stat_t
		if ferr := unix.Fstat(fd, &fst); ferr != nil {
			unix.Close(fd)
			unix.Close(dirfd)
			return -1, "", unix.Stat_t{}, ferr
		}
		if last {
			unix.Close(fd)
			if fst.Mode&unix.S_IFMT != unix.S_IFREG {
				unix.Close(dirfd)
				return -1, "", unix.Stat_t{}, errors.New("source is not a regular file")
			}
			return dirfd, part, fst, nil
		}
		if fst.Mode&unix.S_IFMT != unix.S_IFDIR {
			unix.Close(fd)
			unix.Close(dirfd)
			return -1, "", unix.Stat_t{}, errors.New("source path escapes public library")
		}
		unix.Close(dirfd)
		dirfd = fd
	}
	unix.Close(dirfd)
	return -1, "", unix.Stat_t{}, errors.New("source path escapes public library")
}
