# Party queue reorder hiccup — behavior report

Date: 2026-12-01  
Related: [`specs/party-transport-mobile-and-reorder-spec.md`](../specs/party-transport-mobile-and-reorder-spec.md) C7

## Verdict

Party Mode queue reorder could still hit `applyPartyQueueFull` → Exo
`setMediaItems` (~1s audible stop/continue). Root causes:

1. Diff used Dual `mediaId` (= trackId); `PartyQueueDiff.singleMove` rejects
   duplicate IDs — common when the same song appears twice.
2. Move path rebuilt Dual (`setContextWithSource`) before `moveMediaItem`,
   restamping Cast int ids.
3. `shouldSkipQueueRebuild` compared trackIds only — duplicate-song entry
   reorders could skip apply entirely.

## Evidence

- Device ring (2.3.0): `applyPartyQueueFull size=52` with **no**
  `applyPartyQueueMove` in the capture (hiccup-class path). Same-size Full is
  not unique proof of a drag gesture; Full also covers seed/desync/remove.
- Live gateway smoke (`scripts/party_reorder_integration.py`): create session
  with duplicate trackId seed → CAS `move` bumps revision and reorders
  entryIds (control-plane OK).

## Fix

- Skip policy: never skip when prev/session entryId sequences differ.
- `applyPartyQueue`: prefer entryId `singleMove`; preserve Dual int ids;
  Exo `moveMediaItem` / Cast Move with **pre-move** int id.
- Full path logs `reason=seed|remove|dupes|multi|dual_desync|priority_leak|idsMismatch`.
- Unit matrix: duplicate trackIds, int-id preservation, dual_desync → Full,
  skip-policy entry reorder.

## Residual

- Single remove / multi-move still Full.
- Incremental insert may still restamp Dual (Exo add is gapless; Cast identity
  follow-up).
- Host NP reorder remains SSE-applied (no optimistic local move).
