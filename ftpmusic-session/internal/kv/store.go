package kv

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/model"
	_ "modernc.org/sqlite"
)

var (
	// ErrNotFound is returned when a session or token lookup misses.
	ErrNotFound = errors.New("not found")
	// ErrConflict is returned when expectedRevision does not match.
	ErrConflict = errors.New("revision conflict")
	// ErrSessionEnded is returned when idle time or the hard duration has already elapsed.
	ErrSessionEnded = errors.New("session ended")
	// ErrPartyFull is returned when a party is already at PARTY_MAX_GUESTS.
	ErrPartyFull = errors.New("party is full")
	// ErrServerFull is returned when live parties are already at MAX_GUESTS.
	ErrServerFull = errors.New("server is full")
	// ErrLibrarySessionLimit is returned when a user already has LIBRARY_SESSION_LIMIT rows.
	ErrLibrarySessionLimit = errors.New("sessionLimit")
	// ErrLibraryCode is returned when a pairing code is wrong, expired, or burned.
	ErrLibraryCode = errors.New("invalid pairing code")
)

type guestCapsKey struct{}

// GuestCaps is the join limit carried on the Mutate context.
type GuestCaps struct {
	Party  int
	Global int
}

// WithGuestCaps attaches per-party and server-wide guest caps to ctx.
// A negative cap is not enforced. Zero means no further guest can join.
func WithGuestCaps(ctx context.Context, party, global int) context.Context {
	return context.WithValue(ctx, guestCapsKey{}, GuestCaps{Party: party, Global: global})
}

// MemberRecord binds a memberToken hash to a session membership.
type MemberRecord struct {
	SessionID string
	MemberID  string
	Username  string
	Role      model.Role
	TokenHash string
}

// HostCredRecord stores host-delegated ND credentials for library proxy.
type HostCredRecord struct {
	SessionID string
	Creds     model.HostCreds
}

// Store is a SQLite-backed party session KV with CAS writes.
type Store struct {
	db *sql.DB
	mu sync.Mutex // serializes mutate + clientTag checks across connections
	// IdleTTL is how long a party may go without qualifying activity.
	// Zero skips the idle check. ExpiresAt is still enforced.
	IdleTTL time.Duration
}

// Open creates or opens the SQLite database at path.
func Open(path string) (*Store, error) {
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return nil, fmt.Errorf("mkdir kv: %w", err)
	}
	db, err := sql.Open("sqlite", path+"?_pragma=busy_timeout(5000)&_pragma=journal_mode(WAL)")
	if err != nil {
		return nil, fmt.Errorf("open sqlite: %w", err)
	}
	db.SetMaxOpenConns(1)
	s := &Store{db: db}
	if err := s.migrate(); err != nil {
		_ = db.Close()
		return nil, err
	}
	return s, nil
}

