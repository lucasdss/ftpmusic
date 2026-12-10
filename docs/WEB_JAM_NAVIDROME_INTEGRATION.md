# Web Jam SPA + Navidrome integration

Operator runbook for deploying **`ftpmusic-session`** in front of Navidrome so
the Web Jam SPA (`/party/{joinCode}`) and FTP Music share one gateway.

Design contract: [ADR-0169](adr/0169-web-jam-sidecar-control-plane.md),
[Navidrome session sidecar](NAVIDROME_SESSION_SIDECAR.md),
[Web Jam spec](../specs/web-jam-control-page-spec.md).
OpenAPI: [`ftpmusic-session/api/openapi.yaml`](../ftpmusic-session/api/openapi.yaml).
Module README: [`ftpmusic-session/README.md`](../ftpmusic-session/README.md).

## 1. Overview and topology

Two processes:

| Process | Role |
|---------|------|
| **Navidrome** | Library source of truth (scan, stream, Subsonic `/rest/*`) |
| **ftpmusic-session** | Public gateway: Subsonic pass-through, party CAS, SSE, static SPA |

Clients (FTP Music and browsers) talk **only** to the gateway. Navidrome stays
on an internal network. Do not publish raw Navidrome as the app’s server URL if
you want Web Jam.

```mermaid
flowchart LR
  spa[BrowserSPA]
  app[FTPMusicPlaybackNode]
  gw[ftpmusicSession]
  nd[Navidrome]
  kv[(SQLiteSessionKV)]
  spa -->|"GET /party/{joinCode}"| gw
  spa -->|"REST + SSE /rest/ext/party"| gw
  app -->|"/rest/* pass-through"| gw
  app -->|"/rest/ext/party/*"| gw
  gw -->|"proxy /rest/*"| nd
  gw --> kv
```

| Public path | Owner | Behavior |
|-------------|--------|----------|
| `/rest/*` except `/rest/ext/party/*` and `/rest/ext/library/*` | Gateway → Navidrome | Streaming-safe reverse proxy (XML/JSON, Range) |
| `/rest/ext/party/*` | Gateway | Session SoT, queue/transport CAS, library proxy, SSE |
| `/rest/ext/library/upload`, `/rest/ext/library/shares` | Gateway | Private upload and hard-link share ([ADR-0190](adr/0190-private-upload-hardlink-share.md); off unless `MUSIC_UPLOAD_ROOT` set). No `scope` field. |
| `/party/{joinCode}` and `/party/assets/*` | Gateway | Web Jam SPA |
| `/healthz` | Gateway | Process liveness |
| Navidrome web UI (`/app`) | Prefer **direct/internal** to ND | Do not couple admin UI to the public gateway |

## 2. Prerequisites

- A Navidrome instance with at least one user that can authenticate via
  Subsonic (`u` plus `t`+`s`, or `p`; plus `v` and `c`).
- **Docker** (recommended) **or** Go 1.22+ and Node 20+ for a local binary + SPA
  build.
- A music library mount for Navidrome (`MUSIC_DIR` in Compose).
- Production: a TLS terminator in front of the gateway. Shareable guest links
  and `Secure` membership cookies assume HTTPS.

## 3. Recommended deployment (Docker Compose)

Canonical files:

- [`ftpmusic-session/deploy/docker-compose.yml`](../ftpmusic-session/deploy/docker-compose.yml)
- [`ftpmusic-session/deploy/Dockerfile`](../ftpmusic-session/deploy/Dockerfile)
- [`ftpmusic-session/.env.example`](../ftpmusic-session/.env.example)

### 3.1 Layout rules

1. **Do not publish Navidrome’s port** to the host. Only the gateway is public.
2. Publish the gateway as `4533:8080` for a Subsonic-shaped URL, or put
   Caddy/nginx on **443** in front of the gateway.
3. Set `PUBLIC_BASE_URL` to the URL clients actually use (scheme + host +
   optional port). Create/join responses embed this in `spaUrl` and `eventsUrl`.

### 3.2 Environment

