# Spec: Party roster, suggestion retention, and host history

Status: Active  
Date: 2026-12-03  
Related: ADR-0181, ADR-0174, ADR-0169,
[`party-roster-and-history-plan.md`](party-roster-and-history-plan.md)

## Problem

Live parties expose members on the session document and SSE deltas, but the
SPA only shows a count and the Android host ignores member events. Mode B
suggestions are process-RAM only, drop after resolve, and cannot resync after
reconnect. Ended parties are hard-deleted, so hosts cannot review who joined,
what played, or what was suggested.

## Contract (locked)

### Live participants

1. SPA shows a **People** roster from `session.members` (displayName, role).
2. Android host shows the same roster for the active party (SSE + welcome).
3. Queue attribution prefers member displayName over truncated memberId.
4. Guest leave / presence heartbeats remain out of scope.

### Live suggestions (Mode B)

1. Suggestions are **SQLite write-through** (not process-RAM only).
2. Resolve updates status/action/resolvedAt; rows are **not** deleted.
3. One pending per member: a new suggest marks the prior pending as
   `superseded`.
4. `GET …/sessions/{id}/suggestions` (memberToken) returns pending + resolved
   (+ superseded) for resync after SSE welcome/reconnect.
5. Android inbox: **Pending** (actions) + **Earlier** (resolved, read-only).
6. Pending TTL for actionable resolve remains 10 minutes; expired pending is
   not resolvable but remains listed as history when still in the live DB.

### Played tracks

1. Append a played row when transport CAS changes `trackId`/`entryId`.
2. Close prior row `ended_at` on the next change.
3. Do **not** append from projection heartbeats.

### Host-only history archive

1. On host End or idle GC: archive header + members + played + suggestions
   keyed by `hostUser`, then delete live session rows.
2. Retention: last **50** archives per `host_user` (prune oldest on insert).
3. `GET /rest/ext/party/history` and `GET /rest/ext/party/history/{id}` require
   Navidrome Subsonic creds; only archives where `host_user` matches the
   authenticated username (case-fold consistent with create) are visible.
4. SPA has **no** past-party history UI.

## Non-goals

- Guest leave API / online presence
- SPA history browsing
- WebSocket push
- Navidrome playlist export (`playlistId`)
