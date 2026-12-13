# ADR-0191: Stamp the build on session logs and log failures only

Date: 2026-12-13
Status: Accepted
Related: [ADR-0179](0179-session-prometheus-metrics.md),
[specs/session-log-version-spec.md](../../specs/session-log-version-spec.md)

## Background and Forces

`ftpmusic-session` stdout on moria, retained since the 2026-12-05 start, was one
listen line and no build identity. Traefik already records request status.
Prometheus (ADR-0179) already records rates, and its labels must stay
low-cardinality. Subsonic credentials travel on the upstream URL query, and
`http.Client` errors include that URL.

## Decision

1. Every process JSON log line carries `version`. The link stamp
   `-X .../internal/buildinfo.Version` wins. Otherwise the VCS revision from
   the local build. Otherwise `dev`. Docker images exclude `.git`, so a build
   that omits `VERSION` logs `dev`. Party health JSON `version` stays `"1"`.
2. Log failed calls (Warn below 500, Error at 500 and above) with method,
   route pattern, status, party session id, client `X-Request-Id` (`req`)
   when it is a short token, and the error. Do not log successful requests,
   query strings, cookies, PINs, join codes, or bodies. The Android app
   generates that id per call and writes it on the matching failure line.
3. Strip userinfo and the raw query from `*url.Error` before it is returned
   or logged.

## Consequences

- Operators can tell which binary emitted a line, and why a party call failed,
  without a second access log.
- An unreachable Navidrome no longer copies `p`, `t`, or `s` into the
  create-session response body.
- A forgotten image stamp is visible (`version` is `dev`) instead of looking
  like an unknown revision.
- Heartbeat and stream success lines stay out of stdout. Traefik remains the
  status record for those.

## Verification

`go test` in `ftpmusic-session` for `internal/buildinfo`, `internal/proxy`,
`internal/httpserver`, and `internal/party`. Redaction tests refuse a query
secret in both the error string and the proxy error log.
