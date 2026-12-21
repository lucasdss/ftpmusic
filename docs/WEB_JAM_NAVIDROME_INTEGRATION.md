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
| `/rest/ext/library/*` | Gateway | Private upload, hard-link share, and phone pairing sessions ([ADR-0190](adr/0190-private-upload-hardlink-share.md), [ADR-0193](adr/0193-library-upload-pairing.md); off unless `MUSIC_UPLOAD_ROOT` set). |
| `/party/{joinCode}` and `/party/assets/*` | Gateway | Web Jam SPA |
| `/library` and `/library/assets/*` | Gateway | Library upload SPA ([ADR-0192](adr/0192-serve-library-upload-spa.md)). Phone pairing code only ([ADR-0193](adr/0193-library-upload-pairing.md)); cookie uploads. |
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
| `STATIC_DIR` | Built party SPA | `/app/web/party/dist` |
| `LIBRARY_STATIC_DIR` | Built library upload SPA ([ADR-0192](adr/0192-serve-library-upload-spa.md)) | `/app/web/library/dist` |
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
| `LIBRARY_PAIR_TTL` | Pending pairing-code lifetime ([ADR-0193](adr/0193-library-upload-pairing.md)) | `3m` |
| `LIBRARY_SESSION_IDLE` | Sliding idle for `libraryToken` cookie | `15m` |
| `LIBRARY_SESSION_MAX` | Absolute max age from Start | `6h` |
| `LIBRARY_SESSION_LIMIT` | Max pending+active rows per username | `8` |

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

### 3.6 Private upload, pairing, and hard-link share (ADR-0190 / ADR-0193)

Optional. Contracts: [ADR-0190](adr/0190-private-upload-hardlink-share.md),
[ADR-0193](adr/0193-library-upload-pairing.md),
[ADR-0186](adr/0186-library-upload-session-multilib.md) (multi-library,
watcher-only, no ND admin credentials in the session),
[library-upload-spec.md](../specs/library-upload-spec.md),
[library-upload-web-spec.md](../specs/library-upload-web-spec.md).

Navidrome has no music upload API. The gateway writes into an
**ops-provisioned** private directory and, on share, hard-links into the
standard library. The session never creates a Navidrome library, never
stores ND admin credentials, and never calls `startScan`.
`deploy/docker-compose.yml` and `.env.example` ship the knobs commented out.

**Who does what**

| Actor | Responsibility |
|-------|----------------|
| Operator | Shared music volume; `MUSIC_UPLOAD_ROOT`; ND default library = `/music/public`; per-user `mkdir private/{user}` + ND library + ACL |
| FTP Music app | Settings → Library upload: Start code, copy `/library` URL, list/revoke sessions (Subsonic) |
| Browser at `/library` | Type the code; upload with HttpOnly `libraryToken` cookie. No ND password on the page |
| Session | Write/share files; mint/redeem pairing codes; idle/absolute cookie expiry |

**Layout (one filesystem inside the shared volume):**

```text
/music/public/                      # standard / default ND library
/music/public/shared/{username}/    # hard links that user published
/music/private/{username}/          # ops-provisioned ND library root
/music/.spool/                      # temp; not a library
```

`public/shared/{username}/` is a folder inside the standard library, not its
own library. A bare directory is not private; privacy is the Navidrome
library ACL. Admins see all libraries. `link(2)` only: if `public/`,
`private/`, and `.spool` are not the same filesystem, share returns `409`
`crossDeviceLink`. There is no copy fallback.

#### Enable the feature (once per deployment)

1. Mount the **same** music tree on **Navidrome** (typically `:ro`) and on
   **ftpmusic-session** (`:rw`).
2. Set `MUSIC_UPLOAD_ROOT=/music` on the session service. Leave it unset to
   keep the feature off — library API routes return `501` `uploadDisabled`
   before the body is read. `/library` still loads; redeem/upload then show
   that the feature is off.
3. Set `PUBLIC_BASE_URL` to the public HTTPS origin clients use. Start
   responses embed `pageUrl` as `{PUBLIC_BASE_URL}/library`.
