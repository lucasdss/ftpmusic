package party

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/auth"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/kv"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/model"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/sse"
)

func testService(t *testing.T) (*Service, *kv.Store) {
	t.Helper()
	store, err := kv.Open(filepath.Join(t.TempDir(), "s.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = store.Close() })
	gw, err := proxy.New("http://127.0.0.1:9")
	if err != nil {
		t.Fatal(err)
	}
	svc := NewService(store, sse.NewHub(), gw, auth.NewValidator(gw, time.Minute), 4*time.Hour, 45*time.Second, "http://example.test", 30)
	return svc, store
}

func seedSession(t *testing.T, store *kv.Store, doc model.SessionDocument, pinHash string) {
	t.Helper()
	now := time.Now().UTC()
	if doc.CreatedAt.IsZero() {
		doc.CreatedAt = now
		doc.LastActivityAt = now
		doc.ExpiresAt = now.Add(time.Hour)
	}
	if err := store.PutSession(context.Background(), doc, pinHash, model.HostCreds{User: doc.HostUser}); err != nil {
		t.Fatal(err)
	}
}

func TestResolvePinRequired(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	hash, err := auth.HashPIN("1234")
	if err != nil {
		t.Fatal(err)
	}
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "aabbccddee", HostUser: "host", Revision: 1, PinRequired: true,
		Transport: model.Transport{State: TransportStopped, UpdatedAt: time.Now().UTC()},
	}, hash)
	resp, err := svc.Resolve(ctx, "aabbccddee")
	if err != nil {
		t.Fatal(err)
	}
	if !resp.PinRequired || resp.SessionID != "s1" {
		t.Fatalf("%+v", resp)
	}
}

func TestJoinInvalidPIN(t *testing.T) {
	svc, store := testService(t)
	hash, _ := auth.HashPIN("1234")
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "aabbccddee", HostUser: "host", Revision: 1, PinRequired: true,
		Transport: model.Transport{State: TransportStopped, UpdatedAt: time.Now().UTC()},
	}, hash)
	_, err := svc.Join(context.Background(), "s1", JoinRequest{JoinCode: "aabbccddee", Pin: "0000", DisplayName: "Ada"})
	if err != ErrInvalidPIN {
		t.Fatalf("err=%v", err)
	}
}

func TestSeekRequiresPlaybackACL(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		Permissions: Permissions{GuestsCanControlPlayback: false, GuestsCanSkip: true},
		Queue:       []QueueEntry{{EntryID: "e1", TrackID: "t1"}},
		Transport:   Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", PositionMs: 0, UpdatedAt: time.Now().UTC()},
	}, "")
	guest := kv.MemberRecord{SessionID: "s1", MemberID: "g1", Username: "guest", Role: RoleGuest}
	pos := int64(5000)
	_, err := svc.ApplyTransport(ctx, "s1", guest, TransportOp{Op: "seek", PositionMs: &pos, ExpectedRevision: 1})
	if err != ErrForbidden {
		t.Fatalf("expected forbidden, got %v", err)
	}
	// Host can always seek.
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	next, err := svc.ApplyTransport(ctx, "s1", host, TransportOp{Op: "seek", PositionMs: &pos, ExpectedRevision: 1})
	if err != nil {
		t.Fatal(err)
	}
	if next.Transport.PositionMs != 5000 {
		t.Fatalf("position=%d", next.Transport.PositionMs)
	}
}

func TestSetVolumeACLAndClamp(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		Permissions: Permissions{GuestsCanControlPlayback: false},
		Queue:       []QueueEntry{{EntryID: "e1", TrackID: "t1"}},
		Transport:   Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", PositionMs: 9000, UpdatedAt: time.Now().UTC()},
	}, "")
	guest := kv.MemberRecord{SessionID: "s1", MemberID: "g1", Username: "guest", Role: RoleGuest}
	vol := 0.4
	_, err := svc.ApplyTransport(ctx, "s1", guest, TransportOp{Op: "setVolume", Volume: &vol, ExpectedRevision: 1})
	if err != ErrForbidden {
		t.Fatalf("expected forbidden, got %v", err)
	}
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	hi := 1.5
	next, err := svc.ApplyTransport(ctx, "s1", host, TransportOp{Op: "setVolume", Volume: &hi, ExpectedRevision: 1})
	if err != nil {
		t.Fatal(err)
	}
	if next.Transport.Volume == nil || *next.Transport.Volume != 1 {
		t.Fatalf("volume=%v", next.Transport.Volume)
	}
	if next.Transport.PositionMs != 9000 {
		t.Fatalf("setVolume must not zero position: %d", next.Transport.PositionMs)
	}
}

func TestKickRevokesMemberToken(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		Members: []Member{
			{MemberID: "h", Username: "host", Role: RoleHost},
			{MemberID: "g1", Username: "guest", Role: RoleGuest},
		},
		Transport: Transport{State: TransportStopped, UpdatedAt: time.Now().UTC()},
	}, "")
	tokenHash := auth.HashToken("guest-token-xyz")
	if err := store.PutMember(ctx, kv.MemberRecord{
		SessionID: "s1", MemberID: "g1", Username: "guest", Role: RoleGuest, TokenHash: tokenHash,
	}); err != nil {
		t.Fatal(err)
	}
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	client := svc.Hub.Subscribe("s1", "guest", "g1")
	t.Cleanup(func() { svc.Hub.Unsubscribe(client) })
	_, err := svc.Kick(ctx, "s1", host, KickRequest{MemberID: "g1", ExpectedRevision: 1})
	if err != nil {
		t.Fatal(err)
	}
	_, err = store.GetMember(ctx, tokenHash)
	if err != kv.ErrNotFound {
		t.Fatalf("expected token revoked, got %v", err)
	}
	if _, err := svc.MemberFromToken(ctx, "guest-token-xyz"); !errors.Is(err, kv.ErrNotFound) {
		t.Fatalf("MemberFromToken after kick: %v", err)
	}
	if svc.Hub.MemberClientCount("s1", "g1") != 0 {
		t.Fatal("expected SSE unsubscribe on kick")
	}
}

func TestJoinThenKickMemberFromToken(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "joinjoin01", HostUser: "host", Revision: 1,
		Members: []Member{
			{MemberID: "h", Username: "host", Role: RoleHost},
		},
		Transport: Transport{State: TransportStopped, UpdatedAt: time.Now().UTC()},
	}, "")
	join, err := svc.Join(ctx, "s1", JoinRequest{JoinCode: "joinjoin01", DisplayName: "Ada"})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := svc.MemberFromToken(ctx, join.MemberToken); err != nil {
		t.Fatalf("pre-kick MemberFromToken: %v", err)
	}
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	if _, err := svc.Kick(ctx, "s1", host, KickRequest{MemberID: join.MemberID, ExpectedRevision: join.Session.Revision}); err != nil {
		t.Fatal(err)
	}
	if _, err := svc.MemberFromToken(ctx, join.MemberToken); !errors.Is(err, kv.ErrNotFound) {
		t.Fatalf("post-kick MemberFromToken: %v", err)
	}
}

func TestJoinDoorRateLimited(t *testing.T) {
	svc, store := testService(t)
	svc.JoinRate = 3
	hash, _ := auth.HashPIN("1234")
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "ratecode01", HostUser: "host", Revision: 1, PinRequired: true,
		Transport: Transport{State: TransportStopped, UpdatedAt: time.Now().UTC()},
	}, hash)
	ctx := context.Background()
	for i := 0; i < 3; i++ {
		_, err := svc.Join(ctx, "s1", JoinRequest{JoinCode: "ratecode01", Pin: "0000"})
		if err != ErrInvalidPIN {
			t.Fatalf("attempt %d: %v", i, err)
		}
	}
	_, err := svc.Join(ctx, "s1", JoinRequest{JoinCode: "ratecode01", Pin: "0000"})
	if err != ErrRateLimited {
		t.Fatalf("want ErrRateLimited, got %v", err)
	}
}

