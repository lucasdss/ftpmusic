package kv

import (
	"context"
	"path/filepath"
	"strings"
	"testing"
	"time"
	"unicode/utf8"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
)

func TestLibrarySessionStartRedeemList(t *testing.T) {
	s := openLibraryKV(t)
	ctx := context.Background()
	id, code, err := s.StartLibrarySession(ctx, "alice", "Phone", time.Minute, time.Minute, time.Hour, 8)
	if err != nil {
		t.Fatal(err)
	}
	if id == "" || len(auth.NormalizeLibraryPairCode(code)) != 8 {
		t.Fatalf("id=%s code=%s", id, code)
	}
	tok, err := s.RedeemLibrarySession(ctx, code, "Mozilla/5.0 Chrome/120", time.Minute, time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	user, err := s.TouchLibrarySession(ctx, tok, time.Minute, time.Hour)
	if err != nil || user != "alice" {
		t.Fatalf("touch %q %v", user, err)
	}
	rows, err := s.ListLibrarySessions(ctx, "alice", auth.HashToken(tok), time.Minute, time.Hour)
	if err != nil || len(rows) != 1 || !rows[0].Current || rows[0].Status != "active" {
		t.Fatalf("list %+v %v", rows, err)
	}
	if rows[0].Label == "" {
		t.Fatal("empty label")
	}
}

func TestLibrarySessionBurnAfterFiveFails(t *testing.T) {
	s := openLibraryKV(t)
	ctx := context.Background()
	_, code, err := s.StartLibrarySession(ctx, "alice", "", time.Minute, time.Minute, time.Hour, 8)
	if err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 5; i++ {
		s.FailLibraryCode(ctx, code)
	}
	if _, err := s.RedeemLibrarySession(ctx, code, "", time.Minute, time.Hour); err != ErrLibraryCode {
		t.Fatalf("err %v", err)
	}
}

func TestLibrarySessionLimit(t *testing.T) {
	s := openLibraryKV(t)
	ctx := context.Background()
	_, c1, _ := s.StartLibrarySession(ctx, "alice", "", time.Minute, time.Minute, time.Hour, 1)
	if _, err := s.RedeemLibrarySession(ctx, c1, "", time.Minute, time.Hour); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.StartLibrarySession(ctx, "alice", "", time.Minute, time.Minute, time.Hour, 1); err != ErrLibrarySessionLimit {
		t.Fatalf("err %v", err)
	}
}

func TestLibrarySessionIdleExpiry(t *testing.T) {
	s := openLibraryKV(t)
	ctx := context.Background()
	_, code, _ := s.StartLibrarySession(ctx, "alice", "", time.Minute, time.Millisecond, time.Hour, 8)
	tok, err := s.RedeemLibrarySession(ctx, code, "", time.Millisecond, time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	time.Sleep(5 * time.Millisecond)
	if _, err := s.TouchLibrarySession(ctx, tok, time.Millisecond, time.Hour); err != ErrNotFound {
		t.Fatalf("err %v", err)
	}
}

func TestLibrarySessionDeletePaths(t *testing.T) {
	s := openLibraryKV(t)
	ctx := context.Background()
	_, c1, _ := s.StartLibrarySession(ctx, "alice", "", time.Minute, time.Minute, time.Hour, 8)
	tok, err := s.RedeemLibrarySession(ctx, c1, "Mozilla/5.0 Firefox/120", time.Minute, time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	rows, err := s.ListLibrarySessions(ctx, "alice", auth.HashToken(tok), time.Minute, time.Hour)
	if err != nil || len(rows) != 1 {
		t.Fatalf("list %+v %v", rows, err)
	}
	if rows[0].Label != "Firefox" && rows[0].Label != "Phone" {
		t.Fatalf("label %q", rows[0].Label)
	}
	if err := s.DeleteLibrarySession(ctx, "bob", rows[0].ID); err != ErrNotFound {
		t.Fatalf("other user %v", err)
	}
	if err := s.DeleteLibrarySession(ctx, "alice", rows[0].ID); err != nil {
		t.Fatal(err)
	}
	if _, err := s.DeleteLibrarySessionByToken(ctx, tok); err != ErrNotFound {
		t.Fatalf("token after delete %v", err)
	}
	_, c2, _ := s.StartLibrarySession(ctx, "alice", "", time.Minute, time.Minute, time.Hour, 8)
	tok2, _ := s.RedeemLibrarySession(ctx, c2, "Mozilla/5.0 (Macintosh) Safari/605", time.Minute, time.Hour)
	id, err := s.DeleteLibrarySessionByToken(ctx, tok2)
	if err != nil || id == "" {
		t.Fatalf("by token %q %v", id, err)
	}
	_, c3, _ := s.StartLibrarySession(ctx, "alice", strings.Repeat("x", 80), time.Minute, time.Minute, time.Hour, 8)
	if err := s.DeleteAllLibrarySessions(ctx, "alice"); err != nil {
		t.Fatal(err)
	}
	rows, err = s.ListLibrarySessions(ctx, "alice", "", time.Minute, time.Hour)
	if err != nil || len(rows) != 0 {
		t.Fatalf("after stop all %+v %v", rows, err)
	}
	_ = c3
}

func TestLibrarySessionMaxAgeExpiry(t *testing.T) {
	s := openLibraryKV(t)
	ctx := context.Background()
	_, code, _ := s.StartLibrarySession(ctx, "alice", "", time.Minute, time.Hour, time.Millisecond, 8)
	tok, err := s.RedeemLibrarySession(ctx, code, "", time.Hour, time.Millisecond)
	if err != nil {
		t.Fatal(err)
	}
	time.Sleep(5 * time.Millisecond)
	if _, err := s.TouchLibrarySession(ctx, tok, time.Hour, time.Millisecond); err != ErrNotFound {
		t.Fatalf("err %v", err)
	}
}

func TestLibrarySessionTrimLabelRunes(t *testing.T) {
	s := openLibraryKV(t)
	ctx := context.Background()
	label := strings.Repeat("é", 80)
	_, _, err := s.StartLibrarySession(ctx, "alice", label, time.Minute, time.Minute, time.Hour, 8)
	if err != nil {
		t.Fatal(err)
	}
	rows, err := s.ListLibrarySessions(ctx, "alice", "", time.Minute, time.Hour)
	if err != nil || len(rows) != 1 {
		t.Fatalf("list %+v %v", rows, err)
	}
	if utf8.RuneCountInString(rows[0].Label) != 64 {
		t.Fatalf("label runes=%d %q", utf8.RuneCountInString(rows[0].Label), rows[0].Label)
	}
}

func TestLibrarySessionEmptyToken(t *testing.T) {
	s := openLibraryKV(t)
	if _, err := s.TouchLibrarySession(context.Background(), "", time.Minute, time.Hour); err != ErrNotFound {
		t.Fatalf("err %v", err)
	}
}

func openLibraryKV(t *testing.T) *Store {
	t.Helper()
	s, err := Open(filepath.Join(t.TempDir(), "s.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = s.Close() })
	return s
}
