package cloud

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"strings"
	"syscall"
	"time"

	"github.com/google/uuid"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/library"
	"golang.org/x/oauth2"
	"golang.org/x/oauth2/endpoints"
)

const (
	stateTTL     = 10 * time.Minute
	syncInterval = 15 * time.Minute
)

// Client is one confidential OAuth client.
type Client struct {
	ID     string
	Secret string
}

// Options configures the cloud ingest service.
type Options struct {
	DBPath           string
	Key              []byte
	PublicBaseURL    string
	Google           Client
	OneDrive         Client
	Library          library.Options
	HTTPClient       *http.Client
	Providers        map[string]Provider
	GoogleEndpoint   oauth2.Endpoint
	OneDriveEndpoint oauth2.Endpoint
	DriveAPI         string
	GraphAPI         string
	GoogleRevokeURL  string
}

// Connection is the public status of one provider link. It never holds tokens.
type Connection struct {
	Provider   string    `json:"provider"`
	Status     string    `json:"status"`
	FolderID   string    `json:"folderId,omitempty"`
	FolderName string    `json:"folderName,omitempty"`
	Imported   int       `json:"imported"`
	Skipped    int       `json:"skipped"`
	Failed     int       `json:"failed"`
	LastError  string    `json:"lastError,omitempty"`
	UpdatedAt  time.Time `json:"updatedAt"`
}

// Folder is one child folder the user can open or import.
type Folder struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

// Service stores grants and imports chosen folders.
type Service struct {
	opt       Options
	store     *store
	client    *http.Client
	providers map[string]Provider
	oauth     map[string]*oauth2.Config
	wake      chan struct{}
}

// Open creates cloud.db and the configured providers.
func Open(opt Options) (*Service, error) {
	if len(opt.Key) != 32 {
		return nil, errors.New("cloud token key must be 32 bytes")
	}
	if strings.TrimSpace(opt.DBPath) == "" {
		return nil, errors.New("cloud db path required")
	}
	st, err := openStore(opt.DBPath)
	if err != nil {
		return nil, err
	}
	client := opt.HTTPClient
	if client == nil {
		client = &http.Client{Timeout: 30 * time.Second}
	}
	s := &Service{
		opt:       opt,
		store:     st,
		client:    client,
		providers: map[string]Provider{},
		oauth:     map[string]*oauth2.Config{},
		wake:      make(chan struct{}, 1),
	}
	base := strings.TrimRight(opt.PublicBaseURL, "/")
	if opt.Google.ID != "" {
		ep := opt.GoogleEndpoint
		if ep.AuthURL == "" {
			ep = oauth2.Endpoint{
				AuthURL:  "https://accounts.google.com/o/oauth2/v2/auth",
				TokenURL: "https://oauth2.googleapis.com/token",
			}
		}
		s.oauth[ProviderGoogle] = &oauth2.Config{
			ClientID:     opt.Google.ID,
			ClientSecret: opt.Google.Secret,
			Endpoint:     ep,
			RedirectURL:  base + "/rest/ext/library/cloud/google/callback",
			Scopes:       []string{"https://www.googleapis.com/auth/drive.readonly"},
		}
		api := opt.DriveAPI
		if api == "" {
			api = driveAPI
		}
		revoke := opt.GoogleRevokeURL
		if revoke == "" {
			revoke = "https://oauth2.googleapis.com/revoke"
		}
		s.providers[ProviderGoogle] = &driveProvider{client: client, api: api, revokeURL: revoke}
	}
	if opt.OneDrive.ID != "" {
		ep := opt.OneDriveEndpoint
		if ep.AuthURL == "" {
			ep = endpoints.AzureAD("common")
		}
		s.oauth[ProviderOneDrive] = &oauth2.Config{
			ClientID:     opt.OneDrive.ID,
			ClientSecret: opt.OneDrive.Secret,
			Endpoint:     ep,
			RedirectURL:  base + "/rest/ext/library/cloud/onedrive/callback",
			Scopes:       []string{"offline_access", "Files.Read"},
		}
		api := opt.GraphAPI
		if api == "" {
			api = graphAPI
		}
		s.providers[ProviderOneDrive] = &graphProvider{client: client, api: api}
	}
	for name, p := range opt.Providers {
		s.providers[name] = p
	}
	return s, nil
}

