# Party host CAS clientTag idempotency — behavior report

Date: 2026-12-01  
App: ftpmusic 2.3.0 (39) / Pixel 8 Pro  
Related: [`specs/party-transport-mobile-and-reorder-spec.md`](../specs/party-transport-mobile-and-reorder-spec.md) C6b/C6c

## Verdict

Host Now Playing play/pause/skip/previous appeared dead after starting Listen
Along (and Party Mode A) because Android sent a **fixed** `clientTag=android-host`
on every transport/queue CAS. The session sidecar treats a reused tag as
idempotent success: HTTP Ok, **no document mutate**, **no revision bump**, no SSE
delta. Host-immediate apply (C6b) then saw an unchanged session and skipped
Exo pause/skip. SPA controls kept working because the web client uses a new UUID
per op.

## Device diagnostics (sanitized)

Capture `2026-12-01T16:38` ring, party window `13:46`–`13:58`:

- Many `control op=pause|skip via=np` with `sessionPlaying=true playerPlaying=true`
- Matching `cas enqueue` → `cas ok op-attempt=1 rev=4` stuck for a long stretch
- SPA-originated `setPartyVolume` / `applyPartyQueue*` continued to apply
- Later `autoAdvance cas playEntry` logged `cas ok … rev=12` (current snapshot
  after SPA advanced revision), not proof the host mutate applied
- `clearPartyPlayback restore=true` = normal end-party restore, not the cause

## Session store check

Live party KV was empty after the session ended (tags/sessions cleared on
teardown). Hypothesis rests on device ring + code path:
[`PartyHostCommander`](../compose/app/src/main/java/com/lucasdss/ftpmusic/app/party/PartyHostCommander.kt)
hard-coded `clientTag = "android-host"`; sidecar
`Mutate` returns current doc when the tag is already stored.

## Fix

- Per user-action UUID `clientTag` for transport and queue ops; reuse across 409
  retries of the same action.
- Defense log `cas noop-tag op=… rev=…` when Ok returns unchanged revision +
  transport (idempotent tag hit) and skip pretending local apply succeeded.
- Spec contract **C6c**; unit coverage for distinct tags, retry tag reuse, and
  noop detector.

## Non-issues in the same capture

- BT autoplay `enabled=false mode=SELECTED` (intentional skip)
- Reachability blip later in the afternoon
- Daily-mix sticky log noise