4. The TLS terminator must allow request bodies of at least
   `UPLOAD_MAX_BYTES` (default 100 MiB).
5. Keep ND’s default library path at `/music/public`, not the volume root.
   Do not register a library for `public/shared` or for `.spool`.
6. Pairing defaults (`LIBRARY_PAIR_TTL=3m`, `LIBRARY_SESSION_IDLE=15m`,
   `LIBRARY_SESSION_MAX=6h`, `LIBRARY_SESSION_LIMIT=8`) are fine for most
   installs. Invalid durations fail process start.
7. Pipeline default is `validate,publish` (magic-byte sniff, then place
   under `private/{username}/`). Optional `script:` steps need
   `UPLOAD_SCRIPTS_DIR` / `UPLOAD_SCRIPT_TIMEOUT`. Invalid pipelines refuse
   boot. This phase does not ship an Opus script.

Illustrative fragment (uncomment only on the deployment you are enabling):

```yaml
services:
  navidrome:
    volumes:
      - ${MUSIC_DIR:-./music}:/music:ro
  ftpmusic-session:
    environment:
      PUBLIC_BASE_URL: https://music.example.com
      MUSIC_UPLOAD_ROOT: /music
      UPLOAD_MAX_BYTES: "104857600"
      UPLOAD_PIPELINE: validate,publish
      # LIBRARY_PAIR_TTL: 3m
      # LIBRARY_SESSION_IDLE: 15m
      # LIBRARY_SESSION_MAX: 6h
      # LIBRARY_SESSION_LIMIT: "8"
      # UPLOAD_SCRIPTS_DIR: /opt/ftpmusic/pipeline
      # UPLOAD_SCRIPT_TIMEOUT: 2m
      # UPLOAD_PIPELINE: validate,script:to-opus,publish
    volumes:
      - session-data:/data
      - ${MUSIC_DIR:-./music}:/music   # rw — same filesystem as ND's music mount
```

#### Provision a private library for user `alice` (ops, once per user)

Do this for every Subsonic username that should upload. The session will
**not** mkdir `private/alice` and will **not** call Navidrome’s library API.

1. Create the directories on the host (or a volume helper). Navidrome also
   refuses to create a library for a path that does not exist:

   ```bash
   mkdir -p "$MUSIC_DIR/public" "$MUSIC_DIR/private/alice"
   # ensure the navidrome process can read these paths
   ```

2. As Navidrome **admin**, prefer the ND **UI** (hit ND **directly**, not
   the public gateway’s `/app` if you kept admin off the gateway):
   - Settings → Libraries: default / public library path = `/music/public`.
   - Add a library named e.g. `alice` with path `/music/private/alice`.
   - Users → `alice` → Libraries: grant **public** (if they should see the
     shared catalog) **and** **alice**. Admins see every library.

   Optional Native API (ND **0.58+**, admin JWT; call ND’s internal URL,
   e.g. `http://navidrome:4533`, not the public gateway):

   ```bash
   # Obtain an admin JWT from ND (UI login / native auth), then:
   curl -sS -X POST 'http://navidrome:4533/api/library' \
     -H "x-nd-authorization: Bearer $ND_ADMIN_JWT" \
     -H 'content-type: application/json' \
     -d '{"name":"alice","path":"/music/private/alice"}'
   # Then assign libraries to the user via ND UI, or PUT /api/user/{id}/library
   # with the library IDs your ND version expects.
   ```

3. Verify as `alice` through the **gateway** Subsonic API:

   ```bash
   curl -sS "https://music.example.com/rest/getMusicFolders?u=alice&p=SECRET&v=1.16.1&c=curl&f=json"
   ```

   The private library must appear in `musicFolder`.

