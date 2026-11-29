# POST 2.1.9 → next cut release review

**Baseline:** Play `2.1.9` / `2ed1f48` (versionCode 37)  
**Delta:** `940ee89`…`c58e30b` (scrobble outbox, share create/manage/export, BT
A2DP reassert, Web Jam sidecar + SPA + Android Party host)  
**Method:** one verify subagent per change → one challenge pass per review

## Cross-model

| Pass | Role |
|------|------|
| Discover | Eight change units since `2ed1f48` |
| Challenge | Disprove / downgrade each finding |
| Audit | SM-P0 fix + delete refresh after patch |

## Confirmed → fixed

1. **SM-P0 — Share management expiry parse** — `parseExpiresMs` accepted only
   numeric epoch; Navidrome `Share.Expires` is RFC3339 → Settings shares showed
   “No expiry”. Now mirrors `MetadataSyncWorker.parsePlayDateMs` (ms/sec +
   Instant / OffsetDateTime). Tests cover `"2016-03-02T20:30:00Z"` list fixture.
2. **SM race — delete vs refresh** — post-delete `listShares` under `loadMutex`
   (spec §4 refresh); optimistic filter only if refresh fails.

## SHIP after challenge (no code required for cut)

| Area | Notes |
|------|-------|
| Scrobble listen sync | Soft-stop seed / double-submit / status helper rejected or P2 |
| Share createShare | HTTP 501→Failed toast when sharing off → **P2** follow-up |
| Share file export | API 26–28 Downloads accepted ADR limit; MediaStore Q+ |
| BT A2DP reassert | Path B unchanged; debounce poison niche P3 |
| Web Jam Go | Idle GC / Kick SSE / ExpiresAt → P2 ops; projection non-CAS by design |
| Web Jam SPA | Stuck `nodeOnline` P2; host End is Android-primary |
| Android Party host | Commit-before-Dual / partial seed → deferred niche |

## Rejected / deferred

| ID | Topic | Disposition |
|----|-------|-------------|
| SC-F2 | `checkResponseStatus` malformed-ok | **Rejected** — project helper |
| SC-F3 | Live ∥ worker double-submit | **Rejected** — ADR accepts rare |
| SH-501 | createShare HTTP 501 toast | **Defer** P2 |
| EX-preQ | Save to Downloads API &lt;29 | **Defer** — optional label |
| BT-cold | `a2dpOut` gate on reassert | **Rejected** — would undo resume-OFF |
| JAM-proj | Heartbeat “clobbers” CAS | **Rejected** — non-CAS by ADR |
| SPA-end | Host End in browser | **Defer** — Android End v1 |
| PARTY-seed | Partial seedTrackIds seat | **Defer** P2 |

## Fatal

None remaining after SM-P0.

## Gates

```bash
cd compose && ./gradlew :app:assembleDebug
cd compose && ./gradlew :app:testDebugUnitTest \
  --tests 'com.lucasdss.ftpmusic.app.data.repository.ShareRepositoryTest' \
  --tests 'com.lucasdss.ftpmusic.app.ui.settings.SharesViewModelTest'
```
