package party

import (
	"bytes"
	"context"
	"log/slog"
	"strings"
	"testing"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/model"
)

func TestExpireIdleLogsVersionAndNotJoinCode(t *testing.T) {
	svc, store := testService(t)
	ctx := context.Background()
	now := time.Now().UTC()
	const joinCode = "code123456"
	seedSession(t, store, model.SessionDocument{
		ID: "s1", JoinCode: joinCode, HostUser: "host", Revision: 1,
		Transport:      model.Transport{State: model.TransportStopped, UpdatedAt: now},
		CreatedAt:      now.Add(-time.Hour),
		LastActivityAt: now,
		ExpiresAt:      now.Add(-time.Second),
	}, "")

	var buf bytes.Buffer
	prev := slog.Default()
	slog.SetDefault(slog.New(slog.NewJSONHandler(&buf, nil)).With(slog.String("version", "testver")))
	t.Cleanup(func() { slog.SetDefault(prev) })

	svc.expireIdle(ctx)
	line := buf.String()
	for _, want := range []string{`"version":"testver"`, `"msg":"gc"`, `"expired":1`, "s1"} {
		if !strings.Contains(line, want) {
			t.Fatalf("log missing %q: %s", want, line)
		}
	}
	if strings.Contains(line, joinCode) {
		t.Fatalf("join code in gc log: %s", line)
	}

	buf.Reset()
	if err := store.Close(); err != nil {
		t.Fatal(err)
	}
	svc.expireIdle(ctx)
	if !strings.Contains(buf.String(), `"level":"ERROR"`) {
		t.Fatalf("closed store log=%s", buf.String())
	}
	if strings.Contains(buf.String(), joinCode) {
		t.Fatalf("join code in error log: %s", buf.String())
	}
}
