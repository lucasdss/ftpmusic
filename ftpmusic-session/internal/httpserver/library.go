package httpserver

import (
	"errors"
	"io"
	"mime"
	"mime/multipart"
	"net/http"
	"os"
	"path/filepath"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/library"
)

const (
	libraryQueuedMessage = "queued for indexing"
	libraryFieldMax      = 1 << 20
)

type libraryErrBody struct {
	Error string `json:"error"`
	Step  string `json:"step,omitempty"`
}

type libraryUploadBody struct {
	Filename string `json:"filename"`
	Message  string `json:"message"`
}

type libraryShareBody struct {
	Filename string `json:"filename"`
	Shared   bool   `json:"shared"`
}

type libraryShareRequest struct {
	Filename string `json:"filename"`
}

func (s *Server) handleLibraryUpload(w http.ResponseWriter, r *http.Request) {
	if s.rejectIfUploadDisabled(w, r) {
		return
	}
	if !s.requireOriginUnlessSubsonic(w, r) {
		return
	}
	username, _, ok := s.libraryUser(w, r)
	if !ok {
		return
	}
	if !libraryUsernameOK(username) {
		s.libraryFail(w, r, http.StatusBadRequest, "invalidUsername", nil)
		return
	}
	// Missing private library is a provision error. Lstat so a symlink is not
	// treated as a real library, and so a 503 does not consume the body.
	info, err := os.Lstat(filepath.Join(s.cfg.MusicUploadRoot, "private", username))
	if err != nil {
		if os.IsNotExist(err) {
			s.libraryFail(w, r, http.StatusServiceUnavailable, "privateLibraryNotProvisioned", err)
			return
		}
		s.libraryFail(w, r, http.StatusInternalServerError, "misconfigured", err)
		return
	}
	if info.Mode()&os.ModeSymlink != 0 || !info.IsDir() {
		s.libraryFail(w, r, http.StatusInternalServerError, "misconfigured", nil)
		return
	}
	opt, ok := s.requireLibraryOptions(w, r)
	if !ok {
		return
	}
	mr, err := r.MultipartReader()
	if err != nil {
		s.libraryFail(w, r, http.StatusBadRequest, "invalidMultipart", err)
		return
	}
	// Hold the single file part until the multipart body ends. A second file
	// part is a bad request and must not leave a published private file.
	var (
		staged   *os.File
		filename string
		saw      bool
	)
	defer func() {
		if staged != nil {
			_ = staged.Close()
			_ = os.Remove(staged.Name())
		}
	}()
	max := opt.MaxBytes
	if max <= 0 {
		max = 104857600
	}
	for {
		part, err := mr.NextPart()
		if errors.Is(err, io.EOF) {
			break
		}
		if err != nil {
			s.libraryFail(w, r, http.StatusBadRequest, "invalidMultipart", err)
			return
		}
		name := part.FormName()
		partName := rawPartFilename(part)
		if partName == "" && name != "file" {
			err = discardLimited(part, libraryFieldMax)
			_ = part.Close()
			if err != nil {
				s.libraryFail(w, r, http.StatusBadRequest, "invalidMultipart", err)
				return
			}
			continue
		}
		if name != "file" || saw {
			_ = part.Close()
			s.libraryFail(w, r, http.StatusBadRequest, "invalidMultipart", nil)
			return
		}
		saw = true
		filename = partName
		staged, err = os.CreateTemp("", "ftpmusic-upload-*")
		if err != nil {
			_ = part.Close()
			s.libraryFail(w, r, http.StatusInternalServerError, "misconfigured", err)
			return
		}
		n, err := io.Copy(staged, io.LimitReader(part, max+1))
		_ = part.Close()
		if err != nil {
			s.libraryFail(w, r, http.StatusInternalServerError, "misconfigured", err)
			return
		}
		if n > max {
			s.libraryFail(w, r, http.StatusRequestEntityTooLarge, "fileTooLarge", nil)
			return
		}
	}
	if !saw {
		s.libraryFail(w, r, http.StatusBadRequest, "invalidMultipart", nil)
		return
	}
	if _, err := staged.Seek(0, io.SeekStart); err != nil {
		s.libraryFail(w, r, http.StatusInternalServerError, "misconfigured", err)
		return
	}
	result, err := library.Upload(r.Context(), opt, username, filename, staged)
	if err != nil {
		s.writeLibraryErr(w, r, err)
		return
	}
	writeJSON(w, http.StatusAccepted, libraryUploadBody{
		Filename: result.Filename,
		Message:  libraryQueuedMessage,
	})
}

func (s *Server) handleLibraryListShares(w http.ResponseWriter, r *http.Request) {
	if s.rejectIfUploadDisabled(w, r) {
		return
	}
	username, _, ok := s.libraryUser(w, r)
	if !ok {
		return
	}
	opt, ok := s.requireLibraryOptions(w, r)
	if !ok {
		return
	}
	names, err := library.List(r.Context(), opt, username)
	if err != nil {
		s.writeLibraryErr(w, r, err)
		return
	}
	if names == nil {
		names = []string{}
	}
	writeJSON(w, http.StatusOK, names)
}

