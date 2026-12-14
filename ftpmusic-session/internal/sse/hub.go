package sse

import (
	"encoding/json"
	"fmt"
	"log/slog"
	"net/http"
	"sync"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/metrics"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/model"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
)

// Client is a single SSE subscriber.
type Client struct {
	SessionID string
	Role      string
	MemberID  string
	ch        chan Event
	done      chan struct{}
}

// Events returns the inbound event channel (for tests and advanced consumers).
func (c *Client) Events() <-chan Event {
	return c.ch
}

// Event is a named SSE payload.
type Event struct {
	Name string
	ID   string
	Data any
}

// Hub fans out party events to SSE subscribers.
type Hub struct {
	mu      sync.RWMutex
	clients map[string]map[*Client]struct{} // sessionID -> clients
}

// NewHub creates an empty SSE hub.
func NewHub() *Hub {
	return &Hub{clients: make(map[string]map[*Client]struct{})}
}

// Subscribe registers a client and returns it. Caller must Unsubscribe when done.
func (h *Hub) Subscribe(sessionID, role, memberID string) *Client {
	c := &Client{
		SessionID: sessionID,
		Role:      role,
		MemberID:  memberID,
		ch:        make(chan Event, 16),
		done:      make(chan struct{}),
	}
	h.mu.Lock()
	if h.clients[sessionID] == nil {
		h.clients[sessionID] = make(map[*Client]struct{})
	}
	h.clients[sessionID][c] = struct{}{}
	h.mu.Unlock()
	metrics.AddSSESubscriber(role, 1)
	return c
}

// Unsubscribe removes a client.
func (h *Hub) Unsubscribe(c *Client) {
	h.mu.Lock()
	removed := h.removeLocked(c)
	h.mu.Unlock()
	if removed {
		metrics.AddSSESubscriber(c.Role, -1)
	}
}

// UnsubscribeMember closes every SSE client for memberID in the session (Kick).
func (h *Hub) UnsubscribeMember(sessionID, memberID string) {
	h.mu.Lock()
	var removed []*Client
	for c := range h.clients[sessionID] {
		if c.MemberID == memberID {
			if h.removeLocked(c) {
				removed = append(removed, c)
			}
		}
	}
	h.mu.Unlock()
	for _, c := range removed {
		metrics.AddSSESubscriber(c.Role, -1)
	}
}

func (h *Hub) removeLocked(c *Client) bool {
	removed := false
	if set, ok := h.clients[c.SessionID]; ok {
		if _, exists := set[c]; exists {
			delete(set, c)
			removed = true
		}
		if len(set) == 0 {
			delete(h.clients, c.SessionID)
		}
	}
	select {
	case <-c.done:
	default:
		close(c.done)
	}
	return removed
}

// SessionClientCount returns the number of SSE clients for a session.
func (h *Hub) SessionClientCount(sessionID string) int {
	h.mu.RLock()
	defer h.mu.RUnlock()
	return len(h.clients[sessionID])
}

// MemberClientCount returns SSE clients for one member in a session.
func (h *Hub) MemberClientCount(sessionID, memberID string) int {
	h.mu.RLock()
	defer h.mu.RUnlock()
	n := 0
	for c := range h.clients[sessionID] {
		if c.MemberID == memberID {
			n++
		}
	}
	return n
}

// Broadcast sends an event to all subscribers of a session.
func (h *Hub) Broadcast(sessionID string, ev Event) {
	h.mu.RLock()
	defer h.mu.RUnlock()
	for c := range h.clients[sessionID] {
		select {
		case c.ch <- ev:
			metrics.IncSSEBroadcast(ev.Name)
		default:
			// Drop if slow; client can resync via snapshot.
			metrics.IncSSEDropped(ev.Name)
		}
	}
}

// BroadcastEnded notifies and then clients should close.
func (h *Hub) BroadcastEnded(sessionID, reason string) {
	h.Broadcast(sessionID, Event{
		Name: "ended",
		Data: map[string]string{"reason": reason},
	})
}

// BroadcastDelta pushes a compact CAS delta (protocolVersion ≥ 2): revision + changes only.
// Full SessionDocument stays on welcome / HTTP mutate / 409 — not on every fanout.
func (h *Hub) BroadcastDelta(sessionID string, delta model.DeltaEvent) {
	id := fmt.Sprintf("%d", delta.Revision)
	compact := model.DeltaEvent{
		Revision:  delta.Revision,
		Changes:   delta.Changes,
		ClientTag: delta.ClientTag,
		Session:   nil,
	}
	h.Broadcast(sessionID, Event{Name: "delta", ID: id, Data: compact})
}

// BroadcastProjection pushes playback-node position/state without a CAS revision.
func (h *Hub) BroadcastProjection(sessionID string, proj model.ProjectionEvent) {
	h.Broadcast(sessionID, Event{Name: "projection", Data: proj})
}

// Serve writes the SSE stream for a client until context cancel or ended.
func Serve(w http.ResponseWriter, r *http.Request, c *Client, heartbeat time.Duration, welcome Event) {
	flusher, ok := w.(http.Flusher)
	if !ok {
		args := []any{"status", http.StatusInternalServerError, "err", "streaming unsupported"}
		if id := proxy.ClientRequestID(r); id != "" {
			args = append(args, "req", id)
		}
		slog.Error("http", args...)
		http.Error(w, "streaming unsupported", http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-cache")
	w.Header().Set("Connection", "keep-alive")
	w.Header().Set("X-Accel-Buffering", "no")
	w.WriteHeader(http.StatusOK)
	flusher.Flush()

	writeEvent(w, flusher, welcome)
	metrics.IncSSEBroadcast(welcome.Name)

	ticker := time.NewTicker(heartbeat)
	defer ticker.Stop()

	ctx := r.Context()
	for {
		select {
		case <-ctx.Done():
			return
		case <-c.done:
			return
		case ev := <-c.ch:
			writeEvent(w, flusher, ev)
			if ev.Name == "ended" {
				return
			}
		case t := <-ticker.C:
			writeEvent(w, flusher, Event{
				Name: "heartbeat",
				Data: map[string]string{"ts": t.UTC().Format(time.RFC3339Nano)},
			})
			metrics.IncSSEBroadcast("heartbeat")
		}
	}
}

func writeEvent(w http.ResponseWriter, flusher http.Flusher, ev Event) {
	if ev.ID != "" {
		fmt.Fprintf(w, "id: %s\n", ev.ID)
	}
	if ev.Name != "" {
		fmt.Fprintf(w, "event: %s\n", ev.Name)
	}
	raw, err := json.Marshal(ev.Data)
	if err != nil {
		raw = []byte(`{}`)
	}
	fmt.Fprintf(w, "data: %s\n\n", raw)
	flusher.Flush()
}