| Variable | Purpose | Typical value |
|----------|---------|----------------|
| `ND_BASE_URL` | Upstream Navidrome | `http://navidrome:4533` (Compose) |
| `PUBLIC_BASE_URL` | Absolute URLs in API responses | `https://music.example.com` |
| `KV_PATH` | SQLite party SoT | `/data/session.db` |
| `STATIC_DIR` | Built SPA | `/app/web/party/dist` |
| `PARTY_IDLE_TTL` | End the party after this long without activity. Playing resets it. | `30m` |
| `PARTY_MAX_DURATION` | Hard stop from creation, including while music is playing | `6h` |
| `MAX_GUESTS` | Guests across all live parties. The host does not count. | `24` |
| `PARTY_MAX_GUESTS` | Guests in one party. The host does not count. | `8` |
| `LISTEN_ADDR` | Gateway bind | `:8080` |
| `SEARCH_RATE_PER_MIN` | Per-member search cap | `30` |
| `NODE_LEASE_TTL` | Playback-node “online” window | `45s` |
| `MUSIC_UPLOAD_ROOT` | Session music root for private upload ([ADR-0190](adr/0190-private-upload-hardlink-share.md)); empty = feature off (`501` before the body is read) | `/music` when enabled |
| `UPLOAD_MAX_BYTES` | Max upload size (bytes) | `104857600` (100 MiB) |
| `UPLOAD_PIPELINE` | Process-wide pipeline. Default `validate,publish` | `validate,script:to-opus,publish` only when that script is mounted |
| `UPLOAD_SCRIPTS_DIR` | Executables for `script:` steps. Required if any script step is set | `/opt/ftpmusic/pipeline` |
| `UPLOAD_SCRIPT_TIMEOUT` | Per script step. Does not cover `validate` or `publish` | `2m` (`10m` and `30s` are valid) |

### 3.3 Start the stack

From `ftpmusic-session/`:

```bash
export MUSIC_DIR=/path/to/music
export PUBLIC_BASE_URL=https://music.example.com
docker compose -f deploy/docker-compose.yml up --build
```

Local HTTP (no TLS) for development:

```bash
export PUBLIC_BASE_URL=http://127.0.0.1:4533
docker compose -f deploy/docker-compose.yml up --build
```

Gateway listens on host **4533**. Point FTP Music at
`http://127.0.0.1:4533` (or your HTTPS hostname), not at Navidrome.

### 3.4 TLS in front of the gateway

Terminate TLS at Caddy or nginx. Forward `X-Forwarded-Proto: https` so the
gateway sets the `memberToken` cookie as **Secure**.

**Caddy** (gateway on `127.0.0.1:4533`):

```caddy
music.example.com {
  reverse_proxy 127.0.0.1:4533
}
```

**nginx**:

```nginx
server {
  listen 443 ssl;
  server_name music.example.com;
  # ssl_certificate / ssl_certificate_key ...

  location / {
    proxy_pass http://127.0.0.1:4533;
    proxy_http_version 1.1;
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_buffering off;          # streams + SSE
    proxy_read_timeout 3600s;     # SSE keep-alive
  }
}
```

Set `PUBLIC_BASE_URL=https://music.example.com`.

### 3.4.1 Cast (LAN HTTP only)

FTP Music Cast (Nest Hub / Default Media Receiver) is **LAN-only** and uses
**HTTP** stream URLs — not HTTPS contentIds and not a public tunnel path.

When you put a reverse proxy / edge in front of `ftpmusic-session`, keep these
constraints or Cast will connect but stay silent:

1. **Allow cleartext HTTP** for Subsonic media on the LAN:
   `/rest/stream`, `/rest/getCoverArt`, `/rest/download` (and the same paths
   when clients use the gateway’s LAN IPv4 as `Host`).
2. **Do not force those paths to HTTPS** with a blanket `:80` → `:443`
   redirect that outranks an explicit media router. Cast receivers on this
   stack cannot play HTTPS contentIds.
3. **Restrict Cast HTTP to the LAN** (IP allowlist). Do not expose Cast media
   HTTP through a public CDN/tunnel the way you expose HTTPS party/Subsonic for
   phones off-LAN.
4. **Security headers on media bodies:** stream/cover responses must allow
   cross-origin use (`Cross-Origin-Resource-Policy: cross-origin`). Page-level
   `CORP: same-origin` / CSP on `/rest/stream` can leave the receiver in
   LOADING after HTTP 206. The gateway sets this for media paths; do not
   re-add stricter CORP on those responses at the edge.
