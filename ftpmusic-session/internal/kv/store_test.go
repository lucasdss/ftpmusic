package kv

import (
	"context"
	"path/filepath"
	"testing"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/model"
)

func TestCASConflictAndIdempotentClientTag(t *testing.T) {
	dir := t.TempDir()
	store, err := Open(filepath.Join(dir, "session.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	ctx := context.Background()

	now := time.Now().UTC()
	doc := model.SessionDocument{
		ID:       "s1",
		JoinCode: "abc123",
		HostUser: "host",
		Revision: 1,
		Members:  []model.Member{{MemberID: "m1", Username: "host", Role: model.RoleHost, JoinedAt: now}},
		Queue:    nil,
		Transport: model.Transport{
			State:     model.TransportStopped,
			UpdatedAt: now,
		},
		CreatedAt:      now,
		ExpiresAt:      now.Add(time.Hour),
		LastActivityAt: now,
	}
	if err := store.PutSession(ctx, doc, "", model.HostCreds{User: "host", Password: "x"}); err != nil {
		t.Fatal(err)
	}

	next, _, applied, err := store.Mutate(ctx, "s1", 1, "tag-1", func(cur model.SessionDocument) (model.SessionDocument, []model.Change, error) {
		cur.Queue = append(cur.Queue, model.QueueEntry{EntryID: "e1", TrackID: "t1", QueuedBy: "host"})
		return cur, []model.Change{{Type: "queue_add"}}, nil
	})
	if err != nil || !applied || next.Revision != 2 || len(next.Queue) != 1 {
		t.Fatalf("mutate failed: err=%v applied=%v rev=%d queue=%d", err, applied, next.Revision, len(next.Queue))
	}

	// Wrong revision → conflict with snapshot.
	cur, _, applied, err := store.Mutate(ctx, "s1", 1, "tag-2", func(cur model.SessionDocument) (model.SessionDocument, []model.Change, error) {
		return cur, nil, nil
	})
	if err != ErrConflict || applied {
		t.Fatalf("expected conflict, got err=%v applied=%v", err, applied)
	}
	if cur.Revision != 2 {
		t.Fatalf("conflict snapshot revision=%d", cur.Revision)
	}

	// Same clientTag → idempotent success, no double add.
	again, changes, applied, err := store.Mutate(ctx, "s1", 2, "tag-1", func(cur model.SessionDocument) (model.SessionDocument, []model.Change, error) {
		cur.Queue = append(cur.Queue, model.QueueEntry{EntryID: "e2", TrackID: "t2", QueuedBy: "host"})
		return cur, []model.Change{{Type: "queue_add"}}, nil
	})
	if err != nil || !applied {
		t.Fatalf("idempotent tag failed: err=%v applied=%v", err, applied)
	}
	if len(changes) != 0 || again.Revision != 2 || len(again.Queue) != 1 {
		t.Fatalf("idempotent should not re-apply: rev=%d queue=%d changes=%d", again.Revision, len(again.Queue), len(changes))
	}
}

func TestExpireIdle(t *testing.T) {
	dir := t.TempDir()
	store, err := Open(filepath.Join(dir, "session.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	ctx := context.Background()
	now := time.Now().UTC()
	old := now.Add(-5 * time.Hour)
	doc := model.SessionDocument{
		ID: "old", JoinCode: "oldcode", HostUser: "h", Revision: 1,
		CreatedAt: old, ExpiresAt: old.Add(time.Hour), LastActivityAt: old,
		Transport: model.Transport{State: model.TransportStopped, UpdatedAt: old},
	}
	if err := store.PutSession(ctx, doc, "", model.HostCreds{User: "h"}); err != nil {
		t.Fatal(err)
	}
	ids, err := store.ExpireIdle(ctx, now.Add(-4*time.Hour))
	if err != nil {
		t.Fatal(err)
	}
	if len(ids) != 1 || ids[0] != "old" {
		t.Fatalf("ids=%v", ids)
	}
	_, _, err = store.GetSession(ctx, "old")
	if err != ErrNotFound {
		t.Fatalf("expected not found, got %v", err)
	}
}
