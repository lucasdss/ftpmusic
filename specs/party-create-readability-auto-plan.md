# Plan: Party create readability, QR keep-awake, Auto join-code

Status: Active  
Date: 2026-12-04  
Spec: [`party-create-readability-auto-spec.md`](party-create-readability-auto-spec.md)

## Approach

1. **Picker:** bump label/hint/art to readability overlay in
   `PartyModeConfirmDialog` (keep AlertDialog + Row).
2. **QR:** `DisposableEffect` keepScreenOn in `PartyInviteContent`;
   `size(260.dp)`; encode 640 unchanged.
3. **Auto:** `AutoBrowseIds.PARTY*` + `AutoPartyBrowse` helper building
   MediaItems from party state; `MediaSessionCallback` serves children and
   starts party via `PartySessionController`; observe state →
   `notifyChildrenChanged(PARTY)`.
4. **Tests:** selection constants if added; QR width assert; AutoPartyBrowse
   idle/active item shapes.

## Files

- `specs/party-create-readability-auto-{spec,plan}.md`
- `compose/.../ui/player/PartyModeConfirmDialog.kt`
- `compose/.../ui/player/PartyInviteSheet.kt`
- `compose/.../playback/AutoBrowseIds.kt`
- `compose/.../playback/AutoPartyBrowse.kt` (new)
- `compose/.../playback/MediaSessionCallback.kt`
- `compose/.../playback/MediaService.kt` / DI if session notify wiring needed
- tests under `compose/app/src/test/...`

## Mitigations

| Risk | Mitigation |
|---|---|
| Catalog contamination | Party nodes outside AutoBrowseCatalog |
| Auto start on wrong thread | launch IO → startParty; then notify |
| Double start | gate on controller.state.starting/active |