func TestResolveDoorRateLimited(t *testing.T) {
	svc, _ := testService(t)
	svc.JoinRate = 2
	ctx := context.Background()
	for i := 0; i < 2; i++ {
		_, err := svc.Resolve(ctx, "missingcode")
		if !errors.Is(err, kv.ErrNotFound) {
			t.Fatalf("attempt %d: %v", i, err)
		}
	}
	_, err := svc.Resolve(ctx, "missingcode")
	if err != ErrRateLimited {
		t.Fatalf("want ErrRateLimited, got %v", err)
	}
}

func TestHeartbeatBroadcastsProjectionWithoutRevisionBump(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	now := time.Now().UTC()
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 3,
		PlaybackNode: &PlaybackNode{DeviceID: "phone-1", LastSeen: now.Add(-time.Second)},
		Transport:    Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", PositionMs: 100, UpdatedAt: now},
	}, "")
	client := svc.Hub.Subscribe("s1", "member", "g1")
	t.Cleanup(func() { svc.Hub.Unsubscribe(client) })

	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	pos := int64(4200)
	// TransportState / EntryID in the request must not clobber CAS intent (C8).
	if err := svc.Heartbeat(ctx, "s1", host, HeartbeatRequest{
		PositionMs: &pos, TransportState: TransportPaused, EntryID: "e-other", TrackID: "t-other",
	}); err != nil {
		t.Fatal(err)
	}
	doc, _, err := store.GetSession(ctx, "s1")
	if err != nil {
		t.Fatal(err)
	}
	if doc.Revision != 3 {
		t.Fatalf("revision bumped: %d", doc.Revision)
	}
	// Different entryId → position must stay (same-entry guard).
	if doc.Transport.PositionMs != 100 {
		t.Fatalf("position clobbered across entry: %d", doc.Transport.PositionMs)
	}
	if doc.Transport.State != TransportPlaying {
		t.Fatalf("state clobbered: %s", doc.Transport.State)
	}
	if doc.Transport.EntryID != "e1" {
		t.Fatalf("entryId clobbered: %s", doc.Transport.EntryID)
	}
	// Same-entry heartbeat updates position only.
	if err := svc.Heartbeat(ctx, "s1", host, HeartbeatRequest{
		PositionMs: &pos, TransportState: TransportPaused, EntryID: "e1",
	}); err != nil {
		t.Fatal(err)
	}
	doc, _, err = store.GetSession(ctx, "s1")
	if err != nil {
		t.Fatal(err)
	}
	if doc.Transport.PositionMs != 4200 {
		t.Fatalf("position=%d", doc.Transport.PositionMs)
	}
	if doc.Transport.State != TransportPlaying {
		t.Fatalf("state must remain CAS SoT: %s", doc.Transport.State)
	}
	select {
	case ev := <-client.Events():
		if ev.Name != "projection" {
			t.Fatalf("event=%s", ev.Name)
		}
		proj, ok := ev.Data.(ProjectionEvent)
		if !ok {
			t.Fatalf("projection payload=%T", ev.Data)
		}
		if proj.UpdatedAt.IsZero() {
			t.Fatal("projection missing updatedAt")
		}
	case <-time.After(2 * time.Second):
		t.Fatal("no projection event")
	}
}

func TestHeartbeatAcceptsSameTrackPositionWhenEntryIdDrifts(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	then := time.Now().UTC().Add(-10 * time.Second)
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 5,
		PlaybackNode: &PlaybackNode{DeviceID: "phone-1", LastSeen: then},
		Transport:    Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", PositionMs: 87_618, UpdatedAt: then},
	}, "")
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	pos := int64(141_326)
	if err := svc.Heartbeat(ctx, "s1", host, HeartbeatRequest{
		PositionMs: &pos, EntryID: "e-other", TrackID: "t1", TransportUpdatedAt: then,
	}); err != nil {
		t.Fatal(err)
	}
	doc, _, err := store.GetSession(ctx, "s1")
	if err != nil {
		t.Fatal(err)
	}
	if doc.Transport.PositionMs != pos {
		t.Fatalf("position=%d", doc.Transport.PositionMs)
	}
	if doc.Transport.EntryID != "e1" {
		t.Fatalf("entry changed: %s", doc.Transport.EntryID)
	}
}

func TestHeartbeatKeepsSeekPosition(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	seekAt := time.Now().UTC().Add(-200 * time.Millisecond)
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 11,
		PlaybackNode: &PlaybackNode{DeviceID: "phone-1", LastSeen: seekAt},
		Transport:    Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", PositionMs: 128_885, UpdatedAt: seekAt},
	}, "")
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	stale := int64(24_665)

	// Sampled before the seek: must not pull the playhead back.
	if err := svc.Heartbeat(ctx, "s1", host, HeartbeatRequest{
		PositionMs: &stale, EntryID: "e1", TransportUpdatedAt: seekAt.Add(-2 * time.Second),
	}); err != nil {
		t.Fatal(err)
	}
	doc, _, err := store.GetSession(ctx, "s1")
	if err != nil {
		t.Fatal(err)
	}
	if doc.Revision != 11 || doc.Transport.PositionMs != 128_885 {
		t.Fatalf("stale sample clobbered rev=%d pos=%d", doc.Revision, doc.Transport.PositionMs)
	}
	if !doc.Transport.UpdatedAt.Equal(seekAt) {
		t.Fatalf("updatedAt moved on rejected sample: %s", doc.Transport.UpdatedAt)
	}

	// Same document, player has not reached the seek yet.
	if err := svc.Heartbeat(ctx, "s1", host, HeartbeatRequest{
		PositionMs: &stale, EntryID: "e1", TransportUpdatedAt: seekAt,
	}); err != nil {
		t.Fatal(err)
	}
	doc, _, err = store.GetSession(ctx, "s1")
	if err != nil {
		t.Fatal(err)
	}
	if doc.Transport.PositionMs != 128_885 {
		t.Fatalf("unsettled sample clobbered pos=%d", doc.Transport.PositionMs)
	}

	// Playhead near the seek is the confirming projection.
	settled := int64(129_200)
	if err := svc.Heartbeat(ctx, "s1", host, HeartbeatRequest{
		PositionMs: &settled, EntryID: "e1", TransportUpdatedAt: seekAt,
	}); err != nil {
		t.Fatal(err)
	}
	doc, _, err = store.GetSession(ctx, "s1")
	if err != nil {
		t.Fatal(err)
	}
	if doc.Transport.PositionMs != 129_200 {
		t.Fatalf("settled position=%d", doc.Transport.PositionMs)
	}
}

func TestHeartbeatFarSampleAfterSeekGuard(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	// One second past the seek guard so this is the escape hatch, not the zero-timestamp shortcut.
	updatedAt := time.Now().UTC().Add(-heartbeatSeekGuard - time.Second)
	const seekMs int64 = 128_885
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 11,
		PlaybackNode: &PlaybackNode{DeviceID: "phone-1", LastSeen: updatedAt},
		Transport:    Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", PositionMs: seekMs, UpdatedAt: updatedAt},
	}, "")
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	far := int64(24_665)
	if err := svc.Heartbeat(ctx, "s1", host, HeartbeatRequest{
		PositionMs: &far, EntryID: "e1", TrackID: "t1", TransportUpdatedAt: updatedAt,
	}); err != nil {
		t.Fatal(err)
	}
	doc, _, err := store.GetSession(ctx, "s1")
	if err != nil {
		t.Fatal(err)
	}
	if doc.Revision != 11 {
		t.Fatalf("revision bumped: %d", doc.Revision)
	}
	if doc.Transport.PositionMs != far {
		t.Fatalf("far sample after seek guard did not move playhead: %d", doc.Transport.PositionMs)
	}
	if !doc.Transport.UpdatedAt.After(updatedAt) {
		t.Fatalf("accepted sample left updatedAt at %s", doc.Transport.UpdatedAt)
	}
}

