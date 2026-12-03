# ADR 0181: Party history archive with Navidrome host auth

Date: 2026-12-03  
Status: Accepted  
Related: ADR-0169, ADR-0174,
[`specs/party-roster-and-history-spec.md`](../../specs/party-roster-and-history-spec.md)

## Context

Ended Web Jam sessions were hard-deleted from the sidecar KV, so hosts could
not review participants, played tracks, or Mode B suggestions. Live
suggestions lived only in process memory. Product needs host-only history in
the Android app, gated by the same Navidrome identity that creates parties.

## Decision

1. Persist live suggestions and played-track rows in SQLite write-through.
2. On End/GC, archive a frozen snapshot keyed by `hostUser`, then delete live
   session state as today.
3. Expose `GET /rest/ext/party/history` and `GET /rest/ext/party/history/{id}`
   authenticated with Subsonic `u`/`t`/`s` (or `p`). After ND validation, return
   only archives where `host_user` equals the authenticated username using the
   same string returned by create-session validation (case-fold compare for
   safety).
4. Keep last 50 archives per `host_user`.
5. Live `GET …/sessions/{id}/suggestions` uses memberToken (any member) for
   inbox resync; past history remains host-only and is not shown in the SPA.

## Consequences

- Sidecar DB grows with archives; pruning per host bounds size.
- Android history UI depends on Subsonic creds already used for party create.
- Wrong-user or guest tokens never see another host’s archives (403/empty).
- Suggestion status gains `superseded` for replaced pending rows.
