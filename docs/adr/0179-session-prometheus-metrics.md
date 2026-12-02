# ADR-0179: Session gateway Prometheus `/metrics`

## Status

Accepted

## Context

Library sync failures from double-gzip Subsonic pass-through completed as HTTP 200 with a non-JSON body. Existing probes (`/healthz`, `/rest/ext/party/health`) only check process liveness and ND status &lt; 500, so they would not have alerted. Operators need server-side canaries before Android Share diagnostics.

## Decision

Expose Prometheus text at `GET /metrics` on ftpmusic-session:

- Mount **outside** `GzipJSON` (plain exposition for scrapers).
- Unauthenticated on the listen port; scrape privately (compose network / internal port). Do not publish `/metrics` on the public Traefik/Caddy vhost.
- Metric namespace `ftpmusic_session_*` covering gzip outcomes, ND proxy status/errors, HTTP RED, ND reachable, party lifecycle/mutations/CAS/library, and SSE subscribers/broadcast/drops.
- Low-cardinality labels only (no `sessionId` / `memberId`).

Primary canary for the double-gzip class:

`rate(ftpmusic_session_gzip_responses_total{outcome="skipped_already_encoded"}[5m]) > 0`

## Consequences

- Requires `github.com/prometheus/client_golang` and a gateway redeploy for production scrapes.
- Party gauges are lifecycle-updated with optional `COUNT(*)` reconcile in idle GC.
- Example party/SSE alerts: CAS conflict rate, SSE drop rate, idle GC storms.