func TestRejectedHeartbeatUpdatesLastSeenNotPlayhead(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	seekAt := time.Now().UTC().Add(-200 * time.Millisecond)
	seenAt := seekAt.Add(-time.Minute)
	const seekMs int64 = 128_885
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 11,
		PlaybackNode: &PlaybackNode{DeviceID: "phone-1", LastSeen: seenAt},
		Transport:    Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", PositionMs: seekMs, UpdatedAt: seekAt},
	}, "")
	client := svc.Hub.Subscribe("s1", "member", "g1")
	t.Cleanup(func() { svc.Hub.Unsubscribe(client) })

	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	stale := int64(24_665)
	if err := svc.Heartbeat(ctx, "s1", host, HeartbeatRequest{
		PositionMs: &stale, EntryID: "e1", TrackID: "t1",
		TransportUpdatedAt: seekAt.Add(-2 * time.Second),
	}); err != nil {
		t.Fatal(err)
	}
	doc, _, err := store.GetSession(ctx, "s1")
	if err != nil {
		t.Fatal(err)
	}
	if doc.Transport.PositionMs != seekMs {
		t.Fatalf("rejected sample moved position to %d", doc.Transport.PositionMs)
	}
	if !doc.Transport.UpdatedAt.Equal(seekAt) {
		t.Fatalf("rejected sample moved updatedAt to %s", doc.Transport.UpdatedAt)
	}
	if doc.PlaybackNode == nil || !doc.PlaybackNode.LastSeen.After(seenAt) {
		t.Fatalf("lastSeen=%v", doc.PlaybackNode)
	}
	select {
	case ev := <-client.Events():
		if ev.Name != "projection" {
			t.Fatalf("event=%s", ev.Name)
		}
		proj, ok := ev.Data.(ProjectionEvent)
		if !ok {
			t.Fatalf("projection payload=%T", ev.Data)
		}
		if proj.PositionMs != seekMs {
			t.Fatalf("projection position=%d", proj.PositionMs)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("no projection event")
	}
}

func TestRemoveCurrentEntryRepairsTransport(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	now := time.Now().UTC()
	doc := model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		Permissions: Permissions{GuestsCanReorder: true},
		Queue: []QueueEntry{
			{EntryID: "e1", TrackID: "t1"},
			{EntryID: "e2", TrackID: "t2"},
			{EntryID: "e3", TrackID: "t3"},
		},
		Transport: Transport{State: TransportPlaying, EntryID: "e2", TrackID: "t2", PositionMs: 9000, UpdatedAt: now},
	}
	seedSession(t, store, doc, "")
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}

	next, err := svc.ApplyQueue(ctx, "s1", host, QueueOp{Op: "remove", EntryID: "e2", ExpectedRevision: 1})
	if err != nil {
		t.Fatal(err)
	}
	if len(next.Queue) != 2 {
		t.Fatalf("queue=%d", len(next.Queue))
	}
	if next.Transport.EntryID != "e3" || next.Transport.TrackID != "t3" {
		t.Fatalf("transport=%+v", next.Transport)
	}
	if next.Transport.PositionMs != 0 {
		t.Fatalf("position not reset: %d", next.Transport.PositionMs)
	}

	next, err = svc.ApplyQueue(ctx, "s1", host, QueueOp{Op: "remove", EntryID: "e3", ExpectedRevision: next.Revision})
	if err != nil {
		t.Fatal(err)
	}
	if next.Transport.EntryID != "e1" {
		t.Fatalf("expected fallback to e1, got %+v", next.Transport)
	}

	next, err = svc.ApplyQueue(ctx, "s1", host, QueueOp{Op: "remove", EntryID: "e1", ExpectedRevision: next.Revision})
	if err != nil {
		t.Fatal(err)
	}
	if next.Transport.EntryID != "" || next.Transport.State != TransportStopped {
		t.Fatalf("expected stopped empty, got %+v", next.Transport)
	}
}

func TestPlayEntrySeatsTransport(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		Permissions: Permissions{GuestsCanControlPlayback: true},
		Queue: []QueueEntry{
			{EntryID: "e1", TrackID: "t1"},
			{EntryID: "e2", TrackID: "t2"},
		},
		Transport: Transport{State: TransportPaused, EntryID: "e1", TrackID: "t1", PositionMs: 100, UpdatedAt: time.Now().UTC()},
	}, "")
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	pos := int64(2500)
	next, err := svc.ApplyTransport(ctx, "s1", host, TransportOp{
		Op: "playEntry", EntryID: "e2", PositionMs: &pos, ExpectedRevision: 1,
	})
	if err != nil {
		t.Fatal(err)
	}
	if next.Transport.EntryID != "e2" || next.Transport.TrackID != "t2" {
		t.Fatalf("transport=%+v", next.Transport)
	}
	if next.Transport.State != TransportPlaying {
		t.Fatalf("state=%s", next.Transport.State)
	}
	if next.Transport.PositionMs != 2500 {
		t.Fatalf("position=%d", next.Transport.PositionMs)
	}

	guest := kv.MemberRecord{SessionID: "s1", MemberID: "g1", Username: "guest", Role: RoleGuest}
	// Flip ACL off and ensure guest playEntry is forbidden.
	seedSession(t, store, model.SessionDocument{
		ID: "s2", JoinCode: "code654321", HostUser: "host", Revision: 1,
		Permissions: Permissions{GuestsCanControlPlayback: false},
		Queue:       []QueueEntry{{EntryID: "e1", TrackID: "t1"}},
		Transport:   Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", UpdatedAt: time.Now().UTC()},
	}, "")
	guest.SessionID = "s2"
	_, err = svc.ApplyTransport(ctx, "s2", guest, TransportOp{Op: "playEntry", EntryID: "e1", ExpectedRevision: 1})
	if err != ErrForbidden {
		t.Fatalf("expected forbidden, got %v", err)
	}
}

func TestNormalizeListeningModeDefault(t *testing.T) {
	if NormalizeListeningMode("") != ListeningModeHostSpeaker {
		t.Fatal("empty should default host_speaker")
	}
	if NormalizeListeningMode("nope") != ListeningModeHostSpeaker {
		t.Fatal("unknown should default host_speaker")
	}
	if NormalizeListeningMode(ListeningModeListenAlong) != ListeningModeListenAlong {
		t.Fatal("listen_along should stick")
	}
}

func TestListenAlongGuestQueueForbidden(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		ListeningMode: ListeningModeListenAlong,
		Permissions:   Permissions{GuestsCanReorder: true, GuestsCanControlPlayback: true},
		Queue:         []QueueEntry{{EntryID: "e1", TrackID: "t1"}},
		Transport:     Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", UpdatedAt: time.Now().UTC()},
	}, "")
	guest := kv.MemberRecord{SessionID: "s1", MemberID: "g1", Username: "guest", Role: RoleGuest}
	_, err := svc.ApplyQueue(ctx, "s1", guest, QueueOp{Op: "remove", EntryID: "e1", ExpectedRevision: 1})
	if err != ErrForbidden {
		t.Fatalf("want ErrForbidden, got %v", err)
	}
	_, err = svc.ApplyTransport(ctx, "s1", guest, TransportOp{Op: "pause", ExpectedRevision: 1})
	if err != ErrForbidden {
		t.Fatalf("transport want ErrForbidden, got %v", err)
	}
}

