# ftpmusic-session

Navidrome-facing **Web Jam** sidecar: transparent Subsonic reverse proxy +
party control plane (`/rest/ext/party/*`) + mobile-first SPA at
`/party/{joinCode}`.

Design lock: [ADR-0169](../docs/adr/0169-web-jam-sidecar-control-plane.md),
[Web Jam spec](../specs/web-jam-control-page-spec.md),
[sidecar doc](../docs/NAVIDROME_SESSION_SIDECAR.md).

**Full integration guide (deploy with Navidrome, guest links, TLS, smoke tests):**
[docs/WEB_JAM_NAVIDROME_INTEGRATION.md](../docs/WEB_JAM_NAVIDROME_INTEGRATION.md).

## What it does

| Path | Behavior |
|------|----------|
| `/rest/*` (except `/rest/ext/party/*`) | Pass-through to Navidrome (XML/JSON, streaming, Range) |
| `/rest/ext/party/*` | Session SoT, CAS queue/transport, library proxy, SSE |
| `/party/{joinCode}` | Web Jam SPA (host + guests) |
| `/healthz` | Process liveness |
| `/metrics` | Prometheus metrics (scrape privately; not for public vhost) |

Guests join with a shareable link + optional PIN. They never need a Navidrome
account. The Android app is the **playback node** (audio / Cast); browsers are
control-only in v1.

## Quick start (local)

Prerequisites: Go 1.22+, Node 20+, a reachable Navidrome instance.

```bash
cp .env.example .env
# point ND_BASE_URL at your Navidrome

make build          # builds SPA + gateway binary
make test           # Go + SPA unit tests
make run            # listens on :8080 by default

From the repo root, use `make session-test` / `make session-build` (or
`make test-all`) so sidecar changes are covered outside the Android-only
`make test` path.
```

Open `http://127.0.0.1:8080/rest/ext/party/health` — should return
`{"ok":true,"version":"1",...}`.

Prometheus: `GET http://127.0.0.1:8080/metrics` (ADR-0179). Scrape on the
compose network / private port only. Canaries:

- `rate(ftpmusic_session_gzip_responses_total{outcome="skipped_already_encoded"}[5m]) > 0` — encoding leak / double-gzip risk
- `rate(ftpmusic_session_party_cas_conflicts_total[5m])` / `sse_events_dropped_total` / `party_gc_expired_total`

Create a party (host Subsonic auth required):

```bash
curl -sS -X POST 'http://127.0.0.1:8080/rest/ext/party/sessions?u=USER&t=TOKEN&s=SALT&v=1.16.1&c=curl' \
  -H 'content-type: application/json' \
  -d '{"displayName":"Host"}'
```

Share the returned `spaUrl` (`/party/{joinCode}`).

### Docker Compose

```bash
# optional: MUSIC_DIR=/path/to/music
docker compose -f deploy/docker-compose.yml up --build
```

Publishes the gateway on host port **4533**. Point FTP Music’s server URL at
the gateway (not raw Navidrome). Step-by-step Compose, TLS, and FTP Music
setup: [WEB_JAM_NAVIDROME_INTEGRATION.md](../docs/WEB_JAM_NAVIDROME_INTEGRATION.md).

### Cast edge (operators)

FTP Music Cast is **LAN + HTTP only**. Nest Hub / Default Media Receiver
contentIds are cleartext `http://<lan-ipv4>/rest/stream…` (and cover/download).
Your TLS terminator must:

- Serve those paths on **:80 without 308→HTTPS** for LAN clients.
- Keep Cast HTTP **LAN-allowlisted** (not on the public tunnel/CDN path used
  for phone HTTPS).
- Leave gateway media headers alone (`CORP: cross-origin` on stream bodies).

Full checklist and smoke curls:
[WEB_JAM_NAVIDROME_INTEGRATION.md §3.4.1](../docs/WEB_JAM_NAVIDROME_INTEGRATION.md).

## FTP Music integration notes

1. Probe `GET {baseUrl}/rest/ext/party/health` on login/server save.
2. When present, create/join sessions via `/rest/ext/party/*`.
3. Register as playback-node and subscribe to SSE (`role=playbackNode`).
4. Apply queue/transport deltas to Dual / ExoPlayer / Cast; never let guests
   become Cast senders. Cast audio is host-only and expects LAN HTTP streams
   (§ Cast edge above).
5. During an active party, native queue edits should be blocked or forwarded
   through the party API (no Dual split-brain).

OpenAPI: [`api/openapi.yaml`](api/openapi.yaml).

## Layout

```text
cmd/gateway/           entrypoint
internal/proxy/        Subsonic pass-through
internal/auth/         ND credential validation + member tokens
internal/kv/           SQLite CAS store
internal/party/        session domain service
internal/sse/          SSE fanout
internal/metrics/      Prometheus registry + helpers
internal/httpserver/   HTTP routes (+ /metrics outside gzip)
web/party/             React/Vite SPA
api/openapi.yaml
deploy/                Dockerfile + compose
```

## Config (env)

See [`.env.example`](.env.example). Important knobs:

- `ND_BASE_URL` — upstream Navidrome
- `KV_PATH` — SQLite file for session SoT
- `STATIC_DIR` — built SPA (`web/party/dist`)
- `PUBLIC_BASE_URL` — absolute URLs in create/join responses (also default CORS origin)
- `CORS_ORIGINS` — optional comma-separated extra browser Origins for credentialed CORS
- `PARTY_IDLE_TTL` — end the party after this long without activity (default 30m). Playing resets it. Pause does not.
- `PARTY_MAX_DURATION` — hard stop from creation, including while music is playing (default 6h)
- `MAX_GUESTS` — guests across all live parties (default 24). The host does not count.
- `PARTY_MAX_GUESTS` — guests in one party (default 8). The host does not count.