5. Prefer **site-local IPv4** stream URLs for Cast (the Android app rewrites
   when a LAN A exists). Dual-stack public AAAA + “always HTTPS” edges will
   break hostname HTTP even if Traefik is correct on LAN IPv4.

Phone HTTPS Subsonic / party over TLS can stay as usual. Cast is the exception.

Smoke (from a LAN host; replace `GATEWAY_LAN_IP`):

```bash
# Must NOT be 301/308
curl -4 -sI -H "Host: $GATEWAY_LAN_IP" \
  "http://$GATEWAY_LAN_IP/rest/stream?id=x&u=x&t=x&s=x&v=1.16.1&c=ftpmusic" | head -5

# Party / SPA can still redirect HTTP → HTTPS
curl -4 -sI -H "Host: music.example.com" \
  "http://$GATEWAY_LAN_IP/party/" | head -3
```

### 3.5 Local binary (no Docker)

```bash
cd ftpmusic-session
cp .env.example .env
# Set ND_BASE_URL to your existing Navidrome (e.g. http://127.0.0.1:4533)
# If ND already uses 4533, run the gateway on 8080 and set PUBLIC_BASE_URL accordingly.
make build
make run
```

Ensure Navidrome is reachable at `ND_BASE_URL` and that you are not publishing
two competing public `/rest` endpoints.

### 3.6 Private upload and hard-link share (ADR-0190)

Optional. Contract: [ADR-0190](adr/0190-private-upload-hardlink-share.md),
[ADR-0186](adr/0186-library-upload-session-multilib.md) (multi-library,
watcher-only, no ND admin credentials),
[library-upload-spec.md](../specs/library-upload-spec.md). Navidrome has no
upload API. The gateway writes a private file and, on share, hard-links it
into the standard library. `deploy/docker-compose.yml` and `.env.example`
ship the knobs commented out.

**Layout (one filesystem inside the shared volume):**

```text
/music/public/                      # standard / default ND library
/music/public/shared/{username}/    # hard links that user published
/music/private/{username}/          # ops-provisioned ND library
/music/.spool/                      # temp; not a library
```

`public/shared/{username}/` is a folder inside the standard library, not its
own library. A bare directory is not private; privacy is the Navidrome
library ACL. Admins see all libraries. `link(2)` only: if `public/`,
`private/`, and `.spool` are not the same filesystem, the call returns `409`
`crossDeviceLink`. There is no copy fallback.

**When enabling upload:**

1. Mount the same music tree on **Navidrome** (typically `:ro`) and on
   **ftpmusic-session** (`:rw`).
2. Set `MUSIC_UPLOAD_ROOT=/music` on the session service. Leave it unset to
   keep the feature off — library routes return `501` `uploadDisabled`
   before the body is read.
3. Keep ND’s default library path at `/music/public`, not the volume root.
   Do not add a library for `public/shared` or for `.spool`.
4. Pipeline default is `validate,publish` (magic-byte sniff, then hard-link
   into `private/{username}/`). An operator may mount an executable and set
   `UPLOAD_PIPELINE=validate,script:to-opus,publish` with
   `UPLOAD_SCRIPTS_DIR` and `UPLOAD_SCRIPT_TIMEOUT` (`2m` default; `10m` and
   `30s` are valid). The process refuses to boot if that pipeline is invalid.
   This phase does not ship the Opus script. See the spec for the script
   environment (no Subsonic credentials).

Illustrative fragment (uncomment only on the deployment you are enabling):

```yaml
services:
  navidrome:
    volumes:
      - ${MUSIC_DIR:-./music}:/music:ro
  ftpmusic-session:
    environment:
      MUSIC_UPLOAD_ROOT: /music
      UPLOAD_MAX_BYTES: "104857600"
      UPLOAD_PIPELINE: validate,publish
      # UPLOAD_SCRIPTS_DIR: /opt/ftpmusic/pipeline
      # UPLOAD_SCRIPT_TIMEOUT: 2m
      # UPLOAD_PIPELINE: validate,script:to-opus,publish
    volumes:
      - session-data:/data
      - ${MUSIC_DIR:-./music}:/music   # rw — same filesystem as ND's music mount
```