func TestCreateSuggestionRequiresListenAlong(t *testing.T) {
	svc, store := testService(t)
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		ListeningMode: ListeningModeHostSpeaker,
		Transport:     Transport{State: TransportStopped, UpdatedAt: time.Now().UTC()},
	}, "")
	guest := kv.MemberRecord{SessionID: "s1", MemberID: "g1", Username: "guest", Role: RoleGuest}
	_, err := svc.CreateSuggestion(context.Background(), "s1", guest, CreateSuggestionRequest{TrackID: "t1"})
	if err != ErrSuggestMode {
		t.Fatalf("want ErrSuggestMode, got %v", err)
	}
}

func TestCreateSuggestionRequiresTrackOrAlbumXOR(t *testing.T) {
	svc, store := testService(t)
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		ListeningMode: ListeningModeListenAlong,
		Transport:     Transport{State: TransportStopped, UpdatedAt: time.Now().UTC()},
	}, "")
	guest := kv.MemberRecord{SessionID: "s1", MemberID: "g1", Username: "guest", Role: RoleGuest}
	_, err := svc.CreateSuggestion(context.Background(), "s1", guest, CreateSuggestionRequest{})
	if err == nil || err.Error() != "trackId or albumId required" {
		t.Fatalf("want xor error, got %v", err)
	}
	_, err = svc.CreateSuggestion(context.Background(), "s1", guest, CreateSuggestionRequest{TrackID: "t1", AlbumID: "al1"})
	if err == nil || err.Error() != "trackId or albumId required" {
		t.Fatalf("want xor error for both, got %v", err)
	}
}

func TestCreateAndResolveAlbumSuggestion(t *testing.T) {
	nd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.Contains(r.URL.Path, "getAlbum") {
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","album":{"id":"al1","name":"Debut","artist":"Ada","coverArt":"c1","song":[
				{"id":"t1","title":"One","artist":"Ada","album":"Debut","coverArt":"c1","duration":10},
				{"id":"t2","title":"Two","artist":"Ada","album":"Debut","coverArt":"c1","duration":12}
			]}}}`))
			return
		}
		if strings.Contains(r.URL.Path, "getSong") {
			id := r.URL.Query().Get("id")
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","song":{"id":"` + id + `","title":"S","artist":"A","album":"Debut","coverArt":"c1","duration":10}}}`))
			return
		}
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok"}}`))
	}))
	t.Cleanup(nd.Close)

	store, err := kv.Open(filepath.Join(t.TempDir(), "s.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = store.Close() })
	gw, err := proxy.New(nd.URL)
	if err != nil {
		t.Fatal(err)
	}
	svc := NewService(store, sse.NewHub(), gw, auth.NewValidator(gw, time.Minute), 4*time.Hour, 45*time.Second, "http://example.test", 30)
	ctx := context.Background()
	now := time.Now().UTC()
	doc := model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		ListeningMode: ListeningModeListenAlong,
		Members: []Member{
			{MemberID: "h", Username: "host", Role: RoleHost, JoinedAt: now},
			{MemberID: "g1", Username: "guest", DisplayName: "Ada", Role: RoleGuest, JoinedAt: now},
		},
		Transport:      Transport{State: TransportStopped, UpdatedAt: now},
		CreatedAt:      now,
		LastActivityAt: now,
		ExpiresAt:      now.Add(time.Hour),
	}
	if err := store.PutSession(ctx, doc, "", model.HostCreds{User: "host", Password: "x", Client: "test", Version: "1.16.1"}); err != nil {
		t.Fatal(err)
	}

	guest := kv.MemberRecord{SessionID: "s1", MemberID: "g1", Username: "guest", Role: RoleGuest}
	sug, err := svc.CreateSuggestion(ctx, "s1", guest, CreateSuggestionRequest{AlbumID: "al1"})
	if err != nil {
		t.Fatal(err)
	}
	if sug.Kind != SuggestionKindAlbum || sug.AlbumID != "al1" || sug.TrackCount != 2 || sug.TrackID != "t1" {
		t.Fatalf("album sug: %+v", sug)
	}

	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	next, ev, err := svc.ResolveSuggestion(ctx, "s1", host, sug.ID, ResolveSuggestionRequest{
		Action: SuggestionAdd, ExpectedRevision: 1,
	})
	if err != nil {
		t.Fatal(err)
	}
	if ev.Status != SuggestionAccepted {
		t.Fatalf("ev=%+v", ev)
	}
	if len(next.Queue) != 2 || next.Queue[0].TrackID != "t1" || next.Queue[1].TrackID != "t2" {
		t.Fatalf("queue=%+v", next.Queue)
	}
}

func TestAuthorizeQueueStreamModeAndACL(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	guest := kv.MemberRecord{SessionID: "s1", MemberID: "g1", Username: "guest", Role: RoleGuest}

	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		ListeningMode: ListeningModeHostSpeaker,
		Queue:         []QueueEntry{{EntryID: "e1", TrackID: "t1"}},
		Transport:     Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", UpdatedAt: time.Now().UTC()},
	}, "")
	if err := svc.AuthorizeQueueStream(ctx, "s1", guest, "t1"); err != ErrStreamMode {
		t.Fatalf("mode A: want ErrStreamMode, got %v", err)
	}

	seedSession(t, store, model.SessionDocument{
		ID: "s2", JoinCode: "code654321", HostUser: "host", Revision: 1,
		ListeningMode: ListeningModeListenAlong,
		Queue:         []QueueEntry{{EntryID: "e1", TrackID: "t1"}},
		Transport:     Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", UpdatedAt: time.Now().UTC()},
	}, "")
	guest.SessionID = "s2"
	if err := svc.AuthorizeQueueStream(ctx, "s2", guest, "t1"); err != nil {
		t.Fatalf("mode B queued: %v", err)
	}
	if err := svc.AuthorizeQueueStream(ctx, "s2", guest, "other"); err != ErrStreamTrackNotInQueue {
		t.Fatalf("mode B non-queued: want ErrStreamTrackNotInQueue, got %v", err)
	}
}

func TestApplyQueueSameEntryStampsHeartbeatPosition(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	now := time.Now().UTC()
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		Permissions:  Permissions{GuestsCanReorder: true},
		PlaybackNode: &PlaybackNode{DeviceID: "phone-1", LastSeen: now},
		Queue: []QueueEntry{
			{EntryID: "e1", TrackID: "t1"},
			{EntryID: "e2", TrackID: "t2"},
			{EntryID: "e3", TrackID: "t3"},
		},
		Transport: Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", PositionMs: 100, UpdatedAt: now},
	}, "")
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	pos := int64(12_345)
	if err := svc.Heartbeat(ctx, "s1", host, HeartbeatRequest{PositionMs: &pos, TransportState: TransportPlaying}); err != nil {
		t.Fatal(err)
	}
	to := 2
	next, err := svc.ApplyQueue(ctx, "s1", host, QueueOp{
		Op: "move", EntryID: "e3", ToIndex: &to, ExpectedRevision: 1,
	})
	if err != nil {
		t.Fatal(err)
	}
	if next.Transport.EntryID != "e1" {
		t.Fatalf("entry changed: %+v", next.Transport)
	}
	if next.Transport.PositionMs != 12_345 {
		t.Fatalf("expected stamped heartbeat position, got %d", next.Transport.PositionMs)
	}
}