func (s *Store) migrate() error {
	_, err := s.db.Exec(`
CREATE TABLE IF NOT EXISTS sessions (
  id TEXT PRIMARY KEY,
  join_code TEXT NOT NULL UNIQUE,
  revision INTEGER NOT NULL,
  doc TEXT NOT NULL,
  pin_hash TEXT,
  created_at TEXT NOT NULL,
  last_activity_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS members (
  token_hash TEXT PRIMARY KEY,
  session_id TEXT NOT NULL,
  member_id TEXT NOT NULL,
  username TEXT NOT NULL,
  role TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS host_creds (
  session_id TEXT PRIMARY KEY,
  creds TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS client_tags (
  session_id TEXT NOT NULL,
  client_tag TEXT NOT NULL,
  revision INTEGER NOT NULL,
  PRIMARY KEY (session_id, client_tag)
);
CREATE INDEX IF NOT EXISTS idx_sessions_activity ON sessions(last_activity_at);
CREATE TABLE IF NOT EXISTS suggestions (
  id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL,
  kind TEXT NOT NULL,
  track_id TEXT NOT NULL,
  album_id TEXT,
  track_count INTEGER NOT NULL DEFAULT 0,
  title TEXT,
  artist TEXT,
  cover_id TEXT,
  duration INTEGER NOT NULL DEFAULT 0,
  suggested_by_member_id TEXT NOT NULL,
  suggested_by_name TEXT,
  status TEXT NOT NULL,
  action TEXT,
  created_at TEXT NOT NULL,
  resolved_at TEXT
);
CREATE INDEX IF NOT EXISTS idx_suggestions_session ON suggestions(session_id);
CREATE INDEX IF NOT EXISTS idx_suggestions_member_pending ON suggestions(session_id, suggested_by_member_id, status);
CREATE TABLE IF NOT EXISTS played_tracks (
  id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL,
  track_id TEXT NOT NULL,
  entry_id TEXT,
  title TEXT,
  artist TEXT,
  cover_id TEXT,
  duration INTEGER NOT NULL DEFAULT 0,
  started_at TEXT NOT NULL,
  ended_at TEXT,
  source TEXT NOT NULL DEFAULT 'transport'
);
CREATE INDEX IF NOT EXISTS idx_played_session ON played_tracks(session_id, started_at);
CREATE TABLE IF NOT EXISTS party_history (
  id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL,
  host_user TEXT NOT NULL,
  join_code TEXT NOT NULL,
  listening_mode TEXT NOT NULL,
  started_at TEXT NOT NULL,
  ended_at TEXT NOT NULL,
  end_reason TEXT NOT NULL,
  member_count INTEGER NOT NULL DEFAULT 0,
  played_count INTEGER NOT NULL DEFAULT 0,
  suggest_count INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_party_history_host ON party_history(host_user, ended_at DESC);
CREATE TABLE IF NOT EXISTS party_history_members (
  history_id TEXT NOT NULL,
  member_json TEXT NOT NULL,
  PRIMARY KEY (history_id, member_json)
);
CREATE TABLE IF NOT EXISTS party_history_played (
  history_id TEXT NOT NULL,
  played_json TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS party_history_suggestions (
  history_id TEXT NOT NULL,
  suggestion_json TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS library_sessions (
  id TEXT PRIMARY KEY,
  username TEXT NOT NULL,
  status TEXT NOT NULL,
  label TEXT NOT NULL,
  code_hash TEXT,
  token_hash TEXT,
  fail_count INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL,
  last_seen TEXT NOT NULL,
  code_expires_at TEXT
);
CREATE INDEX IF NOT EXISTS idx_library_sessions_user ON library_sessions(username, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_library_sessions_code ON library_sessions(code_hash);
CREATE INDEX IF NOT EXISTS idx_library_sessions_token ON library_sessions(token_hash);
`)
	return err
}

// Close closes the underlying database.
func (s *Store) Close() error {
	return s.db.Close()
}

// PutSession inserts a new session document at revision 1.
func (s *Store) PutSession(ctx context.Context, doc model.SessionDocument, pinHash string, creds model.HostCreds) error {
	s.mu.Lock()
	defer s.mu.Unlock()

	raw, err := json.Marshal(doc)
	if err != nil {
		return err
	}
	credRaw, err := json.Marshal(creds)
	if err != nil {
		return err
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()

	_, err = tx.ExecContext(ctx, `
INSERT INTO sessions (id, join_code, revision, doc, pin_hash, created_at, last_activity_at)
VALUES (?, ?, ?, ?, ?, ?, ?)`,
		doc.ID, doc.JoinCode, doc.Revision, string(raw), nullIfEmpty(pinHash),
		doc.CreatedAt.UTC().Format(time.RFC3339Nano),
		doc.LastActivityAt.UTC().Format(time.RFC3339Nano),
	)
	if err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, `INSERT INTO host_creds (session_id, creds) VALUES (?, ?)`, doc.ID, string(credRaw))
	if err != nil {
		return err
	}
	return tx.Commit()
}

// GetSession returns a session by id.
func (s *Store) GetSession(ctx context.Context, id string) (model.SessionDocument, string, error) {
	var raw, pinHash sql.NullString
	var revision int64
	err := s.db.QueryRowContext(ctx, `SELECT revision, doc, pin_hash FROM sessions WHERE id = ?`, id).
		Scan(&revision, &raw, &pinHash)
	if errors.Is(err, sql.ErrNoRows) {
		return model.SessionDocument{}, "", ErrNotFound
	}
	if err != nil {
		return model.SessionDocument{}, "", err
	}
	var doc model.SessionDocument
	if err := json.Unmarshal([]byte(raw.String), &doc); err != nil {
		return model.SessionDocument{}, "", err
	}
	doc.Revision = revision
	return doc, pinHash.String, nil
}