// Close releases the cloud database.
func (s *Service) Close() error {
	if s == nil {
		return nil
	}
	return s.store.Close()
}

// Known reports whether provider is google or onedrive.
func Known(provider string) bool {
	return provider == ProviderGoogle || provider == ProviderOneDrive
}

// EnabledProvider reports whether that provider has a client.
func (s *Service) EnabledProvider(provider string) bool {
	if s == nil {
		return false
	}
	_, ok := s.oauth[provider]
	return ok
}

// List returns this user's connections without tokens.
func (s *Service) List(ctx context.Context, username string) ([]Connection, error) {
	rows, err := s.store.listUser(ctx, username)
	if err != nil {
		return nil, err
	}
	out := make([]Connection, 0, len(rows))
	for _, c := range rows {
		out = append(out, publicConn(c))
	}
	return out, nil
}

// StartURL creates persisted state and returns the provider authorize URL.
func (s *Service) StartURL(ctx context.Context, username, provider string) (string, error) {
	cfg, ok := s.oauth[provider]
	if !ok {
		return "", errNotFound
	}
	state, err := randomState()
	if err != nil {
		return "", err
	}
	verifier := oauth2.GenerateVerifier()
	if err := s.store.putState(ctx, oauthState{
		State: state, Username: username, Provider: provider, Verifier: verifier,
		ExpiresAt: time.Now().Add(stateTTL),
	}); err != nil {
		return "", err
	}
	opts := []oauth2.AuthCodeOption{oauth2.S256ChallengeOption(verifier)}
	if provider == ProviderGoogle {
		opts = append(opts, oauth2.AccessTypeOffline, oauth2.SetAuthURLParam("prompt", "consent"))
	}
	return cfg.AuthCodeURL(state, opts...), nil
}

// Callback consumes state, exchanges the code, and stores the sealed grant.
func (s *Service) Callback(ctx context.Context, username, provider, state, code string) error {
	st, err := s.store.takeState(ctx, state)
	if err != nil {
		return err
	}
	if st.Username != username || st.Provider != provider {
		return errBind
	}
	cfg, ok := s.oauth[provider]
	if !ok {
		return errNotFound
	}
	tok, err := cfg.Exchange(context.WithValue(ctx, oauth2.HTTPClient, s.client), code, oauth2.VerifierOption(st.Verifier))
	if err != nil {
		return err
	}
	if tok.RefreshToken == "" {
		return errors.New("missing refresh token")
	}
	blob, err := sealToken(s.opt.Key, tok)
	if err != nil {
		return err
	}
	now := time.Now()
	return s.store.upsertGrant(ctx, connection{
		ID: uuid.NewString(), Username: username, Provider: provider, Token: blob,
		Status: StatusConnected, UpdatedAt: now,
	})
}

// ConsumeState deletes state even when the callback cannot finish.
func (s *Service) ConsumeState(ctx context.Context, state string) {
	if state == "" {
		return
	}
	_, _ = s.store.takeState(ctx, state)
}

// Folders lists child folders. parent empty means the provider root.
func (s *Service) Folders(ctx context.Context, username, provider, parent string) ([]Folder, error) {
	parent, ok := parentID(parent)
	if !ok {
		return nil, errNotFolder
	}
	token, err := s.tokenFunc(ctx, username, provider)
	if err != nil {
		return nil, err
	}
	p, ok := s.providers[provider]
	if !ok {
		return nil, errNotFound
	}
	items, err := p.ListFolders(ctx, token, parent)
	if err != nil {
		s.noteGrant(ctx, username, provider, err)
		return nil, err
	}
	out := make([]Folder, 0, len(items))
	for _, it := range items {
		out = append(out, Folder{ID: it.ID, Name: it.Name})
	}
	return out, nil
}

