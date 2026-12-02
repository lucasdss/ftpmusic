# Spec: Party protocol efficiency (no gRPC)

Status: Active  
Date: 2026-12-01  
Related: ADR-0178, [`PARTY_PUSH_TRANSPORT_SSE_VS_WS.md`](../docs/PARTY_PUSH_TRANSPORT_SSE_VS_WS.md),
[`party-session-go-hardening-spec.md`](party-session-go-hardening-spec.md)

## Problem

Control-plane traffic ships a full `SessionDocument` on every CAS HTTP response
and every SSE `delta`, while clients ignore `changes[]`. gRPC cannot replace SPA
EventSource or the Subsonic hop to Navidrome.

## Decisions

1. Keep REST CAS + SSE JSON. No gRPC / protobuf / MessagePack in pass 1.
2. Do not change gateway↔Navidrome Subsonic framing.
3. SSE `delta` is **compact** under `protocolVersion: 2` (no embedded `session`).
4. Gzip JSON REST responses when `Accept-Encoding: gzip` (not SSE).
5. SPA connect prefers SSE `welcome` (skip duplicate `getSession` when joining).

## Contracts

### Welcome

```json
{
  "protocolVersion": 2,
  "revision": 12,
  "session": { /* full SessionDocument */ },
  "permissions": { … },
  "nodeOnline": true
}
```

### Compact SSE delta

```json
{
  "revision": 13,
  "clientTag": "…",
  "changes": [
    { "type": "queue_add", "data": { /* QueueEntry fields + index */ } },
    { "type": "transport", "data": { /* Transport */ } }
  ]
}
```

- `session` omitted (or ignored if present for escape hatch).
- Clients apply `changes` in order onto the last session, then set `revision`.
- If `revision < localRevision` (already applied / mutator echo) → ignore.
- If `revision === localRevision` → ignore (idempotent echo).
- If `revision !== localRevision + 1` (gap) or apply fails → `GET …/sessions/{id}`
  full snapshot.
- Mutating HTTP 200/409 still returns full `SessionDocument`.

### Applyable change types

| type | data | apply |
|------|------|-------|
| `queue_add` | QueueEntry fields + required `index` | insert at `index` (PRIORITY may mid-insert; CONTEXT usually end) |
| `queue_remove` | `{entryId}` | remove by id |
| `queue_move` | `{entryId, toIndex}` | reorder |
| `transport` | Transport | replace transport |
| `permissions` | Permissions | replace |
| `playback_node` | PlaybackNode | replace |
| `member_joined` | Member | append member |
| `member_kicked` | `{memberId}` | remove member |

Missing `index` on `queue_add` → apply fails → GET resync.

### Gzip

REST `Content-Type: application/json` responses may be gzip-encoded when the
request `Accept-Encoding` includes `gzip`. SSE stays uncompressed.

## Non-goals

- gRPC, WebSocket mutations, Subsonic replacement
- Gzip SSE
- Lowering heartbeat rate without measurement

## Acceptance

- [x] Welcome `protocolVersion` is 2
- [x] SSE delta JSON has no `session` field for normal CAS fanout
- [x] SPA + Android apply `changes` / resync on revision gap
- [x] SPA join path does not double-fetch session before welcome
- [x] JSON REST responses gzip when client accepts
- [x] Unit tests green (`make session-test` + Android party tests)
