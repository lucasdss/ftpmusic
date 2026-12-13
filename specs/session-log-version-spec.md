# Spec: Session gateway logs carry the build and the failure

Status: Active
Date: 2026-12-13
Related: ADR-0179 (Prometheus stays the aggregate signal),
[ftpmusic-session/cmd/gateway/main.go](../ftpmusic-session/cmd/gateway/main.go)

## Problem

`ftpmusic-session` stdout cannot say which build is running, or why a party
call failed.

Production check on moria, 2026-12-13: container `ftpmusic-session`
(`ftpmusic-session:local`) has been up since `2026-12-05T23:49:48Z`. The
json-file driver keeps 3×10m. The retained log is one line:

```json
{"time":"2026-12-05T23:49:48.80512529Z","level":"INFO","msg":"ftpmusic-session listening","addr":":8080","nd":"http://navidrome:4533","static":"/app/web/party/dist","protocols":"http/1.1,h2c"}
```

No `version`. No later line. Traefik access logs remain the request-status
record (ADR-0179 covers rates). This process log is for “which binary” and
“why this call failed”.

## What the code does today

| Site | Behavior |
| --- | --- |
| `cmd/gateway/main.go` | JSON slog on stdout. Startup, shutdown, and fatal open errors. No version. `Shutdown` error discarded. |
| `httpserver` create session | `Warn` with `err` only. |
| `httpserver` library | `Warn` with `err` only. |
| `library/pipeline.go` | `slog.Warn` on script stderr. `slog.SetDefault` is never called, so this is the text logger on stderr, not the JSON stdout handler. |
| `proxy` ErrorHandler | Metric only. Transport error dropped. |
| `party.RunGC` | Store and archive errors `continue` with no log. |
| Other `http.Error` paths (join, queue, transport, heartbeat, kick, stream, auth) | Status to the client. Nothing on stdout. |

`/healthz` and `/rest/ext/party/health` field `version: "1"` is the party API
generation. It stays. Build identity is a log attribute, not that field.

## Bug found while tracing errors

`proxy.DoJSON`, `DoCover`, and `DoStream` return `http.Client` errors as
`*url.Error`. `Error()` includes the full URL. Subsonic auth is on that query
(`u`, `p`, `t`, `s`). `CreateSession` wraps that error and the handler writes
`err.Error()` as the HTTP body and as the only existing warn line. An
unreachable Navidrome during create can put the password or token in the
response and in stdout.

Any new logging of those errors must strip the query first. Stripping at the
proxy return boundary also stops the HTTP body leak.

## Contracts

### Build version on every JSON line

- One string attribute `version` on the process logger, so startup, warnings,
  and library-script lines share it.
- Link stamp wins: `-X github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/buildinfo.Version=<value>`.
- If the stamp is empty or `dev`, use `vcs.revision` from `debug.ReadBuildInfo`
  (first 12 hex chars, plus `-dirty` when `vcs.modified=true`). That covers
  local `go build` from a git checkout.
- If neither is available, the value is `dev`. Docker builds copy no `.git`
  (`.dockerignore`), so an image that forgets the build-arg logs `dev` on
  purpose.
- Dockerfile `ARG VERSION=dev` passed into `-ldflags`. Compose build args read
  `FTPMUSIC_VERSION` from the environment, default `dev`.
- Do not add a runtime env var that overrides the stamp.

### Failure lines

Log when a call fails. Do not log successful requests. Traefik already records
status, and playback heartbeats would bury the signal.

Each failure line is JSON and includes `version` plus:

- `msg` stable (`http`, `upstream`, `gc`, or the existing library/script msg)
- `status` when the handler chose one
- matched route pattern (`r.Pattern`), not the raw path, so `/party/{joinCode}`
  does not record the join code
- party `session` when the matched pattern contains `/sessions/{id}`
- `req` when the client sent `X-Request-Id` as a short token (`[A-Za-z0-9_-]`, at most 64 characters). The Android app sends 16 hex characters and logs the same id
- `err` after URL-query stripping

Never log: query string, `Authorization`, `Cookie`, `memberToken`, PIN, join
code, request or response bodies, Subsonic `p` / `t` / `s`.

Levels: 5xx and GC store failures at Error; other failures at Warn; idle-GC
expiry count at Info (id list only when the count is small enough to already
be in memory — the ids `ListIdleExpired` returned).

### Upstream and GC

- Proxy transport `ErrorHandler` logs the stripped error, method, and path
  with query removed. Body stays `upstream unavailable`.
- `RunGC` logs list/archive failures and an Info line when it expires one or
  more sessions.

### Shipped notes

- A JSON 409 from a CAS conflict is logged and the session body is unchanged.
- `session` is added only when the matched pattern contains `/sessions/{id}`, so a history id is not labeled as a party session.
- Library JSON errors use msg `library`. Upload-script stderr stays msg `upload script` and joins this logger after `slog.SetDefault`.
- Idle GC logs from `expireIdle`: Error on list/archive failure, Info with the expired id list when the count is non-zero.

### Out of scope

- Access log of HTTP 2xx/3xx, including heartbeat, SSE ticks, stream, cover,
  health, metrics, SPA assets.
- Changing `/metrics` labels (no `session` label; ADR-0179).
- Changing party health JSON `version`.
- Android logcat / DiagnosticLog.
