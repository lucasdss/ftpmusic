# POST 2.1.9 → 2.2.0 release review

**Baseline:** Play `2.1.9` / `2ed1f48` (versionCode 37, Room 71)  
**Cut:** Play `2.2.0` / versionCode **38** / Room **73**  
**Delta:** `940ee89`…`HEAD` (scrobble outbox, share, BT reassert, Web Jam/Party,
external playlist import, Cast Wi‑Fi visibility) + ship-blocker fixes

## Cross-model

| Pass | Role |
|------|------|
| Discover | Change units since `2ed1f48` + cast/import commits |
| Challenge | Disprove / downgrade each finding |
| Audit | Ship blockers fixed before AAB |

## Confirmed → fixed

1. **SM-P0 — Share management expiry parse** — Navidrome RFC3339 `Expires` now
   parsed (ms/sec + Instant / OffsetDateTime). Delete refresh under `loadMutex`.
2. **C1 — Party end wiped persisted queue** —
   `clearPartyPlayback` no longer calls `persistenceManager.clear()`. Host End
   reseeds Dual from Room (`restorePersistedQueue=true`).
3. **C2 — Continuous Play append onto replaced queue** —
   `resetSessionAutoplayFromMaster` / `applyPartyQueue` / `clearPartyPlayback`
   always bump `continuousPlayEpoch`.
4. **P1 — Import detail refresh wipe** — await `flushNowAndAwait` after import
   adds; local-ahead skip wipe in `refreshFromServer` /
   `refreshImportedPlaylistSilent` when local entry count &gt; server.
5. **P1 — Paste comma mis-routed as CSV** — `looksLikeCsv` requires header keys;
   `.csv` filename still forces CSV. Regression:
   `The Beatles - Hey Jude, Live`.
6. **H2 — REMOVE_TERMINAL under Party** — skip Dual remove while fence blocks
   native mutation; seek-next / pause instead.
7. **Hardening** — `MIGRATION_72_73` unit test; sync-worker delete clears
   `playlist_pending_entries`.

## Deferred P2+ (not blocking 2.2.0)

| ID | Topic | Disposition |
|----|-------|-------------|
| SC-F3 | Live ∥ worker scrobble double-submit | ADR accepts rare |
| SH-501 | createShare HTTP 501 toast | Defer P2 |
| EX-preQ | Save to Downloads API &lt;29 | Defer |
| IMP-count | `track_count` ignores pending | Defer P2 |
| IMP-order | Pending not interleaved by position | Spec UX limit |
| IMP-dupe | `matchedIds.distinct()` drops repeats | Defer |
| H1 | Party CAS-only transport / no optimistic local | Defer |
| M2–M4 | CAS single retry / heartbeat stale / SSE body!! | Defer |
| SPA-end | Host End in browser | Android End v1 |
| PARTY-seed | Partial seedTrackIds seat | Defer P2 |
| Cast flash | Optimistic wifiOrEthernet=true | Intentional until probe |

## Fatal

None remaining after C1/C2/import P1s.

## Gates

See [PLAY_RELEASE_2_2_0.md](PLAY_RELEASE_2_2_0.md).
