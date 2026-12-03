# Post-2.3.1 release review — behavior report

**Baseline:** Play **2.3.1** (versionCode 40) + `main` ahead of ship commit `b7948b0`  
**Prior tagged cut:** `v2.3.0` (39) — 2.3.1 pack shipped to Play; this review covers residuals and post-40 commits  
**Method:** Change-cluster review + per-finding challenge + cross-cutting second challenge  
**Ship target:** **2.3.2 / versionCode 41** (Closed Testing)

## Confirmed findings (fixed in 2.3.2)

| ID | Sev | Defect | Double-check | Fix | Regression test |
|----|-----|--------|--------------|-----|-----------------|
| P0-1 | ship-blocker | Host party creds + fence RAM-only; process death orphans remote session and drops native node | Kill-while-host → Dual fence off, guests still on live session until idle GC; Dual may restore stale Web Jam CONTEXT | Persist `{sessionId,memberToken,deviceId}` in SecureStorage; stable deviceId; cold-start rebind or orphan-clear; end party on server-cred change | `PartyCredentialStoreTest`, `PartySessionController` restore/orphan paths |
| P0-2 | high | `applyHostCasSession` unlocked vs SSE `applyMutex` → interleaved Dual/player | Permanent desync unlikely (idempotent transport + rev policy); residual Cast JumpTo blip | Shared `applyMutex` off-Main; Main only for Dual/player; latest-wins after wait | Concurrent same-rev + stale-after-newer unit tests |
| P1-3 | high | Heartbeat soft-fails empty body; Go 409 fails-closed without lease | Node silently loses lease; SPA progress / keepalive degrade | Log non-success; **409 → re-register** with stable deviceId; never tear down party from HB | Heartbeat 409 → re-register unit path |
| P1-4 | medium | Android omits wire `queuedBy` on queue entries (SPA labels; Android host Dual cannot) | Contract drift only on Android parse; SPA already correct | Parse/store `queuedBy` on `PartyQueueEntry` | `PartyJsonTest` queuedBy assert |
| P1-5 | ops | Compliance matrix still framed as 2.1.8/35; 2.3.2 needs Closed Testing pack + sidecar pin | No product policy change (still no READ_MEDIA_*); Console ops stale | PLAY_RELEASE_2_3_2 + matrix header 2.3.2/41 | Docs review |

## Rejected / deferred (not fixed in 2.3.2)

- ADR-0180 on-device library / `READ_MEDIA_AUDIO` (planning only; out of product cut)
- Cast Move / multi-move LCS unit coverage
- CORS `Vary: Origin` always-on
- ProtocolVersion health gate (document image pin with AAB only this cut)
- Android host Dual-queue `queuedBy` chrome (SPA attribution sufficient)
- Ending party on every MediaService `onDestroy` (would kill session on transient recycle; rebind on next `onCreate` instead)

## Cluster inventory (since v2.3.0 → HEAD)

| Cluster | Outcome |
|---------|---------|
| 2.3.1 PRIORITY FIFO + compact `queue_add` index + host Dual queue apply | Shipped on Play 40; still sound |
| Mode picker / chrome / SPA mini / Search History | Shipped; residuals deferred above |
| Session gzip / h2c / Prometheus / reachability | Sound; deploy with matching sidecar |
| BT resume crumbs | Sound; orthogonal to party |
| Party roster / suggestions / host history | Sidecar + mirror; no Room bump |
| ADR-0180 local audio docs | Deferred product work |

## Plan challenge (2.3.2 fixes)

| # | Failure mode | Mitigation |
|---|--------------|------------|
| 1 | Persist without rebind → zombie Dual fence off while remote live | Cold-start rebind or orphan-clear before UI assumes host |
| 2 | Rebind with new deviceId → lease fight | Stable `KEY_PARTY_DEVICE_ID` |
| 3 | End party on every service destroy → session dies on recycle | Persist + rebind; end only on explicit end / cred wipe / failed rebind |
| 4 | applyMutex blocks Main → ANR / dead NP | Lock on IO; hop Main only for Dual/player |
| 5 | Stale host pause after wait overwrites newer skip | Latest-wins revision check after acquiring mutex |
| 6 | Heartbeat tear-down on transient 5xx | Re-register only on 409; log others and retry |