func TestGuestMoveWithoutReorderACLForbidden(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		Permissions: Permissions{GuestsCanReorder: false},
		Queue: []QueueEntry{
			{EntryID: "e1", TrackID: "t1"},
			{EntryID: "e2", TrackID: "t2"},
		},
		Transport: Transport{State: TransportStopped, UpdatedAt: time.Now().UTC()},
	}, "")
	guest := kv.MemberRecord{SessionID: "s1", MemberID: "g1", Username: "guest", Role: RoleGuest}
	to := 0
	_, err := svc.ApplyQueue(ctx, "s1", guest, QueueOp{
		Op: "move", EntryID: "e2", ToIndex: &to, ExpectedRevision: 1,
	})
	if err != ErrForbidden {
		t.Fatalf("want ErrForbidden, got %v", err)
	}
}

func TestResolveTrackPlayNow_seatsAfterIdempotentAddRetry(t *testing.T) {
	// playEntry 409 after a committed suggest-{id} add: CAS retry must still
	// seat playEntry instead of accepting with transport left on the old track.
	nd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		id := r.URL.Query().Get("id")
		if id == "" {
			id = "t9"
		}
		_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","version":"1.16.1","song":{"id":"` + id + `","title":"Song","artist":"A","coverArt":"c1","duration":10}}}`))
	}))
	t.Cleanup(nd.Close)
	svc, store := serviceWithND(t, nd.URL)
	ctx := context.Background()
	now := time.Now().UTC()
	doc := model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		ListeningMode: ListeningModeListenAlong,
		Permissions:   Permissions{GuestsCanReorder: true, GuestsCanControlPlayback: true},
		Queue:         []QueueEntry{{EntryID: "e1", TrackID: "t1", Band: BandContext}},
		Transport:     Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", UpdatedAt: now},
		CreatedAt:     now, LastActivityAt: now, ExpiresAt: now.Add(time.Hour),
	}
	if err := store.PutSession(ctx, doc, "", model.HostCreds{User: "host", Password: "x", Client: "test", Version: "1.16.1"}); err != nil {
		t.Fatal(err)
	}
	sugID := "sug-retry-play"
	if err := store.PutSuggestion(ctx, Suggestion{
		ID: sugID, SessionID: "s1", TrackID: "t9", Title: "Song", Kind: SuggestionKindTrack,
		SuggestedByMemberID: "g1", Status: SuggestionPending, CreatedAt: now,
	}); err != nil {
		t.Fatal(err)
	}
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}

	// Simulate first attempt: queue add committed under suggest-{id}, playEntry failed.
	added, err := svc.ApplyQueue(ctx, "s1", host, QueueOp{
		Op: "add", TrackID: "t9", Band: BandPriority, ExpectedRevision: 1, ClientTag: "suggest-" + sugID,
	})
	if err != nil {
		t.Fatal(err)
	}
	if added.Transport.TrackID != "t1" {
		t.Fatalf("precondition: transport should still be t1, got %+v", added.Transport)
	}

	next, ev, err := svc.ResolveSuggestion(ctx, "s1", host, sugID, ResolveSuggestionRequest{
		Action: SuggestionPlayNow, ExpectedRevision: added.Revision,
	})
	if err != nil {
		t.Fatal(err)
	}
	if ev.Status != SuggestionAccepted {
		t.Fatalf("ev=%+v", ev)
	}
	if next.Transport.TrackID != "t9" {
		t.Fatalf("retry must seat playEntry on t9, got %+v", next.Transport)
	}
	still, err := store.GetSuggestion(ctx, sugID)
	if err != nil {
		t.Fatal(err)
	}
	if still.Status != SuggestionAccepted {
		t.Fatalf("status=%s", still.Status)
	}
}

func TestResolvePlayNowKeepsPendingWhenCASFails(t *testing.T) {
	// F1 contract: failed resolve (before Accepted finalize) must leave suggestion pending
	// so the host can retry. Covers ApplyQueue conflict; playEntry-fail path shares the
	// same no-finalize return.
	nd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","version":"1.16.1","song":{"id":"t9","title":"Song","artist":"A","coverArt":"c1","duration":10}}}`))
	}))
	t.Cleanup(nd.Close)

	store, err := kv.Open(filepath.Join(t.TempDir(), "s.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = store.Close() })
	gw, err := proxy.New(nd.URL)
	if err != nil {
		t.Fatal(err)
	}
	svc := NewService(store, sse.NewHub(), gw, auth.NewValidator(gw, time.Minute), 4*time.Hour, 45*time.Second, "http://example.test", 30)
	ctx := context.Background()
	now := time.Now().UTC()
	doc := model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		ListeningMode: ListeningModeListenAlong,
		Permissions:   Permissions{GuestsCanReorder: true, GuestsCanControlPlayback: true},
		Queue:         []QueueEntry{{EntryID: "e1", TrackID: "t1"}},
		Transport:     Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", UpdatedAt: now},
		CreatedAt:     now, LastActivityAt: now, ExpiresAt: now.Add(time.Hour),
	}
	if err := store.PutSession(ctx, doc, "", model.HostCreds{User: "host", Password: "x", Client: "test", Version: "1.16.1"}); err != nil {
		t.Fatal(err)
	}

	sugID := "sug-f1"
	if err := store.PutSuggestion(ctx, Suggestion{
		ID: sugID, SessionID: "s1", TrackID: "t9", Title: "Song", Kind: SuggestionKindTrack,
		SuggestedByMemberID: "g1", Status: SuggestionPending, CreatedAt: now,
	}); err != nil {
		t.Fatal(err)
	}

	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	_, _, err = svc.ResolveSuggestion(ctx, "s1", host, sugID, ResolveSuggestionRequest{
		Action: SuggestionPlayNow, ExpectedRevision: 99,
	})
	if err == nil {
		t.Fatal("expected conflict/error")
	}
	still, err := store.GetSuggestion(ctx, sugID)
	if err != nil {
		t.Fatal(err)
	}
	if still.Status != SuggestionPending {
		t.Fatal("suggestion must remain pending when resolve fails before finalize")
	}
}

func TestJoinRequiresJoinCode(t *testing.T) {
	svc, store := testService(t)
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "aabbccddee", HostUser: "host", Revision: 1,
		Transport: Transport{State: TransportStopped, UpdatedAt: time.Now().UTC()},
	}, "")
	_, err := svc.Join(context.Background(), "s1", JoinRequest{DisplayName: "Ada"})
	if err != ErrInvalidJoinCode {
		t.Fatalf("empty joinCode: err=%v", err)
	}
	_, err = svc.Join(context.Background(), "s1", JoinRequest{JoinCode: "wrongcode1", DisplayName: "Ada"})
	if err != ErrInvalidJoinCode {
		t.Fatalf("mismatch: err=%v", err)
	}
	resp, err := svc.Join(context.Background(), "s1", JoinRequest{JoinCode: "aabbccddee", DisplayName: "Ada"})
	if err != nil {
		t.Fatal(err)
	}
	if resp.MemberID == "" || resp.MemberToken == "" {
		t.Fatalf("%+v", resp)
	}
}