// PickFolder stores the folder and wakes the worker.
func (s *Service) PickFolder(ctx context.Context, username, provider, id, name string) error {
	if !ValidID(id) {
		return errNotFolder
	}
	token, err := s.tokenFunc(ctx, username, provider)
	if err != nil {
		return err
	}
	p, ok := s.providers[provider]
	if !ok {
		return errNotFound
	}
	folder, err := p.Folder(ctx, token, id)
	if err != nil {
		s.noteGrant(ctx, username, provider, err)
		return err
	}
	if name == "" {
		name = folder.Name
	}
	if _, err := s.store.setFolder(ctx, username, provider, id, name); err != nil {
		return err
	}
	s.kick()
	return nil
}

// Disconnect revokes when possible and deletes the grant.
func (s *Service) Disconnect(ctx context.Context, username, provider string) error {
	c, err := s.store.get(ctx, username, provider)
	if errors.Is(err, errNotFound) {
		return nil
	}
	if err != nil {
		return err
	}
	if tok, err := openToken(s.opt.Key, c.Token); err == nil {
		if p := s.providers[provider]; p != nil {
			raw := tok.RefreshToken
			if raw == "" {
				raw = tok.AccessToken
			}
			_ = p.Revoke(ctx, raw)
		}
	}
	_, err = s.store.delete(ctx, username, provider)
	return err
}

// Run imports due connections until ctx is cancelled.
func (s *Service) Run(ctx context.Context) {
	tick := time.NewTicker(syncInterval)
	defer tick.Stop()
	s.kick()
	for {
		s.importDue(ctx)
		select {
		case <-ctx.Done():
			return
		case <-s.wake:
		case <-tick.C:
		}
	}
}

// ImportDue runs one pass. Tests call this instead of Run.
func (s *Service) ImportDue(ctx context.Context) {
	s.importDue(ctx)
}

func (s *Service) importDue(ctx context.Context) {
	rows, err := s.store.listImportable(ctx)
	if err != nil {
		return
	}
	for _, c := range rows {
		if ctx.Err() != nil {
			return
		}
		s.importOne(ctx, c.ID)
	}
}

func (s *Service) importOne(ctx context.Context, id string) {
	c, err := s.store.getByID(ctx, id)
	if err != nil {
		return
	}
	gen := c.Generation
	imported, skipped, failed := 0, 0, 0
	if err := s.store.setStatus(ctx, id, gen, StatusImporting, "", 0, 0, 0); err != nil {
		if errors.Is(err, errRestart) {
			s.kick()
		}
		return
	}
	cur, err := s.store.getByID(ctx, id)
	if err != nil {
		return
	}
	if cur.Generation != gen {
		s.kick()
		return
	}
	token := s.connTokens(cur.ID, gen)
	if _, err := token(ctx, false); err != nil {
		s.finishErr(ctx, c, gen, err, imported, skipped, failed)
		return
	}
	p := s.providers[cur.Provider]
	if p == nil {
		s.writePassStatus(ctx, id, gen, StatusConnected, "provider unavailable", imported, skipped, failed)
		return
	}
	var deferred error
	err = p.WalkFiles(ctx, token, cur.FolderID, func(item Item) error {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		cur, err := s.store.getByID(ctx, id)
		if err != nil {
			return err
		}
		if cur.Generation != gen {
			return errRestart
		}
		if item.Skip {
			skipped++
			return nil
		}
		hit, err := s.store.ledgerHit(ctx, id, item.ID, item.Fingerprint)
		if err != nil {
			return err
		}
		if hit {
			skipped++
			return nil
		}
		body, err := p.Download(ctx, token, item.ID)
		if err != nil {
			if errors.Is(err, errInvalidGrant) || errors.Is(err, errUnauthorized) || isInvalidGrant(err) {
				return err
			}
			if errors.Is(err, errRateLimited) {
				select {
				case <-ctx.Done():
					return ctx.Err()
				case <-time.After(200 * time.Millisecond):
				}
				deferred = err
				return nil
			}
			if errors.Is(err, errTransient) {
				deferred = err
				return nil
			}
			if errors.Is(err, errNotFolder) {
				failed++
				return nil
			}
			deferred = errTransient
			return nil
		}
		cur, err = s.store.getByID(ctx, id)
		if err != nil {
			_ = body.Close()
			return err
		}
		if cur.Generation != gen {
			_ = body.Close()
			return errRestart
		}
		max := s.opt.Library.MaxBytes
		if max <= 0 {
			max = 104857600
		}
		watch := &readWatch{r: body}
		res, upErr := library.Upload(ctx, s.opt.Library, c.Username, item.Name, io.LimitReader(watch, max+1))
		_ = body.Close()
		if upErr != nil {
			if watch.err != nil && !noSpace(watch.err) && !noSpace(upErr) {
				deferred = errTransient
				return nil
			}
			if stopImport(upErr) {
				return upErr
			}
			failed++
			return nil
		}
		if err := s.store.ledgerPut(ctx, id, item.ID, item.Fingerprint, res.Filename); err != nil {
			return err
		}
		imported++
		return nil
	})
	if errors.Is(err, errRestart) {
		s.kick()
		return
	}
	latest, getErr := s.store.getByID(ctx, id)
	if getErr != nil {
		return
	}
	if latest.Generation != gen {
		s.kick()
		return
	}
	if err != nil {
		s.finishErr(ctx, c, gen, err, imported, skipped, failed)
		return
	}
	if deferred != nil {
		s.finishErr(ctx, c, gen, deferred, imported, skipped, failed)
		return
	}
	s.writePassStatus(ctx, id, gen, StatusConnected, "", imported, skipped, failed)
}

