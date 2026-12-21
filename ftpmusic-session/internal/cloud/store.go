package cloud

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"time"

	_ "modernc.org/sqlite"
)

const (
	ProviderGoogle   = "google"
	ProviderOneDrive = "onedrive"

	StatusConnected = "connected"
	StatusImporting = "importing"
	StatusReconnect = "reconnectRequired"
)

var (
	errNotFound   = errors.New("not found")
	errState      = errors.New("invalid oauth state")
	errBind       = errors.New("oauth bind")
	errStateLimit = errors.New("oauth state limit")
)

const maxOAuthStates = 8

type store struct {
	db *sql.DB
}

type connection struct {
	ID         string
	Username   string
	Provider   string
	Token      []byte
	FolderID   string
	FolderName string
	Generation int64
	Status     string
	Imported   int
	Skipped    int
	Failed     int
	LastError  string
	UpdatedAt  time.Time
}

type oauthState struct {
	State     string
	Username  string
	Provider  string
	Verifier  string
	ExpiresAt time.Time
}

func openStore(path string) (*store, error) {
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return nil, fmt.Errorf("mkdir cloud: %w", err)
	}
	db, err := sql.Open("sqlite", path+"?_pragma=busy_timeout(5000)&_pragma=journal_mode(WAL)")
	if err != nil {
		return nil, fmt.Errorf("open cloud sqlite: %w", err)
	}
	db.SetMaxOpenConns(1)
	s := &store{db: db}
	if err := s.migrate(); err != nil {
		_ = db.Close()
		return nil, err
	}
	return s, nil
}

func (s *store) Close() error {
	if s == nil || s.db == nil {
		return nil
	}
	return s.db.Close()
}

func (s *store) migrate() error {
	_, err := s.db.Exec(`
CREATE TABLE IF NOT EXISTS connections (
  id TEXT PRIMARY KEY,
  username TEXT NOT NULL,
  provider TEXT NOT NULL,
  token BLOB NOT NULL,
  folder_id TEXT NOT NULL DEFAULT '',
  folder_name TEXT NOT NULL DEFAULT '',
  generation INTEGER NOT NULL DEFAULT 0,
  status TEXT NOT NULL,
  imported INTEGER NOT NULL DEFAULT 0,
  skipped INTEGER NOT NULL DEFAULT 0,
  failed INTEGER NOT NULL DEFAULT 0,
  last_error TEXT NOT NULL DEFAULT '',
  updated_at TEXT NOT NULL,
  UNIQUE (username, provider)
);
CREATE TABLE IF NOT EXISTS ingest_ledger (
  connection_id TEXT NOT NULL,
  remote_id TEXT NOT NULL,
  fingerprint TEXT NOT NULL,
  basename TEXT NOT NULL,
  PRIMARY KEY (connection_id, remote_id)
);
CREATE TABLE IF NOT EXISTS oauth_states (
  state TEXT PRIMARY KEY,
  username TEXT NOT NULL,
  provider TEXT NOT NULL,
  verifier TEXT NOT NULL,
  expires_at TEXT NOT NULL
);
`)
	return err
}

func (s *store) putState(ctx context.Context, st oauthState) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()
	if err := sweepExpiredStates(ctx, tx, time.Now()); err != nil {
		return err
	}
	var n int
	if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM oauth_states WHERE username = ?`, st.Username).Scan(&n); err != nil {
		return err
	}
	if n >= maxOAuthStates {
		return errStateLimit
	}
	if _, err := tx.ExecContext(ctx, `
INSERT INTO oauth_states (state, username, provider, verifier, expires_at)
VALUES (?, ?, ?, ?, ?)`,
		st.State, st.Username, st.Provider, st.Verifier, st.ExpiresAt.UTC().Format(time.RFC3339Nano)); err != nil {
		return err
	}
	return tx.Commit()
}

type stateQuery interface {
	QueryContext(context.Context, string, ...any) (*sql.Rows, error)
	ExecContext(context.Context, string, ...any) (sql.Result, error)
}

func sweepExpiredStates(ctx context.Context, q stateQuery, now time.Time) error {
	rows, err := q.QueryContext(ctx, `SELECT state, expires_at FROM oauth_states`)
	if err != nil {
		return err
	}
	defer func() { _ = rows.Close() }()
	var drop []string
	for rows.Next() {
		var state, exp string
		if err := rows.Scan(&state, &exp); err != nil {
			return err
		}
		at, err := time.Parse(time.RFC3339Nano, exp)
		if err != nil || !at.After(now) {
			drop = append(drop, state)
		}
	}
	if err := rows.Err(); err != nil {
		return err
	}
	for _, state := range drop {
		if _, err := q.ExecContext(ctx, `DELETE FROM oauth_states WHERE state = ?`, state); err != nil {
			return err
		}
	}
	return nil
}

func (s *store) countStates(ctx context.Context, username string) (int, error) {
	var n int
	err := s.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM oauth_states WHERE username = ?`, username).Scan(&n)
	return n, err
}