func TestKickRejectsSelfAndHost(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		Members: []Member{
			{MemberID: "h", Username: "host", Role: RoleHost},
			{MemberID: "g1", Username: "guest", Role: RoleGuest},
		},
		Transport: Transport{State: TransportStopped, UpdatedAt: time.Now().UTC()},
	}, "")
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	if _, err := svc.Kick(ctx, "s1", host, KickRequest{MemberID: "h", ExpectedRevision: 1}); err != ErrForbidden {
		t.Fatalf("self kick: %v", err)
	}
	// Second host-role member must also be protected.
	seedSession(t, store, model.SessionDocument{
		ID: "s2", JoinCode: "code654321", HostUser: "host", Revision: 1,
		Members: []Member{
			{MemberID: "h", Username: "host", Role: RoleHost},
			{MemberID: "h2", Username: "host2", Role: RoleHost},
		},
		Transport: Transport{State: TransportStopped, UpdatedAt: time.Now().UTC()},
	}, "")
	host.SessionID = "s2"
	if _, err := svc.Kick(ctx, "s2", host, KickRequest{MemberID: "h2", ExpectedRevision: 1}); err != ErrForbidden {
		t.Fatalf("kick host role: %v", err)
	}
}

func TestHeartbeatFailsWithoutPlaybackNode(t *testing.T) {
	svc, store := testService(t)
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		Transport: Transport{State: TransportStopped, UpdatedAt: time.Now().UTC()},
	}, "")
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	pos := int64(1)
	if err := svc.Heartbeat(context.Background(), "s1", host, HeartbeatRequest{PositionMs: &pos}); err != ErrNoPlaybackLease {
		t.Fatalf("err=%v", err)
	}
}

func TestRunGCClearsSuggestionsOnExpire(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	now := time.Now().UTC()
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		Transport:      Transport{State: TransportStopped, UpdatedAt: now},
		CreatedAt:      now.Add(-time.Hour),
		LastActivityAt: now, // idle-fresh
		ExpiresAt:      now.Add(-time.Second),
	}, "")
	if err := store.PutSuggestion(ctx, Suggestion{
		ID: "sug1", SessionID: "s1", TrackID: "t1", Kind: SuggestionKindTrack,
		SuggestedByMemberID: "g1", Status: SuggestionPending, CreatedAt: now,
	}); err != nil {
		t.Fatal(err)
	}

	ids, err := store.ListIdleExpired(ctx, now.Add(-4*time.Hour), now)
	if err != nil {
		t.Fatal(err)
	}
	if len(ids) != 1 || ids[0] != "s1" {
		t.Fatalf("ids=%v", ids)
	}
	for _, id := range ids {
		if err := svc.archiveAndDelete(ctx, id, "idle_ttl"); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := store.GetSuggestion(ctx, "sug1"); !errors.Is(err, kv.ErrNotFound) {
		t.Fatalf("live suggestion should be deleted after archive, err=%v", err)
	}
	hist, err := store.ListHistoryForHost(ctx, "host")
	if err != nil {
		t.Fatal(err)
	}
	if len(hist) != 1 {
		t.Fatalf("want 1 history row, got %d", len(hist))
	}
}

func TestPriorityInsertIndexFIFO(t *testing.T) {
	q := []QueueEntry{
		{EntryID: "e0", TrackID: "cur", Band: BandContext},
		{EntryID: "e1", TrackID: "p1", Band: BandPriority},
		{EntryID: "e2", TrackID: "ctx", Band: BandContext},
	}
	if got := priorityInsertIndex(q, "e0"); got != 2 {
		t.Fatalf("after transport+priority: got %d want 2", got)
	}
	// No transport → insert at index 0, then skip a leading PRIORITY run only.
	leading := []QueueEntry{
		{EntryID: "p0", TrackID: "p0", Band: BandPriority},
		{EntryID: "p1", TrackID: "p1", Band: BandPriority},
		{EntryID: "c0", TrackID: "c0", Band: BandContext},
	}
	if got := priorityInsertIndex(leading, ""); got != 2 {
		t.Fatalf("no transport leading PRIORITY: got %d want 2", got)
	}
	empty := []QueueEntry{{EntryID: "e0", TrackID: "cur", Band: BandContext}}
	if got := priorityInsertIndex(empty, "e0"); got != 1 {
		t.Fatalf("empty priority block: got %d want 1", got)
	}
}

func ndSongServer(t *testing.T) *httptest.Server {
	t.Helper()
	nd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		id := r.URL.Query().Get("id")
		if id == "" {
			id = "t?"
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","version":"1.16.1","song":{"id":"` + id + `","title":"` + id + `","artist":"A","coverArt":"c1","duration":10}}}`))
	}))
	t.Cleanup(nd.Close)
	return nd
}

func serviceWithND(t *testing.T, ndURL string) (*Service, *kv.Store) {
	t.Helper()
	store, err := kv.Open(filepath.Join(t.TempDir(), "s.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = store.Close() })
	gw, err := proxy.New(ndURL)
	if err != nil {
		t.Fatal(err)
	}
	svc := NewService(store, sse.NewHub(), gw, auth.NewValidator(gw, time.Minute), 4*time.Hour, 45*time.Second, "http://example.test", 30)
	return svc, store
}

func TestApplyQueuePrioritySequentialPreservesOrder(t *testing.T) {
	nd := ndSongServer(t)
	svc, store := serviceWithND(t, nd.URL)
	ctx := context.Background()
	now := time.Now().UTC()
	if err := store.PutSession(ctx, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		Queue: []QueueEntry{
			{EntryID: "e0", TrackID: "cur", Band: BandContext},
			{EntryID: "eC", TrackID: "later", Band: BandContext},
		},
		Transport:      Transport{State: TransportPlaying, EntryID: "e0", TrackID: "cur", UpdatedAt: now},
		CreatedAt:      now,
		LastActivityAt: now,
		ExpiresAt:      now.Add(time.Hour),
	}, "", model.HostCreds{User: "host", Password: "x", Client: "test", Version: "1.16.1"}); err != nil {
		t.Fatal(err)
	}
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}

	rev := int64(1)
	for _, tid := range []string{"a1", "a2", "a3"} {
		next, err := svc.ApplyQueue(ctx, "s1", host, QueueOp{
			Op: "add", TrackID: tid, Band: BandPriority, ExpectedRevision: rev, ClientTag: "add-" + tid,
		})
		if err != nil {
			t.Fatal(err)
		}
		rev = next.Revision
	}
	doc, _, err := store.GetSession(ctx, "s1")
	if err != nil {
		t.Fatal(err)
	}
	ids := make([]string, len(doc.Queue))
	for i, e := range doc.Queue {
		ids[i] = e.TrackID
	}
	want := []string{"cur", "a1", "a2", "a3", "later"}
	if len(ids) != len(want) {
		t.Fatalf("queue=%v want %v", ids, want)
	}
	for i := range want {
		if ids[i] != want[i] {
			t.Fatalf("queue=%v want %v", ids, want)
		}
	}
}