// GetSessionByJoinCode resolves a join code to a session.
func (s *Store) GetSessionByJoinCode(ctx context.Context, code string) (model.SessionDocument, string, error) {
	var id string
	err := s.db.QueryRowContext(ctx, `SELECT id FROM sessions WHERE join_code = ?`, code).Scan(&id)
	if errors.Is(err, sql.ErrNoRows) {
		return model.SessionDocument{}, "", ErrNotFound
	}
	if err != nil {
		return model.SessionDocument{}, "", err
	}
	return s.GetSession(ctx, id)
}

// PutMember stores a membership token hash.
func (s *Store) PutMember(ctx context.Context, rec MemberRecord) error {
	_, err := s.db.ExecContext(ctx, `
INSERT OR REPLACE INTO members (token_hash, session_id, member_id, username, role)
VALUES (?, ?, ?, ?, ?)`, rec.TokenHash, rec.SessionID, rec.MemberID, rec.Username, string(rec.Role))
	return err
}

// GetMember looks up a membership by token hash.
func (s *Store) GetMember(ctx context.Context, tokenHash string) (MemberRecord, error) {
	var rec MemberRecord
	var role string
	err := s.db.QueryRowContext(ctx, `
SELECT token_hash, session_id, member_id, username, role FROM members WHERE token_hash = ?`, tokenHash).
		Scan(&rec.TokenHash, &rec.SessionID, &rec.MemberID, &rec.Username, &role)
	if errors.Is(err, sql.ErrNoRows) {
		return MemberRecord{}, ErrNotFound
	}
	if err != nil {
		return MemberRecord{}, err
	}
	rec.Role = model.Role(role)
	return rec, nil
}

// DeleteMembersForSession removes all membership tokens for a session.
func (s *Store) DeleteMembersForSession(ctx context.Context, sessionID string) error {
	_, err := s.db.ExecContext(ctx, `DELETE FROM members WHERE session_id = ?`, sessionID)
	return err
}

// DeleteMembersByMemberID removes token rows for one member in a session.
func (s *Store) DeleteMembersByMemberID(ctx context.Context, sessionID, memberID string) error {
	_, err := s.db.ExecContext(ctx,
		`DELETE FROM members WHERE session_id = ? AND member_id = ?`, sessionID, memberID)
	return err
}

// GetHostCreds returns host-delegated credentials for library proxy.
func (s *Store) GetHostCreds(ctx context.Context, sessionID string) (model.HostCreds, error) {
	var raw string
	err := s.db.QueryRowContext(ctx, `SELECT creds FROM host_creds WHERE session_id = ?`, sessionID).Scan(&raw)
	if errors.Is(err, sql.ErrNoRows) {
		return model.HostCreds{}, ErrNotFound
	}
	if err != nil {
		return model.HostCreds{}, err
	}
	var creds model.HostCreds
	if err := json.Unmarshal([]byte(raw), &creds); err != nil {
		return model.HostCreds{}, err
	}
	return creds, nil
}

// PatchProjection updates transport + playbackNode.lastSeen without bumping revision.
// Used by playback-node heartbeats so position ticks do not fight SPA CAS intents.
func (s *Store) PatchProjection(ctx context.Context, sessionID string, applyFn func(model.SessionDocument) (model.SessionDocument, error)) (model.SessionDocument, error) {
	s.mu.Lock()
	defer s.mu.Unlock()

	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return model.SessionDocument{}, err
	}
	defer func() { _ = tx.Rollback() }()

	doc, _, err := s.getSessionTx(ctx, tx, sessionID)
	if err != nil {
		return model.SessionDocument{}, err
	}
	next, err := applyFn(doc)
	if err != nil {
		return model.SessionDocument{}, err
	}
	next.Revision = doc.Revision
	raw, err := json.Marshal(next)
	if err != nil {
		return model.SessionDocument{}, err
	}
	var res sql.Result
	if next.LastActivityAt.IsZero() {
		res, err = tx.ExecContext(ctx, `UPDATE sessions SET doc = ? WHERE id = ? AND revision = ?`,
			string(raw), sessionID, doc.Revision)
	} else {
		res, err = tx.ExecContext(ctx, `UPDATE sessions SET doc = ?, last_activity_at = ? WHERE id = ? AND revision = ?`,
			string(raw), next.LastActivityAt.UTC().Format(time.RFC3339Nano), sessionID, doc.Revision)
	}
	if err != nil {
		return model.SessionDocument{}, err
	}
	n, _ := res.RowsAffected()
	if n != 1 {
		cur, _, gerr := s.getSessionTx(ctx, tx, sessionID)
		if errors.Is(gerr, ErrNotFound) {
			return model.SessionDocument{}, ErrNotFound
		}
		if gerr == nil {
			return cur, ErrConflict
		}
		return model.SessionDocument{}, ErrConflict
	}
	if err := tx.Commit(); err != nil {
		return model.SessionDocument{}, err
	}
	return next, nil
}

