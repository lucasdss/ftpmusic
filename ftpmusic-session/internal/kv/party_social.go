package kv

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"strings"
	"time"

	"github.com/google/uuid"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/model"
)

const historyRetentionPerHost = 50

// PutSuggestion inserts or replaces a suggestion row.
func (s *Store) PutSuggestion(ctx context.Context, sug model.Suggestion) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	var resolved any
	if sug.ResolvedAt != nil {
		resolved = sug.ResolvedAt.UTC().Format(time.RFC3339Nano)
	}
	_, err := s.db.ExecContext(ctx, `
INSERT INTO suggestions (
  id, session_id, kind, track_id, album_id, track_count, title, artist, cover_id, duration,
  suggested_by_member_id, suggested_by_name, status, action, created_at, resolved_at
) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
ON CONFLICT(id) DO UPDATE SET
  kind=excluded.kind, track_id=excluded.track_id, album_id=excluded.album_id,
  track_count=excluded.track_count, title=excluded.title, artist=excluded.artist,
  cover_id=excluded.cover_id, duration=excluded.duration,
  suggested_by_member_id=excluded.suggested_by_member_id,
  suggested_by_name=excluded.suggested_by_name, status=excluded.status,
  action=excluded.action, resolved_at=excluded.resolved_at`,
		sug.ID, sug.SessionID, string(sug.Kind), sug.TrackID, nullIfEmpty(sug.AlbumID), sug.TrackCount,
		sug.Title, sug.Artist, sug.CoverID, sug.Duration, sug.SuggestedByMemberID, sug.SuggestedByName,
		string(sug.Status), nullIfEmpty(string(sug.Action)),
		sug.CreatedAt.UTC().Format(time.RFC3339Nano), resolved,
	)
	return err
}

// GetSuggestion loads one suggestion by id.
func (s *Store) GetSuggestion(ctx context.Context, id string) (model.Suggestion, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	row := s.db.QueryRowContext(ctx, `
SELECT id, session_id, kind, track_id, COALESCE(album_id,''), track_count, COALESCE(title,''),
  COALESCE(artist,''), COALESCE(cover_id,''), duration, suggested_by_member_id,
  COALESCE(suggested_by_name,''), status, COALESCE(action,''), created_at, resolved_at
FROM suggestions WHERE id = ?`, id)
	return scanSuggestion(row)
}

// ListSuggestions returns all suggestions for a live session, newest first.
func (s *Store) ListSuggestions(ctx context.Context, sessionID string) ([]model.Suggestion, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	rows, err := s.db.QueryContext(ctx, `
SELECT id, session_id, kind, track_id, COALESCE(album_id,''), track_count, COALESCE(title,''),
  COALESCE(artist,''), COALESCE(cover_id,''), duration, suggested_by_member_id,
  COALESCE(suggested_by_name,''), status, COALESCE(action,''), created_at, resolved_at
FROM suggestions WHERE session_id = ? ORDER BY created_at DESC`, sessionID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []model.Suggestion
	for rows.Next() {
		sug, err := scanSuggestionRows(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, sug)
	}
	return out, rows.Err()
}

// SupersedePendingForMember marks pending suggestions for a member as superseded.
func (s *Store) SupersedePendingForMember(ctx context.Context, sessionID, memberID, exceptID string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now().UTC().Format(time.RFC3339Nano)
	_, err := s.db.ExecContext(ctx, `
UPDATE suggestions SET status = ?, action = '', resolved_at = ?
WHERE session_id = ? AND suggested_by_member_id = ? AND status = ? AND id != ?`,
		string(model.SuggestionSuperseded), now, sessionID, memberID, string(model.SuggestionPending), exceptID)
	return err
}

// ResolveSuggestion updates status/action/resolved_at for a suggestion id.
func (s *Store) ResolveSuggestion(ctx context.Context, id string, status model.SuggestionStatus, action model.SuggestionAction, resolvedAt time.Time) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	res, err := s.db.ExecContext(ctx, `
UPDATE suggestions SET status = ?, action = ?, resolved_at = ? WHERE id = ?`,
		string(status), string(action), resolvedAt.UTC().Format(time.RFC3339Nano), id)
	if err != nil {
		return err
	}
	n, _ := res.RowsAffected()
	if n == 0 {
		return ErrNotFound
	}
	return nil
}