func (s *store) takeState(ctx context.Context, state string) (oauthState, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return oauthState{}, err
	}
	defer func() { _ = tx.Rollback() }()
	var st oauthState
	var exp string
	err = tx.QueryRowContext(ctx, `
SELECT state, username, provider, verifier, expires_at FROM oauth_states WHERE state = ?`, state).
		Scan(&st.State, &st.Username, &st.Provider, &st.Verifier, &exp)
	if errors.Is(err, sql.ErrNoRows) {
		return oauthState{}, errState
	}
	if err != nil {
		return oauthState{}, err
	}
	res, err := tx.ExecContext(ctx, `DELETE FROM oauth_states WHERE state = ?`, state)
	if err != nil {
		return oauthState{}, err
	}
	n, err := res.RowsAffected()
	if err != nil {
		return oauthState{}, err
	}
	if n != 1 {
		return oauthState{}, errState
	}
	if err := tx.Commit(); err != nil {
		return oauthState{}, err
	}
	st.ExpiresAt, err = time.Parse(time.RFC3339Nano, exp)
	if err != nil {
		return oauthState{}, errState
	}
	if !st.ExpiresAt.After(time.Now()) {
		return oauthState{}, errState
	}
	return st, nil
}

func (s *store) upsertGrant(ctx context.Context, c connection) error {
	_, err := s.db.ExecContext(ctx, `
INSERT INTO connections (id, username, provider, token, folder_id, folder_name, generation, status, imported, skipped, failed, last_error, updated_at)
VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
ON CONFLICT(username, provider) DO UPDATE SET
  token = excluded.token,
  status = excluded.status,
  last_error = '',
  generation = connections.generation + 1,
  updated_at = excluded.updated_at`,
		c.ID, c.Username, c.Provider, c.Token, c.FolderID, c.FolderName, c.Generation, c.Status,
		c.Imported, c.Skipped, c.Failed, c.LastError, c.UpdatedAt.UTC().Format(time.RFC3339Nano))
	return err
}

func (s *store) saveToken(ctx context.Context, id string, generation int64, token []byte) error {
	res, err := s.db.ExecContext(ctx, `UPDATE connections SET token = ?, updated_at = ? WHERE id = ? AND generation = ?`,
		token, time.Now().UTC().Format(time.RFC3339Nano), id, generation)
	if err != nil {
		return err
	}
	n, err := res.RowsAffected()
	if err != nil {
		return err
	}
	if n != 1 {
		return errRestart
	}
	return nil
}

func (s *store) get(ctx context.Context, username, provider string) (connection, error) {
	return scanConn(s.db.QueryRowContext(ctx, `
SELECT id, username, provider, token, folder_id, folder_name, generation, status, imported, skipped, failed, last_error, updated_at
FROM connections WHERE username = ? AND provider = ?`, username, provider))
}

func (s *store) getByID(ctx context.Context, id string) (connection, error) {
	return scanConn(s.db.QueryRowContext(ctx, `
SELECT id, username, provider, token, folder_id, folder_name, generation, status, imported, skipped, failed, last_error, updated_at
FROM connections WHERE id = ?`, id))
}

func (s *store) listUser(ctx context.Context, username string) ([]connection, error) {
	rows, err := s.db.QueryContext(ctx, `
SELECT id, username, provider, token, folder_id, folder_name, generation, status, imported, skipped, failed, last_error, updated_at
FROM connections WHERE username = ? ORDER BY provider`, username)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	var out []connection
	for rows.Next() {
		c, err := scanConn(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, c)
	}
	return out, rows.Err()
}