**Provision a private library for user `alice` (ops, once per user):**

1. On the host (or in a volume helper). The session will not mkdir
   `private/alice`:

   ```bash
   mkdir -p "$MUSIC_DIR/public" "$MUSIC_DIR/private/alice"
   ```

2. As Navidrome **admin** (UI or Native API):
   - Ensure the **public** library path is `/music/public` (default library).
   - Create a library named e.g. `alice` with path `/music/private/alice`.
   - Edit user `alice` → Libraries → grant **public** (if desired) + **alice**.
     Admins see all libraries automatically.

3. Verify as `alice` via Subsonic `getMusicFolders` (through the gateway): the
   private library appears.

4. Confirm the ND filesystem watcher / scan schedule is active. The session
   does not call `startScan` and does not store ND admin credentials. After
   upload, both the private name and a later shared name show up when the
   watcher indexes them. Listeners of both libraries see two catalog rows for
   one inode. The Android app calls `getArtists` and `getAlbumList2` with no
   `musicFolderId` and has no library column, so personal tracks mix into
   Artists and Albums until a later app change. `getArtist` does not honor
   `musicFolderId` (navidrome issue 5539).

5. AuthZ: any authenticated Subsonic user uploads only into their own
   `private/{username}/`. There is no `scope=public` and no admin public
   upload. Share hard-links a basename into `public/shared/{username}/`
   (the session may mkdir that folder when `public/` already exists).
   Unshare unlinks only that public name; private bytes stay. Missing
   `private/{username}/` → HTTP `503` `privateLibraryNotProvisioned`.
   Username path segment must match `[A-Za-z0-9._-]+`.

**Gateway routes** (not pass-through to ND):

- `POST /rest/ext/library/upload` — one file part, no `scope`. `202`
  `{"filename","message":"queued for indexing"}`.
- `POST /rest/ext/library/shares` — JSON `{"filename":"song.mp3"}`. `202`
  `{"filename","shared":true}`. The same inode already linked returns the
  existing public name.
- `DELETE /rest/ext/library/shares/{filename}` — `204`.
- `GET /rest/ext/library/shares` — JSON array of basenames. No SQLite.

Party member tokens alone are not sufficient. Subsonic `u` with `t`+`s` or
`p` is required.

## 4. Pointing FTP Music at the gateway

1. In FTP Music server settings, set the **server URL** to the **gateway**
   (`https://music.example.com` or `http://127.0.0.1:4533`).
2. Use the same Navidrome username and Subsonic password/token as before.
3. On login / server save, probe:

   ```http
   GET {baseUrl}/rest/ext/party/health
   ```

   Success:

   ```json
   { "ok": true, "version": "1", "protocolVersion": 2, "ndReachable": true, "push": "sse" }
   ```

4. If this returns **404**, you are talking to stock Navidrome: Web Jam is
   unavailable. Library streaming still works only if that URL is actually ND.
5. All existing Subsonic calls (`ping`, `search3`, `stream`, playlists, …)
   continue through the pass-through proxy. Song/album IDs are not rewritten.

## 5. SPA guest link flow

Guests need **no** Navidrome account. They join with `joinCode` and an optional
PIN, then receive an HttpOnly `memberToken` cookie.

```text
Host (ND user)
  POST /rest/ext/party/sessions          → joinCode, spaUrl, memberToken, memberId
  POST …/playback-node                   → ND Subsonic query auth + host memberToken
  GET  …/events?role=playbackNode        → SSE (cookie or memberToken)

Guest browser
  GET  /party/{joinCode}                 → SPA shell
  GET  /rest/ext/party/resolve?code=     → sessionId, pinRequired, spaUrl
  POST …/sessions/{id}/join              → memberToken cookie
  GET  …/events?role=member              → SSE with credentials: include
  REST queue / transport / library/search
```

### 5.1 Create a party (host)

Replace `USER`, `TOKEN`, `SALT` with Subsonic credentials. Gateway at
`http://127.0.0.1:4533`:

