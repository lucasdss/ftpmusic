package sse

import (
	"encoding/json"
	"testing"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/model"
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