func (s *store) listImportable(ctx context.Context) ([]connection, error) {
	rows, err := s.db.QueryContext(ctx, `
SELECT id, username, provider, token, folder_id, folder_name, generation, status, imported, skipped, failed, last_error, updated_at
FROM connections WHERE folder_id != '' AND status != ?`, StatusReconnect)
	if err != nil {
		return nil, err
	}
	defer func() { _ = rows.Close() }()
	var out []connection
	for rows.Next() {
		c, err := scanConn(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, c)
	}
	return out, rows.Err()
}

func (s *store) setFolder(ctx context.Context, username, provider, folderID, folderName string) (connection, error) {
	now := time.Now().UTC().Format(time.RFC3339Nano)
	res, err := s.db.ExecContext(ctx, `
UPDATE connections SET folder_id = ?, folder_name = ?, generation = generation + 1, status = ?, imported = 0, skipped = 0, failed = 0, last_error = '', updated_at = ?
WHERE username = ? AND provider = ?`, folderID, folderName, StatusImporting, now, username, provider)
	if err != nil {
		return connection{}, err
	}
	n, _ := res.RowsAffected()
	if n == 0 {
		return connection{}, errNotFound
	}
	return s.get(ctx, username, provider)
}

func (s *store) setStatus(ctx context.Context, id string, generation int64, status, lastError string, imported, skipped, failed int) error {
	return execGeneration(ctx, s.db, `
UPDATE connections SET status = ?, last_error = ?, imported = ?, skipped = ?, failed = ?, updated_at = ?
WHERE id = ? AND generation = ?`, status, lastError, imported, skipped, failed, time.Now().UTC().Format(time.RFC3339Nano), id, generation)
}

func (s *store) setReconnect(ctx context.Context, id string, generation int64, imported, skipped, failed int) error {
	return execGeneration(ctx, s.db, `
UPDATE connections SET status = ?, last_error = ?, imported = ?, skipped = ?, failed = ?, generation = generation + 1, updated_at = ?
WHERE id = ? AND generation = ?`, StatusReconnect, "reconnect required", imported, skipped, failed, time.Now().UTC().Format(time.RFC3339Nano), id, generation)
}

func execGeneration(ctx context.Context, db *sql.DB, query string, args ...any) error {
	res, err := db.ExecContext(ctx, query, args...)
	if err != nil {
		return err
	}
	n, err := res.RowsAffected()
	if err != nil {
		return err
	}
	if n != 1 {
		return errRestart
	}
	return nil
}

func (s *store) delete(ctx context.Context, username, provider string) (connection, error) {
	c, err := s.get(ctx, username, provider)
	if err != nil {
		return connection{}, err
	}
	if _, err := s.db.ExecContext(ctx, `DELETE FROM ingest_ledger WHERE connection_id = ?`, c.ID); err != nil {
		return connection{}, err
	}
	if _, err := s.db.ExecContext(ctx, `DELETE FROM connections WHERE id = ?`, c.ID); err != nil {
		return connection{}, err
	}
	return c, nil
}

func (s *store) ledgerHit(ctx context.Context, connID, remoteID, fingerprint string) (bool, error) {
	var got string
	err := s.db.QueryRowContext(ctx, `
SELECT fingerprint FROM ingest_ledger WHERE connection_id = ? AND remote_id = ?`, connID, remoteID).Scan(&got)
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	return got == fingerprint, nil
}

func (s *store) ledgerPut(ctx context.Context, connID, remoteID, fingerprint, basename string) error {
	_, err := s.db.ExecContext(ctx, `
INSERT INTO ingest_ledger (connection_id, remote_id, fingerprint, basename)
VALUES (?, ?, ?, ?)
ON CONFLICT(connection_id, remote_id) DO UPDATE SET fingerprint = excluded.fingerprint, basename = excluded.basename`,
		connID, remoteID, fingerprint, basename)
	return err
}

type rowScanner interface {
	Scan(dest ...any) error
}

func scanConn(row rowScanner) (connection, error) {
	var c connection
	var updated string
	err := row.Scan(&c.ID, &c.Username, &c.Provider, &c.Token, &c.FolderID, &c.FolderName, &c.Generation, &c.Status, &c.Imported, &c.Skipped, &c.Failed, &c.LastError, &updated)
	if errors.Is(err, sql.ErrNoRows) {
		return connection{}, errNotFound
	}
	if err != nil {
		return connection{}, err
	}
	c.UpdatedAt, _ = time.Parse(time.RFC3339Nano, updated)
	return c, nil
}