func (s *Service) writePassStatus(ctx context.Context, id string, generation int64, status, lastError string, imported, skipped, failed int) {
	if err := s.store.setStatus(ctx, id, generation, status, lastError, imported, skipped, failed); errors.Is(err, errRestart) {
		s.kick()
	}
}

type readWatch struct {
	r   io.Reader
	err error
}

func (w *readWatch) Read(p []byte) (int, error) {
	n, err := w.r.Read(p)
	if err != nil && !errors.Is(err, io.EOF) {
		w.err = err
	}
	return n, err
}

func noSpace(err error) bool {
	return errors.Is(err, syscall.ENOSPC)
}

var errRestart = errors.New("folder changed")

func (s *Service) finishErr(ctx context.Context, c connection, generation int64, err error, imported, skipped, failed int) {
	if errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded) || errors.Is(err, errNotFound) {
		return
	}
	if errors.Is(err, errInvalidGrant) || errors.Is(err, errUnauthorized) || isInvalidGrant(err) {
		if recErr := s.store.setReconnect(ctx, c.ID, generation, imported, skipped, failed); errors.Is(recErr, errRestart) {
			s.kick()
		}
		return
	}
	status := StatusImporting
	msg := err.Error()
	if stopImport(err) {
		status = StatusConnected
	}
	if errors.Is(err, errRateLimited) || errors.Is(err, errTransient) {
		status = StatusImporting
	}
	s.writePassStatus(ctx, c.ID, generation, status, msg, imported, skipped, failed)
}

func (s *Service) noteGrant(ctx context.Context, username, provider string, err error) {
	if !errors.Is(err, errInvalidGrant) && !errors.Is(err, errUnauthorized) && !isInvalidGrant(err) {
		return
	}
	c, getErr := s.store.get(ctx, username, provider)
	if getErr != nil {
		return
	}
	_ = s.store.setReconnect(ctx, c.ID, c.Generation, c.Imported, c.Skipped, c.Failed)
}

// Providers lists configured cloud providers in stable order.
func (s *Service) Providers() []string {
	if s == nil {
		return nil
	}
	var out []string
	if s.EnabledProvider(ProviderGoogle) {
		out = append(out, ProviderGoogle)
	}
	if s.EnabledProvider(ProviderOneDrive) {
		out = append(out, ProviderOneDrive)
	}
	return out
}

func (s *Service) tokenFunc(ctx context.Context, username, provider string) (TokenFunc, error) {
	c, err := s.store.get(ctx, username, provider)
	if err != nil {
		return nil, err
	}
	return s.connTokens(c.ID, c.Generation), nil
}