// AppendPlayedTrack closes the open played row (if any) and inserts a new one.
func (s *Store) AppendPlayedTrack(ctx context.Context, sessionID string, track model.PlayedTrack) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()

	now := track.StartedAt.UTC()
	if now.IsZero() {
		now = time.Now().UTC()
	}
	_, err = tx.ExecContext(ctx, `
UPDATE played_tracks SET ended_at = ? WHERE session_id = ? AND ended_at IS NULL`,
		now.Format(time.RFC3339Nano), sessionID)
	if err != nil {
		return err
	}
	if track.ID == "" {
		track.ID = uuid.NewString()
	}
	if track.Source == "" {
		track.Source = "transport"
	}
	_, err = tx.ExecContext(ctx, `
INSERT INTO played_tracks (
  id, session_id, track_id, entry_id, title, artist, cover_id, duration, started_at, ended_at, source
) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?)`,
		track.ID, sessionID, track.TrackID, track.EntryID, track.Title, track.Artist, track.CoverID,
		track.Duration, now.Format(time.RFC3339Nano), track.Source)
	if err != nil {
		return err
	}
	return tx.Commit()
}

// ListPlayedTracks returns played rows for a session ordered by start time.
func (s *Store) ListPlayedTracks(ctx context.Context, sessionID string) ([]model.PlayedTrack, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	rows, err := s.db.QueryContext(ctx, `
SELECT id, session_id, track_id, COALESCE(entry_id,''), COALESCE(title,''), COALESCE(artist,''),
  COALESCE(cover_id,''), duration, started_at, ended_at, COALESCE(source,'transport')
FROM played_tracks WHERE session_id = ? ORDER BY started_at ASC`, sessionID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []model.PlayedTrack
	for rows.Next() {
		p, err := scanPlayed(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, p)
	}
	return out, rows.Err()
}

// ArchiveSession writes a host history snapshot then caller should DeleteSession.
func (s *Store) ArchiveSession(ctx context.Context, doc model.SessionDocument, endReason string, endedAt time.Time) (string, error) {
	s.mu.Lock()
	defer s.mu.Unlock()

	suggestions, err := s.listSuggestionsUnlocked(ctx, doc.ID)
	if err != nil {
		return "", err
	}
	played, err := s.listPlayedUnlocked(ctx, doc.ID)
	if err != nil {
		return "", err
	}
	if endedAt.IsZero() {
		endedAt = time.Now().UTC()
	}
	historyID := uuid.NewString()
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback() }()

	_, err = tx.ExecContext(ctx, `
INSERT INTO party_history (
  id, session_id, host_user, join_code, listening_mode, started_at, ended_at, end_reason,
  member_count, played_count, suggest_count
) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		historyID, doc.ID, doc.HostUser, doc.JoinCode, string(doc.ListeningMode),
		doc.CreatedAt.UTC().Format(time.RFC3339Nano), endedAt.UTC().Format(time.RFC3339Nano), endReason,
		len(doc.Members), len(played), len(suggestions),
	)
	if err != nil {
		return "", err
	}
	for _, m := range doc.Members {
		raw, err := json.Marshal(m)
		if err != nil {
			return "", err
		}
		if _, err := tx.ExecContext(ctx, `INSERT INTO party_history_members (history_id, member_json) VALUES (?, ?)`, historyID, string(raw)); err != nil {
			return "", err
		}
	}
	for _, p := range played {
		raw, err := json.Marshal(p)
		if err != nil {
			return "", err
		}
		if _, err := tx.ExecContext(ctx, `INSERT INTO party_history_played (history_id, played_json) VALUES (?, ?)`, historyID, string(raw)); err != nil {
			return "", err
		}
	}
	for _, sug := range suggestions {
		raw, err := json.Marshal(sug)
		if err != nil {
			return "", err
		}
		if _, err := tx.ExecContext(ctx, `INSERT INTO party_history_suggestions (history_id, suggestion_json) VALUES (?, ?)`, historyID, string(raw)); err != nil {
			return "", err
		}
	}
	if err := tx.Commit(); err != nil {
		return "", err
	}

	// Prune outside the insert tx but under store lock.
	if err := s.pruneHistoryUnlocked(ctx, doc.HostUser); err != nil {
		return historyID, err
	}
	return historyID, nil
}

// ListHistoryForHost returns archived parties for a host user (case-insensitive).
func (s *Store) ListHistoryForHost(ctx context.Context, hostUser string) ([]model.PartyHistorySummary, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	rows, err := s.db.QueryContext(ctx, `
SELECT id, session_id, host_user, join_code, listening_mode, started_at, ended_at, end_reason,
  member_count, played_count, suggest_count
FROM party_history WHERE lower(host_user) = lower(?) ORDER BY ended_at DESC`, hostUser)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []model.PartyHistorySummary
	for rows.Next() {
		item, err := scanHistorySummary(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, item)
	}
	return out, rows.Err()
}

// GetHistoryDetail returns one archive if it belongs to hostUser (case-insensitive).
func (s *Store) GetHistoryDetail(ctx context.Context, historyID, hostUser string) (model.PartyHistoryDetail, error) {
	s.mu.Lock()
	defer s.mu.Unlock()

	row := s.db.QueryRowContext(ctx, `
SELECT id, session_id, host_user, join_code, listening_mode, started_at, ended_at, end_reason,
  member_count, played_count, suggest_count
FROM party_history WHERE id = ?`, historyID)
	sum, err := scanHistorySummaryRow(row)
	if errors.Is(err, sql.ErrNoRows) {
		return model.PartyHistoryDetail{}, ErrNotFound
	}
	if err != nil {
		return model.PartyHistoryDetail{}, err
	}
	if !strings.EqualFold(sum.HostUser, hostUser) {
		return model.PartyHistoryDetail{}, ErrNotFound
	}

	detail := model.PartyHistoryDetail{PartyHistorySummary: sum}

	mrows, err := s.db.QueryContext(ctx, `SELECT member_json FROM party_history_members WHERE history_id = ?`, historyID)
	if err != nil {
		return model.PartyHistoryDetail{}, err
	}
	defer mrows.Close()
	for mrows.Next() {
		var raw string
		if err := mrows.Scan(&raw); err != nil {
			return model.PartyHistoryDetail{}, err
		}
		var m model.Member
		if err := json.Unmarshal([]byte(raw), &m); err != nil {
			return model.PartyHistoryDetail{}, err
		}
		detail.Members = append(detail.Members, m)
	}

	prows, err := s.db.QueryContext(ctx, `SELECT played_json FROM party_history_played WHERE history_id = ?`, historyID)
	if err != nil {
		return model.PartyHistoryDetail{}, err
	}
	defer prows.Close()
	for prows.Next() {
		var raw string
		if err := prows.Scan(&raw); err != nil {
			return model.PartyHistoryDetail{}, err
		}
		var p model.PlayedTrack
		if err := json.Unmarshal([]byte(raw), &p); err != nil {
			return model.PartyHistoryDetail{}, err
		}
		detail.Played = append(detail.Played, p)
	}

	srows, err := s.db.QueryContext(ctx, `SELECT suggestion_json FROM party_history_suggestions WHERE history_id = ?`, historyID)
	if err != nil {
		return model.PartyHistoryDetail{}, err
	}
	defer srows.Close()
	for srows.Next() {
		var raw string
		if err := srows.Scan(&raw); err != nil {
			return model.PartyHistoryDetail{}, err
		}
		var sug model.Suggestion
		if err := json.Unmarshal([]byte(raw), &sug); err != nil {
			return model.PartyHistoryDetail{}, err
		}
		detail.Suggestions = append(detail.Suggestions, sug)
	}
	return detail, nil
}

func (s *Store) pruneHistoryUnlocked(ctx context.Context, hostUser string) error {
	rows, err := s.db.QueryContext(ctx, `
SELECT id FROM party_history WHERE lower(host_user) = lower(?) ORDER BY ended_at DESC`, hostUser)
	if err != nil {
		return err
	}
	defer rows.Close()
	var ids []string
	for rows.Next() {
		var id string
		if err := rows.Scan(&id); err != nil {
			return err
		}
		ids = append(ids, id)
	}
	if err := rows.Err(); err != nil {
		return err
	}
	if len(ids) <= historyRetentionPerHost {
		return nil
	}
	for _, id := range ids[historyRetentionPerHost:] {
		if _, err := s.db.ExecContext(ctx, `DELETE FROM party_history_members WHERE history_id = ?`, id); err != nil {
			return err
		}
		if _, err := s.db.ExecContext(ctx, `DELETE FROM party_history_played WHERE history_id = ?`, id); err != nil {
			return err
		}
		if _, err := s.db.ExecContext(ctx, `DELETE FROM party_history_suggestions WHERE history_id = ?`, id); err != nil {
			return err
		}
		if _, err := s.db.ExecContext(ctx, `DELETE FROM party_history WHERE id = ?`, id); err != nil {
			return err
		}
	}
	return nil
}

func (s *Store) listSuggestionsUnlocked(ctx context.Context, sessionID string) ([]model.Suggestion, error) {
	rows, err := s.db.QueryContext(ctx, `
SELECT id, session_id, kind, track_id, COALESCE(album_id,''), track_count, COALESCE(title,''),
  COALESCE(artist,''), COALESCE(cover_id,''), duration, suggested_by_member_id,
  COALESCE(suggested_by_name,''), status, COALESCE(action,''), created_at, resolved_at
FROM suggestions WHERE session_id = ? ORDER BY created_at ASC`, sessionID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []model.Suggestion
	for rows.Next() {
		sug, err := scanSuggestionRows(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, sug)
	}
	return out, rows.Err()
}

func (s *Store) listPlayedUnlocked(ctx context.Context, sessionID string) ([]model.PlayedTrack, error) {
	rows, err := s.db.QueryContext(ctx, `
SELECT id, session_id, track_id, COALESCE(entry_id,''), COALESCE(title,''), COALESCE(artist,''),
  COALESCE(cover_id,''), duration, started_at, ended_at, COALESCE(source,'transport')
FROM played_tracks WHERE session_id = ? ORDER BY started_at ASC`, sessionID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []model.PlayedTrack
	for rows.Next() {
		p, err := scanPlayed(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, p)
	}
	return out, rows.Err()
}

type scannable interface {
	Scan(dest ...any) error
}

func scanSuggestion(row scannable) (model.Suggestion, error) {
	var sug model.Suggestion
	var kind, status, action, created, resolved sql.NullString
	var album sql.NullString
	err := row.Scan(
		&sug.ID, &sug.SessionID, &kind, &sug.TrackID, &album, &sug.TrackCount, &sug.Title, &sug.Artist,
		&sug.CoverID, &sug.Duration, &sug.SuggestedByMemberID, &sug.SuggestedByName, &status, &action,
		&created, &resolved,
	)
	if errors.Is(err, sql.ErrNoRows) {
		return model.Suggestion{}, ErrNotFound
	}
	if err != nil {
		return model.Suggestion{}, err
	}
	sug.Kind = model.SuggestionKind(kind.String)
	if album.Valid {
		sug.AlbumID = album.String
	}
	sug.Status = model.SuggestionStatus(status.String)
	sug.Action = model.SuggestionAction(action.String)
	sug.CreatedAt, _ = parseTime(created.String)
	if resolved.Valid && resolved.String != "" {
		t, _ := parseTime(resolved.String)
		sug.ResolvedAt = &t
	}
	return sug, nil
}

func scanSuggestionRows(rows *sql.Rows) (model.Suggestion, error) {
	return scanSuggestion(rows)
}

func scanPlayed(rows *sql.Rows) (model.PlayedTrack, error) {
	var p model.PlayedTrack
	var started, ended sql.NullString
	err := rows.Scan(
		&p.ID, &p.SessionID, &p.TrackID, &p.EntryID, &p.Title, &p.Artist, &p.CoverID, &p.Duration,
		&started, &ended, &p.Source,
	)
	if err != nil {
		return model.PlayedTrack{}, err
	}
	p.StartedAt, _ = parseTime(started.String)
	if ended.Valid && ended.String != "" {
		t, _ := parseTime(ended.String)
		p.EndedAt = &t
	}
	return p, nil
}

func scanHistorySummary(rows *sql.Rows) (model.PartyHistorySummary, error) {
	return scanHistorySummaryRow(rows)
}

func scanHistorySummaryRow(row scannable) (model.PartyHistorySummary, error) {
	var item model.PartyHistorySummary
	var mode, started, ended string
	err := row.Scan(
		&item.ID, &item.SessionID, &item.HostUser, &item.JoinCode, &mode, &started, &ended, &item.EndReason,
		&item.MemberCount, &item.PlayedCount, &item.SuggestCount,
	)
	if err != nil {
		return model.PartyHistorySummary{}, err
	}
	item.ListeningMode = model.ListeningMode(mode)
	item.StartedAt, _ = parseTime(started)
	item.EndedAt, _ = parseTime(ended)
	return item, nil
}

func parseTime(raw string) (time.Time, error) {
	if raw == "" {
		return time.Time{}, nil
	}
	t, err := time.Parse(time.RFC3339Nano, raw)
	if err != nil {
		return time.Parse(time.RFC3339, raw)
	}
	return t, nil
}