```bash
curl -sS -X POST \
  'http://127.0.0.1:4533/rest/ext/party/sessions?u=USER&t=TOKEN&s=SALT&v=1.16.1&c=ftpmusic' \
  -H 'content-type: application/json' \
  -d '{"displayName":"Host","pin":"1234","seedTrackIds":[]}'
```

Response includes `joinCode`, `spaUrl` (share this), `memberToken`, `memberId`,
`eventsUrl`, and `session`.

Without a PIN, omit `"pin"` or send `""`.

### 5.2 Resolve and join (guest)

```bash
curl -sS 'http://127.0.0.1:4533/rest/ext/party/resolve?code=JOINCODE'
# { "sessionId":"…", "spaUrl":"…", "eventsUrl":"…", "pinRequired": true }

curl -sS -c cookies.txt -X POST \
  "http://127.0.0.1:4533/rest/ext/party/sessions/SESSION_ID/join" \
  -H 'content-type: application/json' \
  -d '{"joinCode":"JOINCODE","pin":"1234","displayName":"Ada"}'
```

The SPA at `{PUBLIC_BASE_URL}/party/{joinCode}` does this automatically: it
reads `pinRequired` from resolve, shows the PIN field before join, then uses
the `memberToken` cookie for REST and SSE (`credentials: include`). The SSE URL
does **not** put the token in the query string.

### 5.3 Playback-node register (host phone)

`POST /rest/ext/party/sessions/{id}/playback-node` requires **both**:

1. Host `memberToken` (`Authorization: Bearer …` or cookie)
2. Valid Navidrome Subsonic query params (`u`, `t`+`s` or `p`, `v`, `c`) whose
   username matches `session.hostUser`

Heartbeat (`POST …/playback-node/heartbeat`) uses the host member token only
**after** a lease exists; registering first is required.

## 6. Android / playback-node integration checklist

Request bodies: [`ftpmusic-session/api/openapi.yaml`](../ftpmusic-session/api/openapi.yaml).

1. Probe `GET /rest/ext/party/health`. Cache availability on the server config.
2. **Start party:** `POST /rest/ext/party/sessions` with host Subsonic auth;
   optional `seedTrackIds`, `pin`, `idleTtlSeconds`.
3. **Register lease:** `POST …/playback-node` with `{ "deviceId": "…" }` plus
   ND auth + host member token.
4. **Subscribe:** `GET …/events?role=playbackNode` (SSE). Apply `delta` /
   `welcome` snapshots to Dual / ExoPlayer / Cast. Guests never become Cast
   senders.
5. **Heartbeat:** `POST …/playback-node/heartbeat` with position / transport
   projection **after** the lease exists (`409`/`conflict` if registered late).
6. **While the party is live:** treat sidecar CAS as control SoT. Block native
   queue edits or forward them through `/queue` (no Dual split-brain).
7. **Share** `spaUrl` with guests. **End:** `DELETE …/sessions/{id}` (host).
8. Process death: re-register playback-node, resubscribe SSE, recover from
   session snapshot (not a Navidrome playlist).

Mode A (`host_speaker`) audio is **host-only** (phone / Cast / BT); guest
browsers are control + browse only. Mode B (`listen_along`) adds queue-scoped
browser stream via `…/library/stream/{trackId}` (ADR-0174).

## 7. Security and exposure model

Guest ACL is **link secrecy + optional PIN + idle TTL + rate limits**, not
Navidrome accounts.

- Anyone with the live `/party/{joinCode}` link can browse the **proxied host
  library** for the session lifetime (host-mediated `search3` / album / song).
- Default idle TTL is **4 hours**; expired sessions drop codes, tokens, and
  library proxy.
- Search is rate-limited per member (`SEARCH_RATE_PER_MIN`).
- Membership token: HttpOnly cookie, `SameSite=Lax`, `Secure` when the request
  is TLS or `X-Forwarded-Proto: https`. Do not put tokens in URLs.
- Host create and playback-node **register** still require Navidrome Subsonic
  credentials; guests never receive host passwords.
- Keep Navidrome’s **admin UI** off the public gateway vhost when possible
  (internal URL or a separate hostname).

## 8. Verification / smoke test

- [ ] `GET {gateway}/healthz` → `{ "ok": true }`
- [ ] `GET {gateway}/rest/ext/party/health` → `ok: true`, `protocolVersion: 2`, `ndReachable: true`,
      `push: "sse"`
