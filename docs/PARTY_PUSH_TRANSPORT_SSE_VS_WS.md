# Party push transport: why SSE (not WebSocket / WASM hybrid)

Date: 2026-12-01  
Status: Research note (no protocol change)  
Related: [ADR-0169](adr/0169-web-jam-sidecar-control-plane.md),
[NAVIDROME_SESSION_SIDECAR §7](NAVIDROME_SESSION_SIDECAR.md),
[WEB_JAM_NAVIDROME_INTEGRATION](WEB_JAM_NAVIDROME_INTEGRATION.md),
[SPOTIFY_JAM_AND_FTPMUSIC_LOCAL_PARTY](SPOTIFY_JAM_AND_FTPMUSIC_LOCAL_PARTY.md)

## Short answer

Party is **REST CAS writes + unidirectional fanout**, not a peer command bus.
SSE is the HTTP-native push for that listen path. WebSocket adds
bidirectionality we deliberately do **not** use for mutations. WASM is a
**future hosting** of the same `/rest/ext/party` API inside Navidrome — not a
realtime transport alternative.

## Locked contract (v1)

| Path | Role |
|------|------|
| `POST …/queue`, `POST …/transport` | Mutations with `expectedRevision` (single CAS writer → 409 snapshot) |
| `GET …/sessions/{id}/events` | SSE push: `welcome` / `delta` / `projection` / `heartbeat` / `ended` |
| `/ws/party` | Phase-2 **push-only mirror** of the same payloads — never a second mutation channel |
| Future ND WASM plugin | Re-host REST/KV; SPA/SSE may stay on a thin edge |

```text
SPA / playback node  --POST CAS mutate-->  ftpmusic-session  --library proxy-->  Navidrome
SPA / playback node  <--GET SSE listen---  ftpmusic-session
```

## Why SSE fits this product

| Constraint | Effect |
|------------|--------|
| Shareable guest SPA + HttpOnly `memberToken` cookie | `EventSource({ withCredentials: true })` on same-origin HTTP; avoids putting tokens in WS query strings |
| Reverse proxy in front of Navidrome | Known nginx pattern: `proxy_buffering off` + long `proxy_read_timeout` |
| One CAS entrypoint | “Atomic interaction” — no dual writers if guests also send commands on a socket |
| Unidirectional sync | Clients only need server→client state; playhead `projection` is push-only |
| Abandoned mesh | Older phone-as-SoT WebSocket LAN design was replaced by sidecar SoT |

**Implemented today:** `ftpmusic-session/internal/sse/hub.go`, SPA
`sessionStore.ts` EventSource, Android `PartyPlaybackNode` long-GET SSE.
**No** `/ws/party` code.

## Comparison for this app

| Approach | Role here | Upside | Downside |
|----------|-----------|--------|----------|
| **SSE + REST (current)** | Listen + CAS | Cookie auth, one mutation protocol, OpenAPI, proxy-friendly, shipped | Unidirectional; misconfigured proxies can buffer; EventSource reconnect quirks |
| **WebSocket-only** | Bidir everything | One connection | Second mutation protocol or REST-over-WS; upgrade/sticky/proxy pain; dual-writer risk |
| **Hybrid WS push + REST mutate** | Phase-2 docs | Same CAS safety; clients that prefer WS | Extra hub + client code; little gain vs working SSE on LAN (&lt;100 ms mutate→delta target) |
| **WASM** | In-process ND plugin when [#5045](https://github.com/navidrome/navidrome/pull/5045) exists | Same API closer to ND | Not a push mechanism; plugin may still not host SPA/long streams — edge keeps SSE/WS |

### WASM misconception

“WASM instead of SSE” is out of scope. Docs mean a Navidrome **plugin**
reimplementing session KV behind the same HTTP contract — not a browser WASM
sync runtime.

## Recommendation

**Keep SSE + REST.** Do not implement hybrid WebSocket unless a measured
failure SSE cannot fix appears (for example: a proxy that kills EventSource
while WS upgrades succeed, or a non-browser client that cannot do SSE cleanly).

When that evidence exists, Phase-2 should still keep mutations on REST and only
mirror SSE payloads on `/ws/party` (push-only), per sidecar §7.2.

## Explicit non-goals

- Implementing `/ws/party` without a measured SSE failure
- Moving mutations onto WebSocket
- Building a WASM plugin before ND inbound HTTP lands
- Reverting to phone-mesh WebSocket SoT for the shareable SPA path
