# Post-2.3.0 release review — behavior report

**Baseline:** `v2.3.0` (versionCode 39) → `main` ahead of tag  
**Method:** 9 change-cluster reviews + per-finding challenge + cross-cutting second challenge  
**Ship target:** 2.3.1 / versionCode 40

## Confirmed findings (fixed in this cut)

| ID | Sev | Defect | Fix | Regression test |
|----|-----|--------|-----|-----------------|
| P0-A | ship-blocker | PRIORITY multi-add `insertAt(same idx)` reverses album / sequential play-next order | PRIORITY insert at PRIORITY-block tail after transport (FIFO) | `TestApplyQueuePrioritySequentialPreservesOrder`, `TestResolveAlbumPlayNextPreservesOrder`, `TestResolveAlbumPlayNowOrderAndPlayEntry` |
| P0-B | ship-blocker | Compact SSE `queue_add` always appends → non-mutators permanently diverge | `queue_add` carries required `index`; SPA/Android splice at index | `applyChanges` mid-index + missing-index; `PartyJsonTest` mid-index + missing-index |
| P1-E | high | Host-immediate CAS applied transport only → Dual queue starve after Mode B resolve | `applyHostCasSession` runs queue apply when `queueChanged` before publishing `lastSession` | `hostImmediate_queueGrowthRequiresQueueApply` |
| P1-J | medium | Start CTA contrast ~1.9:1 (`StatusOk` + `Foreground`) | `contentColor = Color.White` | visual / a11y smoke |
| P2-C | medium | Mode B mini reused `.listen-along` card CSS | `.mini-player--listen-along` full-bleed chrome | class + CSS contract |
| P2-D | medium | Search History orphaned Back after query reset | `flattenSearchDepth` + depth tracking | `searchHistory.test.ts` flatten |
| P2-F | medium | Mutator SSE echo always gap-GET | `revision <= local` ignore on SPA + Android | `applyCompactDeltaSameRevisionReturnsNull` + store guard |
| P2-I | low | Deprecated `h2c.NewHandler` on Go 1.27 | stdlib `Protocols.SetUnencryptedHTTP2` | gateway build |

## Rejected / deferred (not fixed here)

- Picker `rememberSaveable` default-on-reopen (UX nit)
- CORS `Vary: Origin` always-on as ship blocker (optional hygiene later)
- SPA full Mode A teal accent restyle
- Cast Move unit coverage / multi-move LCS decompose
- gRPC / gzip SSE / binary push

## Cluster inventory

| Cluster | Commits | Outcome |
|---------|---------|---------|
| CAS unique clientTag | 349e9fa | Sound; coverage residuals only |
| Gapless entryId reorder | b92d5cc | Core OK; host-immediate queue fixed as P1-E |
| Mode picker UI | 881b67f+d00ef01 | Contrast fixed; spec drift deferred |
| Mode top-bar chrome | e22b2ef | Mapping OK |
| Artist/album suggest | ee57b96 | P0-A fixed |
| SPA mini / Search | 0eeadef | P2-C/D fixed |
| Go hardening | 208a3c4 | Primary holes closed; Vary deferred |
| Compact SSE + gzip | 176b0b0 | P0-B + P2-F fixed |
| h2c Traefik | a77a6e9 | P2-I stdlib Protocols |