4. Confirm ND’s filesystem watcher / scan schedule is active
   (`ND_SCANSCHEDULE` in Compose is fine). After upload, files appear when
   the watcher indexes them. Shared files produce two catalog rows for one
   inode. FTP Music still calls `getArtists` / `getAlbumList2` without
   `musicFolderId`, so private tracks can mix into Artists/Albums until a
   later app change. `getArtist` ignores `musicFolderId` (navidrome #5539).

#### Auth and how users upload

- **Phone (FTP Music):** Subsonic `u` with `t`+`s` or `p`. Settings →
  Library upload → Start session → show code + `pageUrl` → poll sessions →
  Revoke / Stop all.
- **Browser (`/library`):** Type the 8-character code (display `XXXX-XXXX`).
  Redeem sets HttpOnly `libraryToken` (`Path=/rest/ext/library`,
  `SameSite=Lax`, `Secure` on HTTPS). Upload and shares use that cookie.
  Idle 15m sliding (cookie re-issued on successful library calls); absolute
  6h from Start; Sign out / revoke ends the grant.
- **Ops / curl:** Subsonic query auth still works on upload/shares without
  pairing.
- Party `memberToken` alone is always `401` on library routes.
- Destination is always that user’s `private/{username}/`. No `scope=public`.
  Missing `private/{username}/` → `503` `privateLibraryNotProvisioned`.
  Username segment must match `[A-Za-z0-9._-]+`.

#### Gateway routes (not pass-through to ND)

Pairing ([ADR-0193](adr/0193-library-upload-pairing.md)):

- `POST /rest/ext/library/sessions` — Subsonic. Optional `{"label"}`.
  Returns `{code,expiresIn,pageUrl,id}`. Replaces unused pending only.
  Cap 8 live rows → `409 sessionLimit`.
- `POST /rest/ext/library/sessions/redeem` — JSON `{"code"}`. `204` +
  `Set-Cookie`. Generic `401` on failure. 10 attempts/min/IP; five misses
  on the **same** code burn that pending row.
- `GET /rest/ext/library/sessions` — Subsonic or cookie. Public rows only
  (no code/hash). `current: true` only for the cookie that listed.
- `DELETE /rest/ext/library/sessions/{id}` — revoke one.
- `DELETE /rest/ext/library/sessions` — cookie: this session; Subsonic: all
  for that user.

Upload / share ([ADR-0190](adr/0190-private-upload-hardlink-share.md)):

- `POST /rest/ext/library/upload` — one file part, no `scope`. Cookie or
  Subsonic. `202` `{"filename","message":"queued for indexing"}`.
- `POST /rest/ext/library/shares` — JSON `{"filename":"song.mp3"}`. `202`
  `{"filename","shared":true}` (same inode already linked returns the
  existing public name).
- `DELETE /rest/ext/library/shares/{filename}` — `204`.
- `GET /rest/ext/library/shares` — JSON array of basenames.

#### Smoke checklist

1. `MUSIC_UPLOAD_ROOT` unset → any library API → `501`.
2. Mount + env set, but no `private/alice` → Start may succeed; upload as
   alice → `503 privateLibraryNotProvisioned`.
3. After provision: phone Start → open `pageUrl` → type code → upload a
   small mp3 → `202` → wait for ND watcher → track visible to alice.
4. Publish from the page → file under `public/shared/alice/` → second
   catalog row for listeners of the public library.
5. Idle: stop using the page for >15m → next call `401` → code form again.

### 3.7 Private-library cloud ingest (ADR-0196)

Optional. Enable only after §3.6. Contracts:
[ADR-0196](adr/0196-private-library-cloud-ingest.md),
[cloud-library-ingest-spec.md](../specs/cloud-library-ingest-spec.md),
[openapi.yaml](../ftpmusic-session/api/openapi.yaml).

A paired `/library` user connects Google Drive or OneDrive, picks one folder,
and the session copies audio through the existing upload pipeline into
`private/{username}/`. The Android app does not change. Live FUSE or rclone
mounts stay rejected. Provider tokens never go to the browser or the app.

#### Enable

Leave every cloud variable unset to keep the feature off. Cloud routes then
return `501` `cloudDisabled`. Manual upload still works when
`MUSIC_UPLOAD_ROOT` is set.

1. Finish the §3.6 music volume, `MUSIC_UPLOAD_ROOT`, and
   `private/{username}/` provision. A missing private directory returns
   `503` `privateLibraryNotProvisioned` on start and folder pick.
2. Set `PUBLIC_BASE_URL` to the public HTTPS origin. Redirect URIs are built
   from that value, not from the request Host.
3. Create one confidential OAuth client per provider you want to offer.
   Register these exact redirect URIs:
   - `{PUBLIC_BASE_URL}/rest/ext/library/cloud/google/callback`
   - `{PUBLIC_BASE_URL}/rest/ext/library/cloud/onedrive/callback`
4. Set `CLOUD_TOKEN_KEY` to 32 random bytes, as 64 hex characters or standard
   base64. Keep the key in the process environment. Do not put it in the
   image, in `cloud.db`, or in the same backup bundle as that database
   unless the backup itself is encrypted.
5. Set a complete client pair: `GOOGLE_DRIVE_CLIENT_ID` with
   `GOOGLE_DRIVE_CLIENT_SECRET`, and/or `ONEDRIVE_CLIENT_ID` with
   `ONEDRIVE_CLIENT_SECRET`. A half pair, or a client id with a missing or
   short key, fails process start.
6. Google scope is `drive.readonly`. OneDrive scopes are `offline_access`
   and `Files.Read`. Those scopes can read the connected account. The worker
   walks only the folder the user picked.
7. `cloud.db` is created beside `KV_PATH` (Compose: `/data/cloud.db` on the
   session volume). Restrict that volume to the session process. Sealed
   tokens still need `CLOUD_TOKEN_KEY` to open.

#### What the session enforces

| Control | Rule |
| --- | --- |
| Auth | Every cloud route uses the library session: `libraryToken` cookie or Subsonic `u` with `t`+`s` or `p`. A party `memberToken` alone is `401`. |
| Cookie | `libraryToken` is HttpOnly, `Path=/rest/ext/library`, `SameSite=Lax`, and `Secure` on HTTPS. |
| OAuth | Authorization code with PKCE. `state` is random, stored server-side, single-use, 10 minute TTL, and bound to username and provider. The callback username must match `state`. The PKCE verifier never leaves the server. |
| Start | `GET .../start` rejects `Sec-Fetch-Site: cross-site` and a present Origin that is not allowlisted. The `/library` connect link is a same-origin navigation. A ninth outstanding start for one user returns `429` `rateLimited`. |
| Mutations | Folder pick and disconnect are POST and require an allowlisted Origin unless the caller uses Subsonic query credentials. |
| Tokens | Refresh and access tokens are AES-GCM sealed in `cloud.db`. `GET .../cloud` returns providers and connection status only. The success redirect is `/library` with no tokens. |
| Folder ids | User-supplied ids must be opaque. URLs, paths, spaces, and `..` return `400` `invalidCloudFolder`. |
| Download | The session builds the provider download URL from the file id. Redirects may follow only the provider host allowlist in `internal/cloud/provider.go`, and at most five hops. |
| Files | Each download streams into `library.Upload`. The basename jail, `UPLOAD_MAX_BYTES`, magic-byte sniff, and publish path are the same as manual upload. |
| Logs | Session request logs record method, route pattern, and status. They do not record the query string. |

#### Operator duties the code does not cover

- Terminate TLS in front of the gateway. Use an HTTPS `PUBLIC_BASE_URL`.
- At the reverse proxy, do not retain callback query strings. The callback
  URL carries the OAuth `code` and `state`. `Referrer-Policy: no-referrer`
  keeps those values out of the next `Referer`, and it does not redact an
  access log.
- Size and monitor the shared music volume. There is no per-user import
  quota beyond `UPLOAD_MAX_BYTES`. One connected folder can copy until the
  disk is full, and a full disk then blocks upload and share for everyone
  on that volume.
- One process worker imports connections one after another, and repeats
  about every 15 minutes. A large or slow folder delays other users'
  imports. Party and upload HTTP stay available.
- Disconnect deletes the local grant and stops further publishes. Google
  revoke is attempted. OneDrive revoke is a no-op, so the user should also
  remove the app in the Microsoft account if the grant must die at the
  provider.
- Rotating `CLOUD_TOKEN_KEY` makes existing sealed grants unreadable. Users
  must connect again. Deleting `cloud.db` has the same effect.
- A crash between publish and the ledger write can leave a second
  collision-renamed copy on the next pass.
- Back up `cloud.db` as a secret store. Anyone who can write that database
  and knows `CLOUD_TOKEN_KEY` can replace a sealed grant.

#### What this feature does not do

- It does not mount the cloud folder, call Navidrome admin APIs, or create
  `private/{username}/`.
- It does not delete a private file when the cloud file disappears.
- It does not give the browser, the Android app, or a party guest a
  provider token.
- It does not accept a user-supplied download URL.

#### Smoke

1. Cloud env unset: `GET /rest/ext/library/cloud` returns `501`
   `cloudDisabled`.
2. Env set, user paired, private directory present: the `/library` page
   shows Connect for each configured provider.
3. Connect, pick a small folder, wait for `connected`, and confirm the
   files appear under `private/{username}/` after the watcher indexes them.
4. `GET /rest/ext/library/cloud` shows counts and no token fields.
5. Disconnect returns `204`. A later folder list returns `409`
   `cloudNotConnected`.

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
- Cloud ingest secrets, OAuth redirect URIs, token storage, and proxy log
  rules are in [§3.7](#37-private-library-cloud-ingest-adr-0196).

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
| Upload / pairing `501` | `MUSIC_UPLOAD_ROOT` unset | Set env + share one music volume rw with session (§3.6) |
| Upload `503 privateLibraryNotProvisioned` | Private dir missing (ND library/ACL may also be missing) | mkdir `private/{username}` + ND library + user ACL. Session does not create them (§3.6) |
| ND “Invalid library path” | Path does not exist or ND cannot see the mount | mkdir first; ensure ND’s mount covers `/music/private/...` |
| Upload or share `409 crossDeviceLink` | `public/`, `private/`, and `.spool` are not one filesystem | Keep a single music volume. No copy fallback (§3.6) |
| Upload `422 pipelineFailed` | A pipeline script failed | Temp dir is removed; private library unchanged. `step` names the script (§3.6) |
| Uploaded file never appears | Wrong ND library path / watcher off / ACL | Library path must be `/music/public` or `/music/private/{username}`; user must be granted that library; `.spool` is not a library |
| `/library` asks for a password | Stale SPA / old docs | Rebuild image; page is code-only (ADR-0193). Start a code in Settings |
| Redeem `401` “That code did not work” | Typo, expired (3m), burned (5 misses), or already used | Start a new code on the phone |
| Redeem `429` | >10 redeem attempts/min from that IP | Wait a minute; do not script-guess codes |
| Pairing `409 sessionLimit` | 8 live pending+active rows | Revoke a session in Settings, then Start again |
| `pageUrl` is localhost in production | `PUBLIC_BASE_URL` wrong | Set the public HTTPS origin (§3.1 / §3.6) |
| Cookie works then dies after ~15m idle | Expected idle expiry | Enter a new code; successful library calls slide idle |

## 10. Related docs

- [ADR-0169: Web Jam control plane](adr/0169-web-jam-sidecar-control-plane.md)
- [ADR-0190: Private upload and hard-link share](adr/0190-private-upload-hardlink-share.md)
- [ADR-0192: Serve `/library`](adr/0192-serve-library-upload-spa.md)
- [ADR-0193: Phone pairing for library upload](adr/0193-library-upload-pairing.md)
- [ADR-0186: Library upload + multi-library](adr/0186-library-upload-session-multilib.md)
- [Library upload spec](../specs/library-upload-spec.md)
- [Library upload web spec](../specs/library-upload-web-spec.md)
- [Navidrome session sidecar (architecture)](NAVIDROME_SESSION_SIDECAR.md)
- [Web Jam control page spec](../specs/web-jam-control-page-spec.md)
- [SPA wireframe](web-jam-control-page-wireframe.md)
- [OpenAPI](../ftpmusic-session/api/openapi.yaml)
- [ftpmusic-session README](../ftpmusic-session/README.md)
- [Navidrome API capabilities](NAVIDROME-API-CAPABILITIES.md)
