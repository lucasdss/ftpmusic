# Plan: Party roster, suggestion retention, and host history

Status: Active  
Date: 2026-12-03  
Related: [`party-roster-and-history-spec.md`](party-roster-and-history-spec.md), ADR-0181

## Approach

1. **Backend schema** — `suggestions`, `played_tracks`, `party_history` (+ child
   snapshot tables) in `ftpmusic-session` SQLite.
2. **Live capture** — DB-backed suggestions; played append on transport track
   change; archive-before-delete on End/GC.
3. **APIs** — `GET …/suggestions`; Subsonic-auth `GET /history` + detail.
4. **SPA** — People roster + queuedBy display names.
5. **Android** — members sheet; pending+resolved inbox + GET resync; history
   list/detail with Subsonic auth.

## Plan Challenge

1. **Played-track duplication** if heartbeats also log — mitigate by logging
   only on transport CAS `trackId`/`entryId` changes.
2. **History auth mismatch** if ND username casing differs — store/compare with
   same normalization used at `CreateSession`.
3. **Suggestion inbox confusion** if resolved items mix with pending — UI
   sections + wire `status`; superseded excluded from Pending.
4. **Reconnect gap** before GET suggestions — always resync GET after SSE
   connect / welcome.

## Test plan

- Go: persist/resolve/list suggestions; archive-on-end; history forbidden for
  wrong Subsonic user; played append on transport change only.
- SPA: roster from welcome/delta; queuedBy names.
- Android: member deltas; pending vs resolved mirror; history JSON parse.
- `go test ./…` under `ftpmusic-session`; `./gradlew :app:assembleDebug` +
  party unit tests.
