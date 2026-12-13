package sse

import (
	"bytes"
	"encoding/json"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/model"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
)

func TestBroadcastDeltaOmitsSession(t *testing.T) {
	h := NewHub()
	c := h.Subscribe("s1", "member", "m1")
	t.Cleanup(func() { h.Unsubscribe(c) })

	doc := model.SessionDocument{ID: "s1", Revision: 5, JoinCode: "code"}
	h.BroadcastDelta("s1", model.DeltaEvent{
		Revision: 5,
		Changes:  []model.Change{{Type: "transport", Data: map[string]string{"state": "playing"}}},
		Session:  &doc,
	})
	ev := <-c.Events()
	if ev.Name != "delta" {
		t.Fatalf("name=%s", ev.Name)
	}
	raw, err := json.Marshal(ev.Data)
	if err != nil {
		t.Fatal(err)
	}
	var payload map[string]any
	if err := json.Unmarshal(raw, &payload); err != nil {
		t.Fatal(err)
	}
	if _, ok := payload["session"]; ok {
		t.Fatalf("compact delta must omit session: %s", raw)
	}
	if payload["revision"].(float64) != 5 {
		t.Fatalf("revision=%v", payload["revision"])
	}
}

func TestBroadcastDropsWhenBufferFull(t *testing.T) {
	h := NewHub()
	c := h.Subscribe("s1", "guest", "g1")
	t.Cleanup(func() { h.Unsubscribe(c) })
	// Fill the 16-slot buffer without draining.
	for i := 0; i < 16; i++ {
		h.Broadcast("s1", Event{Name: "delta", Data: map[string]int{"i": i}})
	}
	h.Broadcast("s1", Event{Name: "delta", Data: map[string]int{"i": 99}})
	// No panic; drop path exercised. Drain so Unsubscribe does not block tests.
	drained := 0
	for {
		select {
		case <-c.Events():
			drained++
		default:
			if drained < 16 {
				t.Fatalf("expected 16 queued events, drained=%d", drained)
			}
			return
		}
	}
}

type noFlushResponse struct {
	h http.Header
}

func (n noFlushResponse) Header() http.Header {
	if n.h == nil {
		return http.Header{}
	}
	return n.h
}
func (n noFlushResponse) Write([]byte) (int, error) { return 0, nil }
func (n noFlushResponse) WriteHeader(int)           {}

func TestServeLogsRequestIDWhenStreamingUnsupported(t *testing.T) {
	var buf bytes.Buffer
	prev := slog.Default()
	slog.SetDefault(slog.New(slog.NewJSONHandler(&buf, nil)).With(slog.String("version", "testver")))
	t.Cleanup(func() { slog.SetDefault(prev) })

	req := httptest.NewRequest(http.MethodGet, "/rest/ext/party/sessions/s1/events", nil)
	req.Header.Set(proxy.ClientRequestIDHeader, "abcdef0123456789")
	Serve(noFlushResponse{h: make(http.Header)}, req, nil, time.Second, Event{Name: "welcome"})

	line := buf.String()
	if !strings.Contains(line, `"req":"abcdef0123456789"`) || !strings.Contains(line, "streaming unsupported") {
		t.Fatalf("log=%s", line)
	}
	if !strings.Contains(line, `"version":"testver"`) {
		t.Fatalf("missing version: %s", line)
	}
}