func (s *Server) handleLibraryShare(w http.ResponseWriter, r *http.Request) {
	if s.rejectIfUploadDisabled(w, r) {
		return
	}
	if !s.requireOriginUnlessSubsonic(w, r) {
		return
	}
	username, _, ok := s.libraryUser(w, r)
	if !ok {
		return
	}
	opt, ok := s.requireLibraryOptions(w, r)
	if !ok {
		return
	}
	var req libraryShareRequest
	if err := decodeJSON(r, &req); err != nil {
		s.libraryFail(w, r, http.StatusBadRequest, "invalidJSON", err)
		return
	}
	result, err := library.Share(r.Context(), opt, username, req.Filename)
	if err != nil {
		s.writeLibraryErr(w, r, err)
		return
	}
	writeJSON(w, http.StatusAccepted, libraryShareBody{
		Filename: result.Filename,
		Shared:   result.Shared,
	})
}

func (s *Server) handleLibraryUnshare(w http.ResponseWriter, r *http.Request) {
	if s.rejectIfUploadDisabled(w, r) {
		return
	}
	if !s.requireOriginUnlessSubsonic(w, r) {
		return
	}
	username, _, ok := s.libraryUser(w, r)
	if !ok {
		return
	}
	opt, ok := s.requireLibraryOptions(w, r)
	if !ok {
		return
	}
	if err := library.Unshare(r.Context(), opt, username, r.PathValue("filename")); err != nil {
		s.writeLibraryErr(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) rejectIfUploadDisabled(w http.ResponseWriter, r *http.Request) bool {
	if s.cfg.MusicUploadRoot != "" {
		return false
	}
	s.libraryFail(w, r, http.StatusNotImplemented, "uploadDisabled", nil)
	return true
}

func (s *Server) requireSubsonicUser(w http.ResponseWriter, r *http.Request) (string, bool) {
	creds := auth.ExtractSubsonicCreds(r)
	user, err := s.svc.Auth.Validate(creds)
	if err != nil || user == "" {
		s.libraryFail(w, r, http.StatusUnauthorized, "unauthorized", err)
		return "", false
	}
	return user, true
}

func (s *Server) requireLibraryOptions(w http.ResponseWriter, r *http.Request) (library.Options, bool) {
	steps, err := library.ParsePipeline(s.cfg.UploadPipeline, s.cfg.UploadScriptsDir)
	if err != nil {
		s.writeLibraryErr(w, r, err)
		return library.Options{}, false
	}
	return library.Options{
		Root:          s.cfg.MusicUploadRoot,
		MaxBytes:      s.cfg.UploadMaxBytes,
		ScriptsDir:    s.cfg.UploadScriptsDir,
		ScriptTimeout: s.cfg.UploadScriptTimeout,
		Steps:         steps,
	}, true
}

func (s *Server) libraryFail(w http.ResponseWriter, r *http.Request, status int, code string, err error) {
	if err == nil {
		err = errors.New(code)
	}
	s.logMsg(r, "library", status, err)
	writeJSON(w, status, libraryErrBody{Error: code})
}

func (s *Server) writeLibraryErr(w http.ResponseWriter, r *http.Request, err error) {
	var le *library.Error
	if errors.As(err, &le) && le != nil {
		status := le.Status
		if status == 0 {
			status = http.StatusInternalServerError
		}
		s.logMsg(r, "library", status, err)
		writeJSON(w, status, libraryErrBody{Error: le.Code, Step: le.Step})
		return
	}
	s.logMsg(r, "library", http.StatusInternalServerError, err)
	writeJSON(w, http.StatusInternalServerError, libraryErrBody{Error: "internal"})
}

func libraryUsernameOK(username string) bool {
	if username == "" || username == "." || username == ".." {
		return false
	}
	for _, r := range username {
		switch {
		case r >= 'a' && r <= 'z', r >= 'A' && r <= 'Z', r >= '0' && r <= '9', r == '.', r == '_', r == '-':
		default:
			return false
		}
	}
	return true
}

// rawPartFilename returns the Content-Disposition filename parameter unchanged.
// Part.FileName applies filepath.Base, which would hide "../x.mp3" and "x/y.mp3"
// before library.Upload can reject them.
func discardLimited(r io.Reader, max int64) error {
	n, err := io.Copy(io.Discard, io.LimitReader(r, max+1))
	if err != nil {
		return err
	}
	if n > max {
		return io.ErrUnexpectedEOF
	}
	return nil
}

func rawPartFilename(part *multipart.Part) string {
	_, params, err := mime.ParseMediaType(part.Header.Get("Content-Disposition"))
	if err != nil {
		return ""
	}
	return params["filename"]
}