func TestResolveAlbumPlayNextPreservesOrder(t *testing.T) {
	nd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.Contains(r.URL.Path, "getAlbum") {
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","album":{"id":"al1","name":"Debut","artist":"Ada","coverArt":"c1","song":[
				{"id":"t1","title":"One","artist":"Ada","album":"Debut","coverArt":"c1","duration":10},
				{"id":"t2","title":"Two","artist":"Ada","album":"Debut","coverArt":"c1","duration":12},
				{"id":"t3","title":"Three","artist":"Ada","album":"Debut","coverArt":"c1","duration":14}
			]}}}`))
			return
		}
		id := r.URL.Query().Get("id")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","song":{"id":"` + id + `","title":"S","artist":"A","coverArt":"c1","duration":10}}}`))
	}))
	t.Cleanup(nd.Close)
	svc, store := serviceWithND(t, nd.URL)
	ctx := context.Background()
	now := time.Now().UTC()
	doc := model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		ListeningMode: ListeningModeListenAlong,
		Members: []Member{
			{MemberID: "h", Username: "host", Role: RoleHost, JoinedAt: now},
			{MemberID: "g1", Username: "guest", DisplayName: "Ada", Role: RoleGuest, JoinedAt: now},
		},
		Queue: []QueueEntry{
			{EntryID: "e0", TrackID: "cur", Band: BandContext},
			{EntryID: "eC", TrackID: "later", Band: BandContext},
		},
		Transport:      Transport{State: TransportPlaying, EntryID: "e0", TrackID: "cur", UpdatedAt: now},
		CreatedAt:      now,
		LastActivityAt: now,
		ExpiresAt:      now.Add(time.Hour),
	}
	if err := store.PutSession(ctx, doc, "", model.HostCreds{User: "host", Password: "x", Client: "test", Version: "1.16.1"}); err != nil {
		t.Fatal(err)
	}
	guest := kv.MemberRecord{SessionID: "s1", MemberID: "g1", Username: "guest", Role: RoleGuest}
	sug, err := svc.CreateSuggestion(ctx, "s1", guest, CreateSuggestionRequest{AlbumID: "al1"})
	if err != nil {
		t.Fatal(err)
	}
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	next, ev, err := svc.ResolveSuggestion(ctx, "s1", host, sug.ID, ResolveSuggestionRequest{
		Action: SuggestionPlayNext, ExpectedRevision: 1,
	})
	if err != nil {
		t.Fatal(err)
	}
	if ev.Status != SuggestionAccepted {
		t.Fatalf("ev=%+v", ev)
	}
	ids := make([]string, len(next.Queue))
	for i, e := range next.Queue {
		ids[i] = e.TrackID
	}
	want := []string{"cur", "t1", "t2", "t3", "later"}
	if len(ids) != len(want) {
		t.Fatalf("queue=%v want %v", ids, want)
	}
	for i := range want {
		if ids[i] != want[i] {
			t.Fatalf("queue=%v want %v", ids, want)
		}
	}
}

func TestResolveAlbumPlayNowOrderAndPlayEntry(t *testing.T) {
	nd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.Contains(r.URL.Path, "getAlbum") {
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","album":{"id":"al1","name":"Debut","artist":"Ada","coverArt":"c1","song":[
				{"id":"t1","title":"One","artist":"Ada","album":"Debut","coverArt":"c1","duration":10},
				{"id":"t2","title":"Two","artist":"Ada","album":"Debut","coverArt":"c1","duration":12}
			]}}}`))
			return
		}
		id := r.URL.Query().Get("id")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","song":{"id":"` + id + `","title":"S","artist":"A","coverArt":"c1","duration":10}}}`))
	}))
	t.Cleanup(nd.Close)
	svc, store := serviceWithND(t, nd.URL)
	ctx := context.Background()
	now := time.Now().UTC()
	doc := model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "host", Revision: 1,
		ListeningMode: ListeningModeListenAlong,
		Members: []Member{
			{MemberID: "h", Username: "host", Role: RoleHost, JoinedAt: now},
			{MemberID: "g1", Username: "guest", DisplayName: "Ada", Role: RoleGuest, JoinedAt: now},
		},
		Queue:          []QueueEntry{{EntryID: "e0", TrackID: "cur", Band: BandContext}},
		Transport:      Transport{State: TransportPlaying, EntryID: "e0", TrackID: "cur", UpdatedAt: now},
		CreatedAt:      now,
		LastActivityAt: now,
		ExpiresAt:      now.Add(time.Hour),
	}
	if err := store.PutSession(ctx, doc, "", model.HostCreds{User: "host", Password: "x", Client: "test", Version: "1.16.1"}); err != nil {
		t.Fatal(err)
	}
	guest := kv.MemberRecord{SessionID: "s1", MemberID: "g1", Username: "guest", Role: RoleGuest}
	sug, err := svc.CreateSuggestion(ctx, "s1", guest, CreateSuggestionRequest{AlbumID: "al1"})
	if err != nil {
		t.Fatal(err)
	}
	host := kv.MemberRecord{SessionID: "s1", MemberID: "h", Username: "host", Role: RoleHost}
	next, ev, err := svc.ResolveSuggestion(ctx, "s1", host, sug.ID, ResolveSuggestionRequest{
		Action: SuggestionPlayNow, ExpectedRevision: 1,
	})
	if err != nil {
		t.Fatal(err)
	}
	if ev.Status != SuggestionAccepted {
		t.Fatalf("ev=%+v", ev)
	}
	ids := make([]string, len(next.Queue))
	for i, e := range next.Queue {
		ids[i] = e.TrackID
	}
	// play_now inserts PRIORITY after current then playEntry(first album track)
	want := []string{"cur", "t1", "t2"}
	if len(ids) != len(want) {
		t.Fatalf("queue=%v want %v", ids, want)
	}
	for i := range want {
		if ids[i] != want[i] {
			t.Fatalf("queue=%v want %v", ids, want)
		}
	}
	if next.Transport.TrackID != "t1" || next.Transport.EntryID == "e0" {
		t.Fatalf("transport should play first album track, got %+v", next.Transport)
	}
}

func TestArchiveAndHistoryHostScoped(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	now := time.Now().UTC()
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: "code123456", HostUser: "HostUser", Revision: 1,
		Members: []Member{
			{MemberID: "h", Username: "HostUser", DisplayName: "Host", Role: RoleHost, JoinedAt: now},
			{MemberID: "g1", Username: "guest:g1", DisplayName: "Ada", Role: RoleGuest, JoinedAt: now},
		},
		Transport: Transport{State: TransportPlaying, TrackID: "t1", EntryID: "e1", UpdatedAt: now},
		Queue:     []QueueEntry{{EntryID: "e1", TrackID: "t1", Title: "Song", Artist: "A"}},
		CreatedAt: now.Add(-time.Hour), LastActivityAt: now, ExpiresAt: now.Add(time.Hour),
	}, "")
	if err := store.PutSuggestion(ctx, Suggestion{
		ID: "sug1", SessionID: "s1", TrackID: "t2", Kind: SuggestionKindTrack,
		SuggestedByMemberID: "g1", SuggestedByName: "Ada", Status: SuggestionPending, CreatedAt: now,
	}); err != nil {
		t.Fatal(err)
	}
	_ = store.AppendPlayedTrack(ctx, "s1", PlayedTrack{
		TrackID: "t1", EntryID: "e1", Title: "Song", Artist: "A", StartedAt: now, Source: "transport",
	})
	if err := svc.archiveAndDelete(ctx, "s1", "host_ended"); err != nil {
		t.Fatal(err)
	}
	items, err := store.ListHistoryForHost(ctx, "hostuser")
	if err != nil {
		t.Fatal(err)
	}
	if len(items) != 1 {
		t.Fatalf("items=%d", len(items))
	}
	detail, err := store.GetHistoryDetail(ctx, items[0].ID, "HOSTUSER")
	if err != nil {
		t.Fatal(err)
	}
	if len(detail.Members) != 2 || len(detail.Suggestions) != 1 || len(detail.Played) != 1 {
		t.Fatalf("detail=%+v", detail)
	}
	if _, err := store.GetHistoryDetail(ctx, items[0].ID, "someone-else"); !errors.Is(err, kv.ErrNotFound) {
		t.Fatalf("wrong host should miss, err=%v", err)
	}
}