func (s *Service) connTokens(id string, generation int64) TokenFunc {
	return func(ctx context.Context, force bool) (string, error) {
		cur, err := s.store.getByID(ctx, id)
		if err != nil {
			return "", err
		}
		if cur.Generation != generation {
			return "", errRestart
		}
		tok, err := openToken(s.opt.Key, cur.Token)
		if err != nil {
			return "", err
		}
		if force {
			tok.Expiry = time.Now().Add(-time.Second)
		}
		access, _, err := s.refreshIfNeeded(ctx, cur, tok)
		return access, err
	}
}

func (s *Service) refreshIfNeeded(ctx context.Context, c connection, tok *oauth2.Token) (string, *oauth2.Token, error) {
	cfg := s.oauth[c.Provider]
	if cfg == nil {
		return "", nil, errNotFound
	}
	src := cfg.TokenSource(context.WithValue(ctx, oauth2.HTTPClient, s.client), tok)
	next, err := src.Token()
	if err != nil {
		if isInvalidGrant(err) {
			return "", nil, errInvalidGrant
		}
		return "", nil, err
	}
	if next.AccessToken != tok.AccessToken || (next.RefreshToken != "" && next.RefreshToken != tok.RefreshToken) {
		if next.RefreshToken == "" {
			next.RefreshToken = tok.RefreshToken
		}
		blob, err := sealToken(s.opt.Key, next)
		if err != nil {
			return "", nil, err
		}
		if err := s.store.saveToken(ctx, c.ID, c.Generation, blob); err != nil {
			return "", nil, err
		}
	}
	return next.AccessToken, next, nil
}

func (s *Service) kick() {
	select {
	case s.wake <- struct{}{}:
	default:
	}
}

func publicConn(c connection) Connection {
	return Connection{
		Provider: c.Provider, Status: c.Status, FolderID: c.FolderID, FolderName: c.FolderName,
		Imported: c.Imported, Skipped: c.Skipped, Failed: c.Failed, LastError: c.LastError, UpdatedAt: c.UpdatedAt,
	}
}

func sealToken(key []byte, tok *oauth2.Token) ([]byte, error) {
	plain, err := json.Marshal(tok)
	if err != nil {
		return nil, err
	}
	return seal(key, plain)
}

func openToken(key, blob []byte) (*oauth2.Token, error) {
	plain, err := openSeal(key, blob)
	if err != nil {
		return nil, err
	}
	var tok oauth2.Token
	if err := json.Unmarshal(plain, &tok); err != nil {
		return nil, err
	}
	return &tok, nil
}

func randomState() (string, error) {
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	return hex.EncodeToString(b), nil
}

func isInvalidGrant(err error) bool {
	var re *oauth2.RetrieveError
	if errors.As(err, &re) && re.ErrorCode == "invalid_grant" {
		return true
	}
	return strings.Contains(strings.ToLower(err.Error()), "invalid_grant")
}

func stopImport(err error) bool {
	var le *library.Error
	if errors.As(err, &le) {
		return le.Code == "privateLibraryNotProvisioned" || le.Code == "crossDeviceLink" || le.Code == "misconfigured"
	}
	return false
}

// ErrNotFound is returned when a connection or provider is missing.
var ErrNotFound = errNotFound

// ErrNotFolder is returned when an id is not a folder.
var ErrNotFolder = errNotFolder

// ErrState is returned when OAuth state is missing, reused, or expired.
var ErrState = errState

// ErrBind is returned when callback state does not match the signed-in user.
var ErrBind = errBind

// IsNotConnected reports a missing grant.
func IsNotConnected(err error) bool { return errors.Is(err, errNotFound) }

// IsNotFolder reports a rejected folder id.
func IsNotFolder(err error) bool { return errors.Is(err, errNotFolder) }

// IsInvalidGrant reports a dead refresh token.
func IsInvalidGrant(err error) bool {
	return errors.Is(err, errInvalidGrant) || errors.Is(err, errUnauthorized) || isInvalidGrant(err)
}

// IsStateLimited reports too many outstanding OAuth starts for one user.
func IsStateLimited(err error) bool { return errors.Is(err, errStateLimit) }
