# Navidrome Session Sidecar — Transparent API Extension

Status: Exploration / design (Collab · Jam · Blend still **product OOS** until
reopened; Web Jam design locked in ADR-0169)  
Date: 2026-11-12 (Web Jam SPA/SSE/OpenAPI extension: 2026-11-28)  
Related: [`SPOTIFY_JAM_AND_FTPMUSIC_LOCAL_PARTY.md`](SPOTIFY_JAM_AND_FTPMUSIC_LOCAL_PARTY.md),
[`specs/web-jam-control-page-spec.md`](../specs/web-jam-control-page-spec.md),
ADR-0010, ADR-0015, ADR-0067, ADR-0111, ADR-0153, ADR-0169,
draft Navidrome [HTTPEndpoint #5045](https://github.com/navidrome/navidrome/pull/5045)  
Precedents: [Navimix](https://github.com/rohan-development/navimix),
[octo-fiesta](https://github.com/V1ck3s/octo-fiesta) (Subsonic proxy + enhance)

---

## 1. Verdict

A second process — **`ftpmusic-session`** — sits **in front of** Navidrome as a
transparent Subsonic gateway:

- Stock library / stream / playlist APIs **pass through** to Navidrome.
- **Party/Jam session SoT**, **KV**, and **SSE fanout** (WS optional Phase-2)
  live in the sidecar with **atomic revision CAS**.
- **Web Jam SPA** served at `/party/{joinCode}` — shared control UI for host and
  guests (ADR-0169).
- FTP Music keeps **one base URL** (the gateway) for Subsonic + party APIs.
- Does **not** require Navidrome WASM inbound endpoints (#5045).
- Public contract is stable **`/rest/ext/party/*`** so a future in-process
  plugin can replace the sidecar REST/KV without rewriting clients.

**Locked path:** sidecar = primary **server-side** Party control plane + SPA
host; optional LAN mesh remains offline/LAN fallback; WASM plugin = later
reimplementation of the same HTTP contract (SPA/SSE may stay on a thin edge).

---

## 2. Architecture

```mermaid
flowchart LR
  SPA[Web_Jam_SPA]
  App[FTP_Music_playback_node]
  GW[ftpmusic-session]
  ND[Navidrome]
  KV[(Session_KV)]
  SPA -->|"/party joinCode"| GW
  SPA -->|"REST + SSE"| GW
  App -->|"/rest/* Subsonic"| GW
  GW -->|"pass-through"| ND
  App -->|"/rest/ext/party/*"| GW
  App -->|"SSE events"| GW
  GW --> KV
  GW -.->|"optional private playlist mirror"| ND
```

| Path | Owner | Behavior |
|------|-------|----------|
| `/rest/ping`, `getLicense`, `search3`, `getAlbum`, `stream`, `download`, `getCoverArt`, `getPlaylist*`, `scrobble`, `savePlayQueue`, … | Gateway → ND | Streaming-safe reverse proxy; preserve query/body auth |
| `/rest/ext/party/*` | Gateway | Session CRUD, queue, transport intent, library proxy, permissions (JSON) |
| `/rest/ext/party/sessions/{id}/events` | Gateway | **SSE** push of `welcome` / `delta` / `heartbeat` / `ended` (v1) |
| `/rest/ext/library/*` | Gateway | Private upload, hard-link share, phone pairing ([ADR-0190](adr/0190-private-upload-hardlink-share.md), [ADR-0193](adr/0193-library-upload-pairing.md); §10.1). Off unless `MUSIC_UPLOAD_ROOT` is set. |
| `/ws/party` | Gateway | Optional Phase-2 push-only WS (same payloads as SSE) |
| `/party/{joinCode}` (+ `/party/assets/*`) | Gateway | Mobile-first Web Jam SPA (static) |
| `/library` (+ `/library/assets/*`) | Gateway | Library upload SPA ([ADR-0192](adr/0192-serve-library-upload-spa.md)). Phone pairing code ([ADR-0193](adr/0193-library-upload-pairing.md)); cookie uploads. |
| `/app`, ND web UI | Prefer **direct to ND** (or separate vhost) | Avoid coupling ND admin UI to gateway |

Deploy: publish **only** the gateway port to clients; Navidrome listens on an
internal network.

---

## 3. Transparent Subsonic proxy

### 3.1 Requirements

| Requirement | Why |
|-------------|-----|
| Support **XML and JSON** (`f=json`) | Navimix lesson: JSON-only breaks many clients |
| Stream `stream` / `download` with **Range**, no full buffer | Large files / seek |
| Forward **all** query params and form bodies | Subsonic auth + OpenSubsonic extras |
| Reasonable idle timeouts on long streams; short timeouts on control | Avoid killing `stream` |
| Do not rewrite song/album ids | Client Dual/Room ids must match ND |

### 3.2 Pass-through algorithm

```text
on Request to /rest/{method} (not under /rest/ext/party or /rest/ext/library):
  rewrite URL → {NAVIDROME_BASE}/rest/{method}{?query}
  copy method, headers (Host → ND host), body
  pipe response status/headers/body (flush streaming)
```

Health for ops (not Subsonic): `GET /healthz` → gateway up; optionally probe ND
`ping` with a service account (never expose that account to clients).

Metrics (ADR-0179): `GET /metrics` → Prometheus text (`ftpmusic_session_*`).
Covers gzip outcomes (double-gzip canary `skipped_already_encoded`), ND proxy
status/errors, HTTP RED, party lifecycle/CAS/library, and SSE subscribers /
broadcast / drops. Scrape on the private listen port / compose network — do not
put `/metrics` on the public Traefik/Caddy vhost.

### 3.3 What the gateway must not “enhance” in v1

No merging external catalogs (unlike octo-fiesta/Navimix). Party is an **add-on
namespace**, not a rewrite of `search3`/`stream`. Keeps FTP Music behavior
identical for non-party paths.

---

## 4. Auth

### 4.1 Transparent ND credentials

Every Subsonic and party HTTP call carries normal Subsonic params (`u`, `v`,
`c`, plus `t`+`s` or `p` / JWT as ND supports). Gateway **never** stores
passwords as a user DB.

**Validate identity:**

1. On party route (or first request): proxy `getUser` (or `ping` + lightweight
   call) to ND with the same credentials.
2. Cache `{user → ok}` with short TTL (e.g. 60s) keyed by hash of auth material.
3. On ND 40/41-style auth failure: invalidate cache, return Subsonic-shaped or
   JSON 401 to party routes.

Password change: TTL expiry revalidates; forced logout can be “cache max 60s.”

### 4.2 Party membership

| Token | Issued when | Used for |
|-------|-------------|----------|
| ND Subsonic auth | Always | Prove user exists on ND |
| `memberToken` | `POST …/join` or create | WS + mutating party routes |
| Optional `partyPin` | Session create | Extra gate for join (LAN hostility) |

**Web Jam (ADR-0169):** guest mutating routes require **membership only**
(`memberToken` after joinCode/+PIN). Guests are not ND users. Host create /
playback-node register still require ND Subsonic auth. `memberToken` is bound
to `sessionId` + `memberId` (guest display name or host username); rotate on
rejoin.

Legacy same-ND-account guest mode remains possible but is **not** the default
for temporary shareable links.

### 4.3 WS auth

`GET /ws/party?session={id}&memberToken={t}` (or first message `Auth`). Reject
anonymous sockets. Heartbeat; miss N intervals → leave + CAS member remove.

---

## 5. KV schema and atomic CAS

### 5.1 Storage

| Phase | Store |
|-------|--------|
| v1 | SQLite file (single binary, ND-like ops) |
| Multi-instance | Redis + sticky WS or Redis pub/sub fanout |

Logical keys:

```text
party:session:{id}     → SessionDocument JSON + revision column
party:code:{joinCode}  → sessionId
party:member:{tokenHash} → { sessionId, username, role }
```

### 5.2 Session document

```text
SessionDocument {
  id:            string          // UUID
  joinCode:      string          // high-entropy short code
  hostUser:      string          // ND username
  revision:      int64           // monotonic
  permissions: {
    guestsCanControlPlayback: bool
    guestsCanReorder: bool
    guestsCanSkip: bool          // may fold into playback
  }
  members: [{
    memberId: string
    username: string
    displayName: string
    role: host|guest
    joinedAt: string
  }]
  queue: [{
    entryId: string              // server-issued; clients Remove/Move by this
    trackId: string              // ND song id
    title?, artist?, coverId?
    queuedBy: string             // username
    band?: CONTEXT|PRIORITY|LATE // optional hint for playback node
  }]
  transport: {
    state: playing|paused|stopped
    trackId?: string
    entryId?: string
    positionMs?: int64
    updatedAt: string
  }
  playbackNode: {
    deviceId: string
    lastSeen: string
  }
  playlistId?: string            // optional lossy ND export; NEVER SoT
  pinHash?: string
  createdAt, expiresAt, lastActivityAt: string
}
```

### 5.3 Atomic write path

```text
mutate(sessionId, expectedRevision, applyFn, clientTag?):
  BEGIN
    row = SELECT … WHERE id=? FOR UPDATE
    if row.revision != expectedRevision → CONFLICT
    next = applyFn(row.doc)
    next.revision = row.revision + 1
    next.lastActivityAt = now
    UPDATE … SET doc=?, revision=? WHERE id=? AND revision=expected
  COMMIT
  if conflict → 409 + full snapshot (no WS partial)
  else → WS broadcast Delta { revision, changes, clientTag? }
```

Rules:

- No read-modify-write outside the transaction.
- Guests never key Remove/Move on playlist index or Dual-local-only ids until
  server assigns `entryId` in `Delta`.
- Idempotent `clientTag`: if tag already applied at this or newer revision,
  return success + current snapshot (no double add).

### 5.4 TTL / GC

Scheduler (in-process ticker): expire sessions with `lastActivityAt` older than
configured idle (e.g. 4h); delete `party:code:*`; disconnect WS; optional ND
playlist delete if `playlistId` set.

---

## 6. REST contract `/rest/ext/party` (aligned with Local Party §7)

Canonical paths below. Local Party §7 used plugin id prefix
`/rest/ext/ftpmusic-jam/…`. **Sidecar + future plugin both expose `/rest/ext/party`.**
Optional alias: `/rest/ext/ftpmusic-jam/*` → same handlers for early sketches.

All party HTTP responses: JSON. Subsonic query auth params still required on
each call (transparent). Mutating bodies include `expectedRevision` unless noted.

| Method | Path | Actor | Behavior |
|--------|------|-------|----------|
| GET | `/rest/ext/party/health` | Any | `{ "ok": true, "version": "1", "protocolVersion": 2, "ndReachable": bool }` — feature detect (`protocolVersion` = SSE contract) |
| POST | `/rest/ext/party/sessions` | Host (ND user) | Create; seed `queue[]` of trackIds; optional PIN; return `{ session, joinCode, memberToken }` |
| POST | `/rest/ext/party/sessions/{id}/join` | Guest | Body `{ joinCode?, pin? }`; return `{ session, memberToken }` |
| GET | `/rest/ext/party/sessions/{id}` | Member | Full snapshot; optional `?sinceRevision=` → 204 if unchanged |
| POST | `/rest/ext/party/sessions/{id}/queue` | Member | `{ op: add\|remove\|move, …, expectedRevision, clientTag? }` |
| POST | `/rest/ext/party/sessions/{id}/transport` | Permitted | `{ op: play\|pause\|skip\|seek, …, expectedRevision }` — updates **intent**; playback node applies Dual/Cast |
| PATCH | `/rest/ext/party/sessions/{id}/permissions` | Host | Permission toggles + `expectedRevision` |
| POST | `/rest/ext/party/sessions/{id}/playback-node` | Host device | Register/refresh `{ deviceId }` lease |
| POST | `/rest/ext/party/sessions/{id}/playback-node/heartbeat` | Playback node | `{ positionMs?, transportState?, expectedRevision? }` — projection ack |
| POST | `/rest/ext/party/sessions/{id}/kick` | Host | `{ memberId, expectedRevision }` |
| DELETE | `/rest/ext/party/sessions/{id}` | Host | End; GC KV; optional playlist delete |
| GET | `/rest/ext/party/resolve` | Auth’d ND user **or** join bootstrap | `?code=` → `{ sessionId, eventsUrl, spaUrl }` |
| GET | `/rest/ext/party/sessions/{id}/events` | Member / playback node | **SSE** stream (`text/event-stream`); see §7 |
| GET | `/rest/ext/party/sessions/{id}/library/search` | Member | Host-mediated `search3` proxy; redacted hits |
| GET | `/rest/ext/party/sessions/{id}/library/album/{albumId}` | Member | Host-mediated album + tracks |
| GET | `/rest/ext/party/sessions/{id}/library/song/{songId}` | Member | Host-mediated song meta (validate before queue add) |
| GET | `/rest/ext/party/sessions/{id}/library/stream/{trackId}` | Member | Mode B (`listen_along`) only; queue-ACL ND stream proxy (Range) |
| POST | `/rest/ext/party/sessions/{id}/suggestions` | Member | Mode B suggest track → SSE `suggestion` |
| POST | `/rest/ext/party/sessions/{id}/suggestions/{suggestionId}/resolve` | Host | `play_now` / `play_next` / `add` / `decline` → SSE `suggestion_resolved` + delta |
| GET | `/party/{joinCode}` | Browser | SPA shell; join UX + control UI |
| GET | `/party/assets/*` | Browser | Fingerprinted static JS/CSS |

### 6.1 Queue op bodies

```text
add:    { op: "add", trackId, band?: "CONTEXT"|"PRIORITY", clientTag?, expectedRevision }
remove: { op: "remove", entryId, expectedRevision, clientTag? }
move:   { op: "move", entryId, toIndex, expectedRevision, clientTag? }
```

Server validates `trackId` via ND `getSong` (proxied) before CAS add; reject
unknown / unauthorized library tracks.

### 6.2 Transport semantics

Sidecar stores **intent** only. Host FTP Music registered as `playbackNode`:

1. Subscribes to WS (or polls GET snapshot).
2. On transport Delta → calls local `PlaybackManager` (Cast fence per Local
   Party §4.7).
3. Optionally POSTs position heartbeats into `transport.positionMs` (CAS or
   separate lease table to avoid fighting queue revisions — v1: include in
   transport CAS with high expectedRevision tolerance / separate `positionRev`).

**Guests never become Cast senders.**

### 6.3 Library proxy (Web Jam)

Guests authenticate with `memberToken` only. Sidecar performs ND Subsonic calls
with a **host-delegated** credential established at session create (never
returned to the SPA).

| Rule | Detail |
|------|--------|
| Scope | Only while session is live; revoke on end/TTL |
| Redaction | Return track/album ids, title, artist, coverId, duration; omit paths/user prefs |
| Rate limit | Per-member and per-session caps on search |
| Validate-before-add | Queue `add` re-checks `getSong` via host creds |

### 6.4 OpenAPI sketch (Web Jam)

Illustrative fragment for `ftpmusic-session/api/openapi.yaml` when implemented.
Not a runnable artifact in-repo yet.

```yaml
openapi: 3.0.3
info:
  title: FTP Music Party / Web Jam
  version: "1"
servers:
  - url: https://{gateway}
paths:
  /party/{joinCode}:
    get:
      summary: Web Jam SPA shell (mobile-first)
      parameters:
        - in: path
          name: joinCode
          required: true
          schema: { type: string }
      responses:
        "200":
          description: HTML application shell
          content:
            text/html: {}

  /rest/ext/party/health:
    get:
      summary: Feature detect
      responses:
        "200":
          description: OK
          content:
            application/json:
              schema:
                type: object
                required: [ok, version]
                properties:
                  ok: { type: boolean }
                  version: { type: string, example: "1" }
                  ndReachable: { type: boolean }
                  push: { type: string, enum: [sse, sse+ws], example: sse }

  /rest/ext/party/sessions:
    post:
      summary: Create party (host ND auth)
      security: [{ subsonicAuth: [] }]
      requestBody:
        required: true
        content:
          application/json:
            schema:
              type: object
              properties:
                seedTrackIds:
                  type: array
                  items: { type: string }
                pin: { type: string }
                idleTtlSeconds: { type: integer, default: 14400 }
      responses:
        "201":
          description: Created
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/CreateSessionResponse"

  /rest/ext/party/sessions/{id}/join:
    post:
      summary: Join with joinCode (+ optional PIN)
      parameters:
        - $ref: "#/components/parameters/SessionId"
      requestBody:
        required: true
        content:
          application/json:
            schema:
              type: object
              required: [joinCode]
              properties:
                joinCode: { type: string }
                pin: { type: string }
                displayName: { type: string }
      responses:
        "200":
          description: Joined
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/JoinResponse"

  /rest/ext/party/sessions/{id}:
    get:
      summary: Full snapshot
      parameters:
        - $ref: "#/components/parameters/SessionId"
        - in: query
          name: sinceRevision
          schema: { type: integer, format: int64 }
      security: [{ memberToken: [] }]
      responses:
        "200":
          description: Snapshot
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/SessionDocument"
        "204":
          description: Unchanged since sinceRevision

  /rest/ext/party/sessions/{id}/events:
    get:
      summary: SSE event stream
      parameters:
        - $ref: "#/components/parameters/SessionId"
        - in: query
          name: role
          required: true
          schema: { type: string, enum: [member, playbackNode] }
        - in: header
          name: Last-Event-ID
          schema: { type: string }
      security: [{ memberToken: [] }]
      responses:
        "200":
          description: text/event-stream
          content:
            text/event-stream:
              schema: { type: string }

  /rest/ext/party/sessions/{id}/queue:
    post:
      summary: Queue mutation (CAS)
      security: [{ memberToken: [] }]
      parameters:
        - $ref: "#/components/parameters/SessionId"
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: "#/components/schemas/QueueOp"
      responses:
        "200":
          description: Applied
        "409":
          description: Revision conflict + snapshot

  /rest/ext/party/sessions/{id}/transport:
    post:
      summary: Transport intent (CAS)
      security: [{ memberToken: [] }]
      parameters:
        - $ref: "#/components/parameters/SessionId"
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: "#/components/schemas/TransportOp"
      responses:
        "200":
          description: Applied
        "409":
          description: Revision conflict + snapshot

  /rest/ext/party/sessions/{id}/playback-node:
    post:
      summary: Register or refresh playback-node lease
      security: [{ subsonicAuth: [], memberToken: [] }]
      parameters:
        - $ref: "#/components/parameters/SessionId"
      requestBody:
        required: true
        content:
          application/json:
            schema:
              type: object
              required: [deviceId]
              properties:
                deviceId: { type: string }
      responses:
        "200":
          description: Lease refreshed

  /rest/ext/party/sessions/{id}/playback-node/heartbeat:
    post:
      summary: Position / transport projection ack from Android
      security: [{ memberToken: [] }]
      parameters:
        - $ref: "#/components/parameters/SessionId"
      requestBody:
        content:
          application/json:
            schema:
              type: object
              properties:
                positionMs: { type: integer, format: int64 }
                transportState: { type: string, enum: [playing, paused, stopped] }
                trackId: { type: string }
                entryId: { type: string }
      responses:
        "204":
          description: Accepted

  /rest/ext/party/sessions/{id}/library/search:
    get:
      summary: Host-mediated library search
      security: [{ memberToken: [] }]
      parameters:
        - $ref: "#/components/parameters/SessionId"
        - in: query
          name: q
          required: true
          schema: { type: string, minLength: 1 }
        - in: query
          name: artistCount
          schema: { type: integer, default: 10 }
        - in: query
          name: albumCount
          schema: { type: integer, default: 10 }
        - in: query
          name: songCount
          schema: { type: integer, default: 20 }
      responses:
        "200":
          description: Redacted search hits
          content:
            application/json:
              schema:
                $ref: "#/components/schemas/LibrarySearchResult"

  /rest/ext/party/sessions/{id}/library/album/{albumId}:
    get:
      summary: Host-mediated album detail + tracks
      security: [{ memberToken: [] }]
      parameters:
        - $ref: "#/components/parameters/SessionId"
        - in: path
          name: albumId
          required: true
          schema: { type: string }
      responses:
        "200":
          description: Redacted album
        "404":
          description: Unknown or unauthorized for host library

components:
  securitySchemes:
    subsonicAuth:
      type: apiKey
      in: query
      name: u
      description: Plus t+s or p, v, c per Subsonic
    memberToken:
      type: http
      scheme: bearer
      bearerFormat: memberToken
  parameters:
    SessionId:
      in: path
      name: id
      required: true
      schema: { type: string, format: uuid }
  schemas:
    CreateSessionResponse:
      type: object
      required: [session, joinCode, memberToken, spaUrl, eventsUrl]
      properties:
        session: { $ref: "#/components/schemas/SessionDocument" }
        joinCode: { type: string }
        memberToken: { type: string }
        spaUrl: { type: string, format: uri }
        eventsUrl: { type: string, format: uri }
    JoinResponse:
      type: object
      required: [session, memberToken, eventsUrl]
      properties:
        session: { $ref: "#/components/schemas/SessionDocument" }
        memberToken: { type: string }
        eventsUrl: { type: string, format: uri }
    SessionDocument:
      type: object
      description: See §5.2 SessionDocument
    QueueOp:
      type: object
      required: [op, expectedRevision]
      properties:
        op: { type: string, enum: [add, remove, move] }
        trackId: { type: string }
        entryId: { type: string }
        band: { type: string, enum: [CONTEXT, PRIORITY, LATE] }
        toIndex: { type: integer }
        expectedRevision: { type: integer, format: int64 }
        clientTag: { type: string }
    TransportOp:
      type: object
      required: [op, expectedRevision]
      properties:
        op: { type: string, enum: [play, pause, skip, previous, seek] }
        positionMs: { type: integer, format: int64 }
        expectedRevision: { type: integer, format: int64 }
        clientTag: { type: string }
    LibrarySearchResult:
      type: object
      properties:
        artists:
          type: array
          items:
            type: object
            properties:
              id: { type: string }
              name: { type: string }
              coverId: { type: string }
        albums:
          type: array
          items:
            type: object
            properties:
              id: { type: string }
              name: { type: string }
              artist: { type: string }
              coverId: { type: string }
        songs:
          type: array
          items:
            type: object
            properties:
              id: { type: string }
              title: { type: string }
              artist: { type: string }
              album: { type: string }
              coverId: { type: string }
              duration: { type: integer }
```

### 6.5 Mapping from Local Party §7

| §7 (`ftpmusic-jam`) | Sidecar (`party`) |
|---------------------|-------------------|
| POST `…/sessions` | Same |
| POST `…/sessions/{id}/join` | Same |
| GET `…/sessions/{id}` | Same |
| POST `…/sessions/{id}/queue` | Same |
| POST `…/sessions/{id}/transport` | Same |
| PATCH `…/sessions/{id}/permissions` | Same |
| DELETE `…/sessions/{id}` | Same |
| (mesh resolve on phone) | GET `…/resolve?code=` on gateway |
| KV `jam:{id}` | `party:session:{id}` |

---

## 7. Push protocol (SSE v1; WS optional)

Aligned with Local Party §5.2 and ADR-0169. Server (sidecar KV) is always
control SoT; phone Dual is playback projection only.

### 7.1 SSE (locked for v1)

```text
GET /rest/ext/party/sessions/{id}/events?memberToken=…&role=member|playbackNode
Accept: text/event-stream
Cache-Control: no-cache
Connection: keep-alive

event: welcome
data: {"protocolVersion":2,"revision":…,"session":{…}}

event: delta
data: {"revision":…,"changes":[…],"clientTag":"…"}

event: heartbeat
data: {"ts":"…"}

event: ended
data: {"reason":"host_ended|idle_ttl|error"}
```

- Reconnect: clients use `Last-Event-ID` = last seen revision when supported;
  otherwise `GET …/sessions/{id}` snapshot then resubscribe.
- Heartbeat every ~15s so mobile/proxies keep the stream open.
- `role=playbackNode` may include transport intents the member role already
  sees; same CAS document — filtering is optional.

### 7.2 WebSocket (Phase-2 optional)

```text
// server → client (same JSON shapes as SSE data payloads)
Welcome { protocolVersion: 2, revision, sessionId, permissions, members[], queue[], transport, playlistId? }
Delta   { revision, changes[], clientTag? }
Reject  { reason, clientTag?, snapshot? }
Heartbeat

// client → server
// v1/v2: mutations stay REST-only. WS/SSE are push-only.
Resync  { }  // server replies Welcome
```

**v1 decision (locked):** mutations **REST-only**; push via **SSE**. Avoids dual
writers and matches “atomic interaction” through one CAS entrypoint. WS may
mirror SSE later for clients that prefer it.

Latency targets (LAN/same DC): REST mutate → SSE `delta` **&lt; 100 ms** typical;
cross-internet depends on ND/gateway RTT.

---

## 8. Optional playlist mirror (lossy)

Default **off**. If enabled on create:

- Gateway (as host user) `createPlaylist` + private `updatePlaylist` on ND.
- Debounced track-id list sync after queue CAS (lossy: no entryId/bands).
- **Forbidden:** clients reading playlist as Remove/Move source or recovery SoT.
- On session end: delete playlist via ND API.
- Prefer **private** (Local Party P0: `public=true` leaks queue server-wide).

---

## 9. FTP Music client integration

### 9.1 Feature detect

```text
GET {baseUrl}/rest/ext/party/health?u=…&t=…&s=…&v=1.16.1&c=ftpmusic
→ 200 { ok: true }  ⇒ server party mode available
→ 404 / connection to raw ND without gateway ⇒ mesh-only / no server party
```

On login / server save: probe once; cache flag in `ServerConfig` extras.

### 9.2 Base URL

Users point the app at the **gateway** (e.g. `https://music.example.com` where
compose publishes `ftpmusic-session`). All existing `SubsonicApi` calls keep
working via pass-through.

### 9.3 Roles

| Role | App behavior |
|------|----------------|
| Host / playback node | Create session; register playback-node; **SSE listen**; apply transport+queue to Dual via serial mutator; Cast fence; share SPA link |
| Host / guest (browser) | Open `/party/{joinCode}`; control via SPA (ADR-0169 web-for-all) |
| Guest (legacy native) | Optional later; v1 assumes web control surface |

### 9.4 Offline / no gateway

Fall back to Local Party mesh design (phone WS) only if product still wants
LAN-only parties without sidecar — mutex: never two SoTs for one logical party.
Phone-hosted SPA is **not** the default shareable-link path (process death /
WAN / TLS).

---

## 10. Deployment sketch

```yaml
# illustrative compose fragment
services:
  navidrome:
    image: deluan/navidrome:latest
    # no host ports; only internal
    volumes: [ "nd-data:/data", "music:/music:ro" ]
  ftpmusic-session:
    image: ftpmusic/session:latest   # future
    environment:
      ND_BASE_URL: http://navidrome:4533
      KV_PATH: /data/session.db
      PARTY_IDLE_TTL: 30m
      PARTY_MAX_DURATION: 6h
      MAX_GUESTS: 24
      PARTY_MAX_GUESTS: 8
      # Optional private upload + pairing (ADR-0190 / ADR-0193). Leave commented to keep off.
      # Also provision private/{user} dirs + ND libraries (session does not). See WEB_JAM §3.6.
      # MUSIC_UPLOAD_ROOT: /music
      # UPLOAD_MAX_BYTES: "104857600"
      # UPLOAD_PIPELINE: validate,publish
      # LIBRARY_PAIR_TTL: 3m
      # LIBRARY_SESSION_IDLE: 15m
      # LIBRARY_SESSION_MAX: 6h
      # LIBRARY_SESSION_LIMIT: "8"
    ports: [ "4533:8080" ]           # clients see classic ND port or 443 via TLS terminator
    volumes:
      - session-data:/data
      # - music:/music   # rw, same filesystem, when enabling library upload
```

TLS: terminate at Caddy/nginx in front of gateway; gateway may speak HTTP to
ND on internal Docker network.

Suggested Go layout (when implemented):

```text
ftpmusic-session/
  cmd/gateway/
  internal/proxy/
  internal/auth/
  internal/party/
  internal/library/     # ADR-0190 private upload + hard-link share (optional)
  internal/kv/          # includes library_sessions (ADR-0193)
  internal/sse/
  internal/ws/          # Phase-2 optional
  web/party/            # party SPA static assets
  web/library/          # library upload SPA (ADR-0192 + ADR-0193 pairing)
  api/openapi.yaml
```

### 10.1 Library upload and pairing (ADR-0190 / ADR-0193)

Design contracts: [ADR-0190](adr/0190-private-upload-hardlink-share.md)
(supersedes ADR-0186’s public-scope upload only; multi-library and
watcher-only indexing still stand) and
[ADR-0193](adr/0193-library-upload-pairing.md) (phone pairing code; page
auth supersedes ADR-0192’s Subsonic `u`/`p` on the page).
[library-upload-spec.md](../specs/library-upload-spec.md),
[library-upload-web-spec.md](../specs/library-upload-web-spec.md).

Operator runbook: [WEB_JAM §3.6](WEB_JAM_NAVIDROME_INTEGRATION.md#36-private-upload-pairing-and-hard-link-share-adr-0190--adr-0193).

| Item | Rule |
|------|------|
| Routes | Gateway, not ND pass-through. Upload/shares as ADR-0190. Pairing: `POST/GET/DELETE /rest/ext/library/sessions`, `POST …/sessions/redeem`, `DELETE …/sessions/{id}`. |
| Auth | Phone Start/list/Stop: Subsonic `u` with `t`+`s` or `p`. Browser: `libraryToken` cookie from redeem (HttpOnly, Path=`/rest/ext/library`). Upload/shares accept cookie **or** Subsonic. Party `memberToken` alone is `401`. Username segment `[A-Za-z0-9._-]+` else `400`. No admin public upload. |
| Pairing | 8 Crockford chars, 3m TTL, one pending per user, cap 8 live rows, 10 redeems/min/IP, five misses burn that code. Idle 15m sliding (cookie re-issued on success); absolute 6h. List never returns codes/hashes. |
| FS | `public/` standard library; `public/shared/{username}/` hard links (mkdir allowed when `public/` exists); `private/{username}/` ops-provisioned ND library (session does not mkdir it; missing → `503` `privateLibraryNotProvisioned`); `.spool/` temp, not a library. Same filesystem for `link(2)`. `EXDEV` → `409` `crossDeviceLink`. No copy fallback. |
| Pipeline | `UPLOAD_PIPELINE` default `validate,publish`. `validate` sniffs magic bytes before any script. `publish` is last and places into `private/{username}/`. `script:<basename>` execs `UPLOAD_SCRIPTS_DIR/basename` with no shell. Boot fails on an invalid pipeline. Script failure → `422` `{"error":"pipelineFailed","step":"<name>"}`, temp dir removed, private library unchanged. Opus (`script:to-opus`) is operator-mounted, not shipped. |
| Indexing | ND filesystem watcher only. Two catalog rows, one inode, when a file is shared. No session `startScan`, no ND admin secrets, no auto-provision of dirs or ND libraries. |
| Android | Settings leaf starts/revokes pairing. Catalog browse still has no `musicFolderId`, so private tracks can mix into Artists/Albums. `getArtist` ignores `musicFolderId` (navidrome issue 5539). |
| Web | `/library` SPA ([ADR-0192](adr/0192-serve-library-upload-spa.md) + [ADR-0193](adr/0193-library-upload-pairing.md)). `LIBRARY_STATIC_DIR` default `./web/library/dist`. `PUBLIC_BASE_URL` feeds `pageUrl`. |
| Off by default | Empty `MUSIC_UPLOAD_ROOT` → `501` `{"error":"uploadDisabled"}` before the body is read |

### 10.2 Private-library cloud ingest (ADR-0196)

Design: [ADR-0196](adr/0196-private-library-cloud-ingest.md),
[cloud-library-ingest-spec.md](../specs/cloud-library-ingest-spec.md).
Deploy and security runbook:
[WEB_JAM §3.7](WEB_JAM_NAVIDROME_INTEGRATION.md#37-private-library-cloud-ingest-adr-0196).

| Item | Rule |
|------|------|
| Routes | `GET /rest/ext/library/cloud`, `GET …/cloud/{provider}/start`, `GET …/callback`, `GET …/folders`, `POST …/folder`, `POST …/disconnect`. Gateway only. |
| Auth | Same library session as upload. Party `memberToken` alone is `401`. |
| OAuth | Code + PKCE. State single-use, bound to username and provider. Callback username must match. Tokens AES-GCM sealed with `CLOUD_TOKEN_KEY` in `cloud.db` beside `KV_PATH`. |
| CSRF | POST folder and disconnect use `requireOriginUnlessSubsonic`. Start rejects `Sec-Fetch-Site: cross-site` and a non-allowlisted Origin. Callback must accept the provider redirect and still bind `state` to the signed-in user. |
| Enable | `MUSIC_UPLOAD_ROOT`, 32-byte `CLOUD_TOKEN_KEY`, and at least one complete client pair. Otherwise routes return `501` `cloudDisabled`. |
| Files | Worker copies through `library.Upload` into `private/{username}/`. Share stays the ADR-0190 hard link. |
| Residual | No aggregate quota beyond `UPLOAD_MAX_BYTES`. One worker. OneDrive disconnect does not revoke the provider grant. Proxy access logs must not keep the callback query. |

---

## 11. Migration: sidecar → Navidrome plugin

When #5045 (or equivalent) ships:

1. Keep **`/rest/ext/party`** paths identical (ADR-0169).
2. Move CAS document store to plugin KVStore; **SSE (and SPA static hosting)**
   may remain on a thin edge process if the plugin cannot host inbound streams
   or HTML — prefer keep edge push rather than degrade to poll.
3. FTP Music / Web Jam SPA: same feature detect; ops remove proxy pass-through
   only if ND serves both library and ext routes on one port.
4. Contract version field in `health` / `welcome.protocolVersion` for breaking
   changes.

---

## 12. Risks and mitigations

| Risk | Mitigation |
|------|------------|
| Stream proxy buffering | Streaming copy; disable response buffering; test Range |
| XML/JSON | Pass bytes; do not parse Subsonic bodies on pass-through |
| Auth cache stale | Short TTL; fail closed on ND errors |
| Horizontal scale | Sticky sessions or Redis KV + pub/sub |
| Attack surface | Rate-limit party + WS; PIN; membership tokens |
| Playlist dual-write confusion | Mirror off by default; doc forbids SoT use |
| Playback node offline | Transport intents queue in KV; apply on reconnect; or pause party |
| Split-brain mesh + sidecar | Single feature flag path; one SoT per party |

---

## 13. Cross-check vs Local Party P0s

| Local Party P0 | Sidecar compliance |
|----------------|-------------------|
| Dual+WS Resync as phone-mesh SoT | **Superseded when gateway present:** KV session + REST CAS is control SoT; Dual is **playback projection** on playback node only |
| Playlist not recovery/control SoT | Enforced (§8); mirror optional private only |
| Stable join via joinCode resolve | `GET /rest/ext/party/resolve` — QR carries code, not sticky IP:port |
| `public=true` privacy | Default no public export |
| Cast ↔ mutation fence | Remains on **host app** serial mutator when applying deltas |
| Cleartext token / QR | Prefer HTTPS gateway; membership token ≠ joinCode in QR if PIN used; short-lived memberToken |
| Guest MediaSession lock | Client requirement unchanged |
| Orphan playlist GC | Sidecar TTL end deletes mirrored playlist |
| entryId-only Remove/Move | Server-issued entryIds in document |

**Adjusted hard rule when sidecar is deployed:**

| Rule | Meaning |
|------|---------|
| Session KV + CAS | Control-plane SoT |
| Playback-node Dual | Audio/Cast projection only |
| Playlist | Optional lossy export |
| Guests | Never Cast senders |

Phone-mesh Dual+WS SoT remains valid **only** when `health` is unavailable.

---

## 14. Non-goals (this exploration)

- Shipping the Go binary or Compose production images
- Changing FTP Music Kotlin until Collab OOS reopen + ADR
- External catalog injection in the proxy
- Multi-ear A/V sync across guest speakers
- Replacing Navidrome as library SoT

---

## 15. Exit criteria for a future implement pass

- [x] ADR-0169 + [`specs/web-jam-control-page-spec.md`](../specs/web-jam-control-page-spec.md) design lock
- [ ] Product reopens Local Party / Web Jam scope (not Blend)
- [ ] Gateway MVP: pass-through stream test + party CAS + **SSE** delta
- [ ] SPA at `/party/{joinCode}`: search, queue, transport (mobile-first)
- [ ] FTP Music: health detect + playback-node SSE client + share link
- [ ] Two browsers + one Android node; Cast-in-party skip on playback node
- [ ] Host-mediated library search without guest ND login
- [ ] Phase-5 style audit on the implementation diff