func TestJoinRejectsIdleAndHardStopWithoutRefreshingActivity(t *testing.T) {
	svc, store := testService(t)
	svc.IdleTTL = 30 * time.Minute
	store.IdleTTL = svc.IdleTTL
	ctx := context.Background()
	idleAt := time.Now().UTC().Add(-31 * time.Minute)
	seedSession(t, store, model.SessionDocument{
		ID: "idle", JoinCode: "idlecode01", HostUser: "host", Revision: 1,
		Members:   []Member{{MemberID: "h", Username: "host", Role: RoleHost}},
		CreatedAt: idleAt, LastActivityAt: idleAt, ExpiresAt: time.Now().UTC().Add(time.Hour),
		Transport: Transport{State: TransportPaused, UpdatedAt: idleAt},
	}, "")
	before, _, err := store.GetSession(ctx, "idle")
	if err != nil {
		t.Fatal(err)
	}
	_, err = svc.Join(ctx, "idle", JoinRequest{JoinCode: "idlecode01", DisplayName: "Ada"})
	if !errors.Is(err, kv.ErrSessionEnded) {
		t.Fatalf("idle join err=%v", err)
	}
	after, _, err := store.GetSession(ctx, "idle")
	if err != nil {
		t.Fatal(err)
	}
	if !after.LastActivityAt.Equal(before.LastActivityAt) || len(after.Members) != 1 {
		t.Fatalf("idle join refreshed the party: %+v", after)
	}
	if _, err := svc.Resolve(ctx, "idlecode01"); !errors.Is(err, kv.ErrNotFound) {
		t.Fatalf("idle resolve err=%v", err)
	}

	past := time.Now().UTC().Add(-time.Minute)
	seedSession(t, store, model.SessionDocument{
		ID: "hard", JoinCode: "hardcode01", HostUser: "host", Revision: 1,
		Members:   []Member{{MemberID: "h", Username: "host", Role: RoleHost}},
		CreatedAt: past.Add(-time.Hour), LastActivityAt: time.Now().UTC(), ExpiresAt: past,
		Transport: Transport{State: TransportPlaying, UpdatedAt: time.Now().UTC()},
	}, "")
	_, err = svc.Join(ctx, "hard", JoinRequest{JoinCode: "hardcode01", DisplayName: "Ada"})
	if !errors.Is(err, kv.ErrSessionEnded) {
		t.Fatalf("hard-stop join err=%v", err)
	}
}

func TestJoinCapsCountGuestsNotTheHost(t *testing.T) {
	svc, store := testService(t)
	svc.MaxPartyGuests = 2
	svc.MaxGuests = 3
	ctx := context.Background()
	guests := []Member{
		{MemberID: "h", Username: "host", Role: RoleHost},
		{MemberID: "g1", Username: "g1", Role: RoleGuest},
		{MemberID: "g2", Username: "g2", Role: RoleGuest},
	}
	seedSession(t, store, model.SessionDocument{
		ID: "full", JoinCode: "fullcode01", HostUser: "host", Revision: 1,
		Members: guests,
	}, "")
	_, err := svc.Join(ctx, "full", JoinRequest{JoinCode: "fullcode01", DisplayName: "Ada"})
	if !errors.Is(err, kv.ErrPartyFull) {
		t.Fatalf("party cap err=%v", err)
	}

	seedSession(t, store, model.SessionDocument{
		ID: "open", JoinCode: "opencode001", HostUser: "host", Revision: 1,
		Members: []Member{{MemberID: "h2", Username: "host", Role: RoleHost}},
	}, "")
	seedSession(t, store, model.SessionDocument{
		ID: "others", JoinCode: "othercode1", HostUser: "host", Revision: 1,
		Members: []Member{
			{MemberID: "h3", Username: "host", Role: RoleHost},
			{MemberID: "g3", Username: "g3", Role: RoleGuest},
			{MemberID: "g4", Username: "g4", Role: RoleGuest},
			{MemberID: "g5", Username: "g5", Role: RoleGuest},
		},
	}, "")
	_, err = svc.Join(ctx, "open", JoinRequest{JoinCode: "opencode001", DisplayName: "Ada"})
	if !errors.Is(err, kv.ErrServerFull) {
		t.Fatalf("server cap err=%v", err)
	}
}

func TestJoinGlobalCapSkipsEndedSessions(t *testing.T) {
	svc, store := testService(t)
	svc.MaxPartyGuests = 5
	svc.MaxGuests = 2
	ctx := context.Background()
	past := time.Now().UTC().Add(-time.Hour)
	// Zombie party: hard-expired but not yet GC'd — three guests must not
	// block joins on a live party under a global cap of 2.
	seedSession(t, store, model.SessionDocument{
		ID: "zombie", JoinCode: "zombiecode", HostUser: "host", Revision: 1,
		Members: []Member{
			{MemberID: "zh", Username: "host", Role: RoleHost},
			{MemberID: "zg1", Username: "zg1", Role: RoleGuest},
			{MemberID: "zg2", Username: "zg2", Role: RoleGuest},
			{MemberID: "zg3", Username: "zg3", Role: RoleGuest},
		},
		CreatedAt: past.Add(-time.Hour), LastActivityAt: past, ExpiresAt: past,
	}, "")
	seedSession(t, store, model.SessionDocument{
		ID: "live", JoinCode: "livecode001", HostUser: "host", Revision: 1,
		Members: []Member{{MemberID: "h", Username: "host", Role: RoleHost}},
	}, "")
	_, err := svc.Join(ctx, "live", JoinRequest{JoinCode: "livecode001", DisplayName: "Ada"})
	if err != nil {
		t.Fatalf("live join blocked by ended guests: %v", err)
	}
}

func TestPlayingHeartbeatResetsIdleAndPauseDoesNot(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	past := time.Now().UTC().Add(-20 * time.Minute)
	node := &PlaybackNode{DeviceID: "phone", LastSeen: past}
	seedSession(t, store, model.SessionDocument{
		ID: "play", JoinCode: "playcode01", HostUser: "host", Revision: 1,
		Members:   []Member{{MemberID: "h", Username: "host", Role: RoleHost}},
		CreatedAt: past, LastActivityAt: past, ExpiresAt: time.Now().UTC().Add(time.Hour),
		Transport:    Transport{State: TransportPlaying, EntryID: "e1", TrackID: "t1", UpdatedAt: past},
		PlaybackNode: node,
	}, "")
	host := kv.MemberRecord{SessionID: "play", MemberID: "h", Username: "host", Role: RoleHost}
	if err := svc.Heartbeat(ctx, "play", host, HeartbeatRequest{}); err != nil {
		t.Fatal(err)
	}
	played, _, err := store.GetSession(ctx, "play")
	if err != nil {
		t.Fatal(err)
	}
	if !played.LastActivityAt.After(past.Add(time.Minute)) {
		t.Fatalf("playing heartbeat left activity at %s", played.LastActivityAt)
	}

	seedSession(t, store, model.SessionDocument{
		ID: "pause", JoinCode: "pausecode1", HostUser: "host", Revision: 1,
		Members:   []Member{{MemberID: "h", Username: "host", Role: RoleHost}},
		CreatedAt: past, LastActivityAt: past, ExpiresAt: time.Now().UTC().Add(time.Hour),
		Transport:    Transport{State: TransportPaused, EntryID: "e1", TrackID: "t1", UpdatedAt: past},
		PlaybackNode: node,
	}, "")
	host.SessionID = "pause"
	if err := svc.Heartbeat(ctx, "pause", host, HeartbeatRequest{}); err != nil {
		t.Fatal(err)
	}
	paused, _, err := store.GetSession(ctx, "pause")
	if err != nil {
		t.Fatal(err)
	}
	if !paused.LastActivityAt.Equal(past) {
		t.Fatalf("pause heartbeat moved activity to %s", paused.LastActivityAt)
	}
}
