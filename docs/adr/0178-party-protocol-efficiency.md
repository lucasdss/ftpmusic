# ADR 0178 — Party protocol efficiency without gRPC

Date: 2026-12-01  
Status: Accepted  
Related: ADR-0169, docs/PARTY_PUSH_TRANSPORT_SSE_VS_WS.md,
specs/party-protocol-efficiency-spec.md

## Context

A wire review of Android ↔ gateway ↔ SPA ↔ Navidrome showed the largest
control-plane waste is embedding a full `SessionDocument` in every SSE `delta`
(and echoing it again on CAS HTTP). gRPC cannot serve browser EventSource or
replace Subsonic to Navidrome.

## Decision

1. Keep REST CAS + SSE JSON as the shared control plane.
2. Reject gRPC / binary push for the SPA path; leave Subsonic unchanged.
3. Bump SSE welcome `protocolVersion` to **2** and emit **compact deltas**
   (`revision` + `changes[]` only).
4. Gzip JSON REST when clients advertise `Accept-Encoding: gzip`.
5. Clients apply `changes` and resync via GET on revision gaps.

## Consequences

- SPA and Android must ship with the gateway (monorepo cutover).
- Mutators still receive full session JSON on HTTP 200/409.
- `queue_add` changes carry a required insert `index` so PRIORITY mid-inserts
  stay consistent for non-mutators (append-only apply was incorrect).
- Clients ignore SSE deltas with `revision <= local` (mutator HTTP echo).
- Future Android-only binary or WS push mirrors remain optional pass-2 work.