// MutateOptions holds optional members-table writes applied in the same CAS transaction.
type MutateOptions struct {
	PutMember      *MemberRecord
	DeleteMemberID string
}

// Mutate applies applyFn under CAS. On success returns the new document.
// If clientTag was already applied, returns the current document with applied=true and no new revision.
func (s *Store) Mutate(ctx context.Context, sessionID string, expectedRevision int64, clientTag string, applyFn func(model.SessionDocument) (model.SessionDocument, []model.Change, error)) (model.SessionDocument, []model.Change, bool, error) {
	return s.MutateWith(ctx, sessionID, expectedRevision, clientTag, MutateOptions{}, applyFn)
}

// MutateWith is Mutate plus optional PutMember / DeleteMemberID in the same transaction before commit.
func (s *Store) MutateWith(ctx context.Context, sessionID string, expectedRevision int64, clientTag string, opts MutateOptions, applyFn func(model.SessionDocument) (model.SessionDocument, []model.Change, error)) (model.SessionDocument, []model.Change, bool, error) {
	s.mu.Lock()
	defer s.mu.Unlock()

	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return model.SessionDocument{}, nil, false, err
	}
	defer func() { _ = tx.Rollback() }()

	var raw, pinHash sql.NullString
	var revision int64
	err = tx.QueryRowContext(ctx, `SELECT revision, doc, pin_hash FROM sessions WHERE id = ?`, sessionID).
		Scan(&revision, &raw, &pinHash)
	if errors.Is(err, sql.ErrNoRows) {
		return model.SessionDocument{}, nil, false, ErrNotFound
	}
	if err != nil {
		return model.SessionDocument{}, nil, false, err
	}

	var doc model.SessionDocument
	if err := json.Unmarshal([]byte(raw.String), &doc); err != nil {
		return model.SessionDocument{}, nil, false, err
	}
	doc.Revision = revision
	if SessionEnded(doc, s.IdleTTL, time.Now()) {
		return model.SessionDocument{}, nil, false, ErrSessionEnded
	}
	if caps, ok := guestCapsFrom(ctx); ok {
		inParty, global, err := countGuestsTx(ctx, tx, s.IdleTTL)
		if err != nil {
			return model.SessionDocument{}, nil, false, err
		}
		if caps.Party >= 0 && inParty[sessionID] >= caps.Party {
			return model.SessionDocument{}, nil, false, ErrPartyFull
		}
		if caps.Global >= 0 && global >= caps.Global {
			return model.SessionDocument{}, nil, false, ErrServerFull
		}
	}

	if clientTag != "" {
		var tagRev int64
		err = tx.QueryRowContext(ctx, `SELECT revision FROM client_tags WHERE session_id = ? AND client_tag = ?`, sessionID, clientTag).
			Scan(&tagRev)
		if err == nil {
			// Already applied — return current snapshot as success (idempotent).
			return doc, nil, true, nil
		}
		if !errors.Is(err, sql.ErrNoRows) {
			return model.SessionDocument{}, nil, false, err
		}
	}

	if revision != expectedRevision {
		return doc, nil, false, ErrConflict
	}

	next, changes, err := applyFn(doc)
	if err != nil {
		return model.SessionDocument{}, nil, false, err
	}
	next.Revision = revision + 1
	next.LastActivityAt = time.Now().UTC()
	nextRaw, err := json.Marshal(next)
	if err != nil {
		return model.SessionDocument{}, nil, false, err
	}

	res, err := tx.ExecContext(ctx, `
UPDATE sessions SET revision = ?, doc = ?, last_activity_at = ?
WHERE id = ? AND revision = ?`,
		next.Revision, string(nextRaw), next.LastActivityAt.Format(time.RFC3339Nano),
		sessionID, expectedRevision,
	)
	if err != nil {
		return model.SessionDocument{}, nil, false, err
	}
	n, _ := res.RowsAffected()
	if n != 1 {
		// Re-read for conflict snapshot.
		cur, _, gerr := s.getSessionTx(ctx, tx, sessionID)
		if gerr != nil {
			return model.SessionDocument{}, nil, false, ErrConflict
		}
		return cur, nil, false, ErrConflict
	}

	if clientTag != "" {
		_, err = tx.ExecContext(ctx, `
INSERT INTO client_tags (session_id, client_tag, revision) VALUES (?, ?, ?)`,
			sessionID, clientTag, next.Revision)
		if err != nil {
			return model.SessionDocument{}, nil, false, err
		}
	}

	if opts.PutMember != nil {
		rec := opts.PutMember
		_, err = tx.ExecContext(ctx, `
INSERT OR REPLACE INTO members (token_hash, session_id, member_id, username, role)
VALUES (?, ?, ?, ?, ?)`, rec.TokenHash, rec.SessionID, rec.MemberID, rec.Username, string(rec.Role))
		if err != nil {
			return model.SessionDocument{}, nil, false, err
		}
	}
	if opts.DeleteMemberID != "" {
		_, err = tx.ExecContext(ctx,
			`DELETE FROM members WHERE session_id = ? AND member_id = ?`, sessionID, opts.DeleteMemberID)
		if err != nil {
			return model.SessionDocument{}, nil, false, err
		}
	}

	if err := tx.Commit(); err != nil {
		return model.SessionDocument{}, nil, false, err
	}
	return next, changes, true, nil
}

