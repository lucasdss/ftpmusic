package kv

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/hex"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
)

const (
	libraryStatusPending = "pending"
	libraryStatusActive  = "active"
)

// LibrarySessionRow is the public list shape (no hashes or codes).
type LibrarySessionRow struct {
	ID        string    `json:"id"`
	Status    string    `json:"status"`
	Label     string    `json:"label"`
	CreatedAt time.Time `json:"createdAt"`
	LastSeen  time.Time `json:"lastSeen"`
	Current   bool      `json:"current"`
}

type libraryRow struct {
	ID            string
	Username      string
	Status        string
	Label         string
	CodeHash      sql.NullString
	TokenHash     sql.NullString
	FailCount     int
	CreatedAt     time.Time
	LastSeen      time.Time
	CodeExpiresAt sql.NullTime
}

// StartLibrarySession mints a pending pairing code. Replaces unused pending only.
func (s *Store) StartLibrarySession(ctx context.Context, username, label string, pairTTL, idle, maxAge time.Duration, limit int) (id, code string, err error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now().UTC()
	if err := s.purgeLibraryLocked(ctx, username, now, idle, maxAge); err != nil {
		return "", "", err
	}
	var n int
	if err := s.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM library_sessions WHERE username = ?`, username).Scan(&n); err != nil {
		return "", "", err
	}
	var pendingID sql.NullString
	_ = s.db.QueryRowContext(ctx, `SELECT id FROM library_sessions WHERE username = ? AND status = ?`, username, libraryStatusPending).Scan(&pendingID)
	if pendingID.Valid {
		n--
	}
	if limit <= 0 {
		limit = 8
	}
	if n >= limit {
		return "", "", ErrLibrarySessionLimit
	}
	code, err = auth.NewLibraryPairCode()
	if err != nil {
		return "", "", err
	}
	id, err = newLibraryID()
	if err != nil {
		return "", "", err
	}
	hash := auth.HashToken(auth.NormalizeLibraryPairCode(code))
	label = trimLabel(label)
	exp := now.Add(pairTTL).Format(time.RFC3339Nano)
	created := now.Format(time.RFC3339Nano)
	if pendingID.Valid {
		_, err = s.db.ExecContext(ctx, `
UPDATE library_sessions SET id = ?, label = ?, code_hash = ?, token_hash = NULL, fail_count = 0,
 created_at = ?, last_seen = ?, code_expires_at = ? WHERE id = ?`,
			id, label, hash, created, created, exp, pendingID.String)
		return id, formatLibraryCode(code), err
	}
	_, err = s.db.ExecContext(ctx, `
INSERT INTO library_sessions (id, username, status, label, code_hash, fail_count, created_at, last_seen, code_expires_at)
VALUES (?, ?, ?, ?, ?, 0, ?, ?, ?)`,
		id, username, libraryStatusPending, label, hash, created, created, exp)
	return id, formatLibraryCode(code), err
}

// RedeemLibrarySession consumes a pending code and returns the raw cookie token.
func (s *Store) RedeemLibrarySession(ctx context.Context, code, ua string, idle, maxAge time.Duration) (token string, err error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now().UTC()
	norm := auth.NormalizeLibraryPairCode(code)
	if len(norm) != 8 {
		return "", ErrLibraryCode
	}
	hash := auth.HashToken(norm)
	row, err := s.scanLibraryByCode(ctx, hash)
	if err != nil {
		return "", ErrLibraryCode
	}
	if row.Status != libraryStatusPending || !row.CodeExpiresAt.Valid || !row.CodeExpiresAt.Time.After(now) {
		_, _ = s.db.ExecContext(ctx, `DELETE FROM library_sessions WHERE id = ?`, row.ID)
		return "", ErrLibraryCode
	}
	if row.FailCount >= 5 {
		_, _ = s.db.ExecContext(ctx, `DELETE FROM library_sessions WHERE id = ?`, row.ID)
		return "", ErrLibraryCode
	}
	token, err = auth.NewMemberToken()
	if err != nil {
		return "", err
	}
	label := row.Label
	if label == "" {
		label = trimLabel(shortUA(ua))
	}
	_, err = s.db.ExecContext(ctx, `
UPDATE library_sessions SET status = ?, token_hash = ?, code_hash = NULL, fail_count = 0, last_seen = ?, label = ?
WHERE id = ?`,
		libraryStatusActive, auth.HashToken(token), now.Format(time.RFC3339Nano), label, row.ID)
	return token, err
}

// FailLibraryCode increments fail_count for a pending code hash and burns at 5.
func (s *Store) FailLibraryCode(ctx context.Context, code string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	hash := auth.HashToken(auth.NormalizeLibraryPairCode(code))
	row, err := s.scanLibraryByCode(ctx, hash)
	if err != nil {
		return
	}
	n := row.FailCount + 1
	if n >= 5 {
		_, _ = s.db.ExecContext(ctx, `DELETE FROM library_sessions WHERE id = ?`, row.ID)
		return
	}
	_, _ = s.db.ExecContext(ctx, `UPDATE library_sessions SET fail_count = ? WHERE id = ?`, n, row.ID)
}

// ListLibrarySessions returns public rows for username after purging expired.
func (s *Store) ListLibrarySessions(ctx context.Context, username, currentTokenHash string, idle, maxAge time.Duration) ([]LibrarySessionRow, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now().UTC()
	if err := s.purgeLibraryLocked(ctx, username, now, idle, maxAge); err != nil {
		return nil, err
	}
	rows, err := s.db.QueryContext(ctx, `
SELECT id, status, label, created_at, last_seen, token_hash FROM library_sessions
WHERE username = ? ORDER BY created_at DESC`, username)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []LibrarySessionRow{}
	for rows.Next() {
		var id, status, label, created, seen string
		var token sql.NullString
		if err := rows.Scan(&id, &status, &label, &created, &seen, &token); err != nil {
			return nil, err
		}
		ct, _ := time.Parse(time.RFC3339Nano, created)
		ls, _ := time.Parse(time.RFC3339Nano, seen)
		cur := currentTokenHash != "" && token.Valid && token.String == currentTokenHash
		out = append(out, LibrarySessionRow{
			ID: id, Status: status, Label: label, CreatedAt: ct, LastSeen: ls, Current: cur,
		})
	}
	return out, rows.Err()
}

// TouchLibrarySession validates a cookie token and slides last_seen.
func (s *Store) TouchLibrarySession(ctx context.Context, token string, idle, maxAge time.Duration) (username string, err error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if token == "" {
		return "", ErrNotFound
	}
	hash := auth.HashToken(token)
	row, err := s.scanLibraryByToken(ctx, hash)
	if err != nil {
		return "", err
	}
	now := time.Now().UTC()
	if expiredLibrary(row, now, idle, maxAge) {
		_, _ = s.db.ExecContext(ctx, `DELETE FROM library_sessions WHERE id = ?`, row.ID)
		return "", ErrNotFound
	}
	_, err = s.db.ExecContext(ctx, `UPDATE library_sessions SET last_seen = ? WHERE id = ?`, now.Format(time.RFC3339Nano), row.ID)
	return row.Username, err
}

// DeleteLibrarySession deletes one row if it belongs to username.
func (s *Store) DeleteLibrarySession(ctx context.Context, username, id string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	res, err := s.db.ExecContext(ctx, `DELETE FROM library_sessions WHERE id = ? AND username = ?`, id, username)
	if err != nil {
		return err
	}
	n, _ := res.RowsAffected()
	if n == 0 {
		return ErrNotFound
	}
	return nil
}

// DeleteLibrarySessionByToken deletes the row for this cookie.
func (s *Store) DeleteLibrarySessionByToken(ctx context.Context, token string) (id string, err error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	hash := auth.HashToken(token)
	row, err := s.scanLibraryByToken(ctx, hash)
	if err != nil {
		return "", err
	}
	_, err = s.db.ExecContext(ctx, `DELETE FROM library_sessions WHERE id = ?`, row.ID)
	return row.ID, err
}

// DeleteAllLibrarySessions drops every row for username.
func (s *Store) DeleteAllLibrarySessions(ctx context.Context, username string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	_, err := s.db.ExecContext(ctx, `DELETE FROM library_sessions WHERE username = ?`, username)
	return err
}

func (s *Store) scanLibraryByCode(ctx context.Context, hash string) (libraryRow, error) {
	return s.scanLibrary(ctx, `SELECT id, username, status, label, code_hash, token_hash, fail_count, created_at, last_seen, code_expires_at
FROM library_sessions WHERE code_hash = ?`, hash)
}

func (s *Store) scanLibraryByToken(ctx context.Context, hash string) (libraryRow, error) {
	return s.scanLibrary(ctx, `SELECT id, username, status, label, code_hash, token_hash, fail_count, created_at, last_seen, code_expires_at
FROM library_sessions WHERE token_hash = ?`, hash)
}

func (s *Store) scanLibrary(ctx context.Context, q, arg string) (libraryRow, error) {
	var r libraryRow
	var created, seen string
	var exp sql.NullString
	err := s.db.QueryRowContext(ctx, q, arg).Scan(
		&r.ID, &r.Username, &r.Status, &r.Label, &r.CodeHash, &r.TokenHash, &r.FailCount, &created, &seen, &exp,
	)
	if err == sql.ErrNoRows {
		return r, ErrNotFound
	}
	if err != nil {
		return r, err
	}
	r.CreatedAt, _ = time.Parse(time.RFC3339Nano, created)
	r.LastSeen, _ = time.Parse(time.RFC3339Nano, seen)
	if exp.Valid {
		t, _ := time.Parse(time.RFC3339Nano, exp.String)
		r.CodeExpiresAt = sql.NullTime{Time: t, Valid: true}
	}
	return r, nil
}

func (s *Store) purgeLibraryLocked(ctx context.Context, username string, now time.Time, idle, maxAge time.Duration) error {
	rows, err := s.db.QueryContext(ctx, `
SELECT id, status, created_at, last_seen, code_expires_at FROM library_sessions WHERE username = ?`, username)
	if err != nil {
		return err
	}
	defer rows.Close()
	var drop []string
	for rows.Next() {
		var id, status, created, seen string
		var exp sql.NullString
		if err := rows.Scan(&id, &status, &created, &seen, &exp); err != nil {
			return err
		}
		r := libraryRow{ID: id, Status: status}
		r.CreatedAt, _ = time.Parse(time.RFC3339Nano, created)
		r.LastSeen, _ = time.Parse(time.RFC3339Nano, seen)
		if exp.Valid {
			t, _ := time.Parse(time.RFC3339Nano, exp.String)
			r.CodeExpiresAt = sql.NullTime{Time: t, Valid: true}
		}
		if expiredLibrary(r, now, idle, maxAge) {
			drop = append(drop, id)
		}
	}
	for _, id := range drop {
		if _, err := s.db.ExecContext(ctx, `DELETE FROM library_sessions WHERE id = ?`, id); err != nil {
			return err
		}
	}
	return nil
}

func expiredLibrary(r libraryRow, now time.Time, idle, maxAge time.Duration) bool {
	if idle <= 0 {
		idle = 15 * time.Minute
	}
	if maxAge <= 0 {
		maxAge = 6 * time.Hour
	}
	if now.Sub(r.CreatedAt) > maxAge {
		return true
	}
	if r.Status == libraryStatusPending {
		if !r.CodeExpiresAt.Valid || !r.CodeExpiresAt.Time.After(now) {
			return true
		}
		return false
	}
	return now.Sub(r.LastSeen) > idle
}

func newLibraryID() (string, error) {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		return "", err
	}
	return hex.EncodeToString(b[:]), nil
}

func trimLabel(s string) string {
	s = strings.TrimSpace(s)
	if utf8.RuneCountInString(s) <= 64 {
		return s
	}
	return string([]rune(s)[:64])
}

func shortUA(ua string) string {
	ua = strings.TrimSpace(ua)
	if ua == "" {
		return "Browser"
	}
	switch {
	case strings.Contains(ua, "Firefox"):
		return "Firefox"
	case strings.Contains(ua, "Edg/"):
		return "Edge"
	case strings.Contains(ua, "Chrome"):
		return "Chrome"
	case strings.Contains(ua, "Safari"):
		return "Safari"
	default:
		if len(ua) > 40 {
			return ua[:40]
		}
		return ua
	}
}

func formatLibraryCode(code string) string {
	code = auth.NormalizeLibraryPairCode(code)
	if len(code) != 8 {
		return code
	}
	return code[:4] + "-" + code[4:]
}