- [ ] Pass-through: `GET {gateway}/rest/ping.view?u=…&t=…&s=…&v=1.16.1&c=ftpmusic&f=json`
- [ ] Create session (host Subsonic auth); copy `spaUrl`
- [ ] Open SPA; if `pinRequired`, PIN field is visible **before** join
- [ ] Guest join without an ND account; search library; add / play-next
- [ ] Transport play / pause / skip (node online); host-offline banner when
      lease is stale
- [ ] SSE EventSource URL has `role=` only — **no** `memberToken=` query param
- [ ] Queue remove of the current track leaves transport on a live entry or
      stopped
- [ ] Queue move up/down works when reorder is permitted

## 9. Troubleshooting

| Symptom | Likely cause | Fix |
|---------|----------------|-----|
| `ndReachable: false` | Wrong `ND_BASE_URL`, ND down, Docker DNS | Point at `http://navidrome:4533` on the Compose network; check ND logs |
| Health 404 | App still aimed at raw Navidrome | Change FTP Music server URL to the gateway |
| SPA HTML but blank/broken JS/CSS | Missing `web/party/dist` or wrong `STATIC_DIR` | `make spa` / image build; `STATIC_DIR=/app/web/party/dist` |
| `spaUrl` uses localhost in production | `PUBLIC_BASE_URL` not the public origin | Set `https://music.example.com` |
| Join/SSE 401 after HTTPS proxy | Cookie not `Secure` / proto not forwarded | Send `X-Forwarded-Proto: https`; use HTTPS `PUBLIC_BASE_URL` |
| Playback-node 401 | Missing ND `u`/`t`/`s` (or `p`) on register | Add Subsonic query auth; username must match `hostUser` |
| Playback-node 403 | Guest token or ND user ≠ host | Use host member token + host ND user |
| Heartbeat 409 | No lease yet | `POST …/playback-node` first |
| PIN join fails / no PIN field | Stale SPA or wrong code | Confirm resolve `pinRequired`; rebuild SPA; check join body `pin` |
| Streams stall / no Range | Buffering proxy | Disable proxy buffering; long read timeout for `stream` and SSE |
| Cast connects but silent / LOADING | HTTP Cast URL 308→HTTPS, tunnel-only media, or CORP `same-origin` on streams | See §3.4.1 — LAN HTTP media without HTTPS redirect; LAN allowlist; CORP `cross-origin` on stream/cover |
| Party vanished after idle | TTL GC | Recreate session; raise `PARTY_IDLE_TTL` if needed |
| Upload `501` | `MUSIC_UPLOAD_ROOT` unset | Set env + share one music volume rw with session (§3.6) |
| Upload `503 privateLibraryNotProvisioned` | Private dir / ND library missing | mkdir `private/{username}` + ND library + user ACL. Session does not create them (§3.6) |
| Upload or share `409 crossDeviceLink` | `public/`, `private/`, and `.spool` are not one filesystem | Keep a single music volume. No copy fallback (§3.6) |
| Upload `422 pipelineFailed` | A pipeline script failed | Temp dir is removed; private library unchanged. `step` names the script (§3.6) |
| Uploaded file never appears | Wrong ND library path / watcher off | Library path must be `/music/public` or `/music/private/{username}`; `.spool` is not a library |

## 10. Related docs

- [ADR-0169: Web Jam control plane](adr/0169-web-jam-sidecar-control-plane.md)
- [ADR-0190: Private upload and hard-link share](adr/0190-private-upload-hardlink-share.md)
- [ADR-0186: Library upload + multi-library](adr/0186-library-upload-session-multilib.md)
- [Library upload spec](../specs/library-upload-spec.md)
- [Navidrome session sidecar (architecture)](NAVIDROME_SESSION_SIDECAR.md)
- [Web Jam control page spec](../specs/web-jam-control-page-spec.md)
- [SPA wireframe](web-jam-control-page-wireframe.md)
- [OpenAPI](../ftpmusic-session/api/openapi.yaml)
- [ftpmusic-session README](../ftpmusic-session/README.md)
- [Navidrome API capabilities](NAVIDROME-API-CAPABILITIES.md)