func (s *Store) getSessionTx(ctx context.Context, tx *sql.Tx, id string) (model.SessionDocument, string, error) {
	var raw, pinHash sql.NullString
	var revision int64
	err := tx.QueryRowContext(ctx, `SELECT revision, doc, pin_hash FROM sessions WHERE id = ?`, id).
		Scan(&revision, &raw, &pinHash)
	if errors.Is(err, sql.ErrNoRows) {
		return model.SessionDocument{}, "", ErrNotFound
	}
	if err != nil {
		return model.SessionDocument{}, "", err
	}
	var doc model.SessionDocument
	if err := json.Unmarshal([]byte(raw.String), &doc); err != nil {
		return model.SessionDocument{}, "", err
	}
	doc.Revision = revision
	return doc, pinHash.String, nil
}

// DeleteSession removes session, members, creds, and tags.
func (s *Store) DeleteSession(ctx context.Context, id string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	for _, q := range []string{
		`DELETE FROM suggestions WHERE session_id = ?`,
		`DELETE FROM played_tracks WHERE session_id = ?`,
		`DELETE FROM members WHERE session_id = ?`,
		`DELETE FROM host_creds WHERE session_id = ?`,
		`DELETE FROM client_tags WHERE session_id = ?`,
		`DELETE FROM sessions WHERE id = ?`,
	} {
		if _, err := tx.ExecContext(ctx, q, id); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// CountSessions returns the number of sessions currently in KV.
func (s *Store) CountSessions(ctx context.Context) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	var n int
	err := s.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM sessions`).Scan(&n)
	return n, err
}

// CountSessionsByHost returns live sessions for one Navidrome host username.
func (s *Store) CountSessionsByHost(ctx context.Context, hostUser string) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	var n int
	err := s.db.QueryRowContext(ctx,
		`SELECT COUNT(*) FROM sessions WHERE lower(json_extract(doc, '$.hostUser')) = lower(?)`,
		hostUser,
	).Scan(&n)
	return n, err
}

// ListIdleExpired returns session IDs that are idle (last_activity_at < idleCutoff)
// or past document ExpiresAt (ExpiresAt <= now). Does not delete.
func (s *Store) ListIdleExpired(ctx context.Context, idleCutoff, now time.Time) ([]string, error) {
	s.mu.Lock()
	defer s.mu.Unlock()

	rows, err := s.db.QueryContext(ctx, `SELECT id, revision, doc, last_activity_at FROM sessions`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	idleCutoff = idleCutoff.UTC()
	now = now.UTC()
	var ids []string
	for rows.Next() {
		var id, raw, lastActivity string
		var revision int64
		if err := rows.Scan(&id, &revision, &raw, &lastActivity); err != nil {
			return nil, err
		}
		var doc model.SessionDocument
		if err := json.Unmarshal([]byte(raw), &doc); err != nil {
			return nil, err
		}
		doc.Revision = revision
		activity, err := time.Parse(time.RFC3339Nano, lastActivity)
		if err != nil {
			activity, err = time.Parse(time.RFC3339, lastActivity)
			if err != nil {
				return nil, fmt.Errorf("parse last_activity_at %q: %w", lastActivity, err)
			}
		}
		expired := activity.Before(idleCutoff)
		if !doc.ExpiresAt.IsZero() && !doc.ExpiresAt.After(now) {
			expired = true
		}
		if expired {
			ids = append(ids, id)
		}
	}
	return ids, rows.Err()
}

// ExpireIdle deletes idle/expired sessions. Prefer ListIdleExpired + DeleteSession
// when archival must run first.
func (s *Store) ExpireIdle(ctx context.Context, idleCutoff, now time.Time) ([]string, error) {
	ids, err := s.ListIdleExpired(ctx, idleCutoff, now)
	if err != nil {
		return nil, err
	}
	deleted := make([]string, 0, len(ids))
	for _, id := range ids {
		if err := s.DeleteSession(ctx, id); err != nil {
			return deleted, err
		}
		deleted = append(deleted, id)
	}
	return deleted, nil
}

// TouchActivity updates last_activity_at without bumping revision.
func (s *Store) TouchActivity(ctx context.Context, sessionID string) error {
	now := time.Now().UTC().Format(time.RFC3339Nano)
	_, err := s.db.ExecContext(ctx, `UPDATE sessions SET last_activity_at = ? WHERE id = ?`, now, sessionID)
	return err
}

// SessionEnded reports whether the hard duration has passed or idle time has elapsed.
// A zero IdleTTL skips the idle check. A zero LastActivityAt is not idle.
// A zero ExpiresAt is not a hard stop.
func SessionEnded(doc model.SessionDocument, idleTTL time.Duration, now time.Time) bool {
	now = now.UTC()
	if !doc.ExpiresAt.IsZero() && !doc.ExpiresAt.After(now) {
		return true
	}
	if idleTTL <= 0 || doc.LastActivityAt.IsZero() {
		return false
	}
	return doc.LastActivityAt.Before(now.Add(-idleTTL))
}

func guestCapsFrom(ctx context.Context) (GuestCaps, bool) {
	caps, ok := ctx.Value(guestCapsKey{}).(GuestCaps)
	return caps, ok
}

func countGuestsTx(ctx context.Context, tx *sql.Tx, idleTTL time.Duration) (map[string]int, int, error) {
	rows, err := tx.QueryContext(ctx, `SELECT id, doc FROM sessions`)
	if err != nil {
		return nil, 0, err
	}
	defer rows.Close()
	now := time.Now()
	per := map[string]int{}
	global := 0
	for rows.Next() {
		var id, raw string
		if err := rows.Scan(&id, &raw); err != nil {
			return nil, 0, err
		}
		var doc model.SessionDocument
		if err := json.Unmarshal([]byte(raw), &doc); err != nil {
			return nil, 0, err
		}
		// Ended rows linger until GC; do not inflate live caps.
		if SessionEnded(doc, idleTTL, now) {
			continue
		}
		n := 0
		for _, m := range doc.Members {
			if m.Role == model.RoleGuest {
				n++
			}
		}
		per[id] = n
		global += n
	}
	return per, global, rows.Err()
}

func nullIfEmpty(s string) any {
	if s == "" {
		return nil
	}
	return s
}
