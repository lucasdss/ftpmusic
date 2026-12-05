# Spec: Party create readability, QR keep-awake, Auto join-code

Status: Active  
Date: 2026-12-04  
Related: [`party-mode-picker-ui-spec.md`](party-mode-picker-ui-spec.md),
ADR-0174, Media Auto browse (existing)

## Problem

1. Start Party mode picker labels/art are hard to read on phone.
2. Invite QR can dim/lock while guests scan; QR display is modest.
3. Android Auto has no way to start Party or show how guests join.

## Contract (locked)

### Phone — mode picker

1. Keep **AlertDialog** + **side-by-side** select-then-Start (picker-ui-spec).
2. **Readability overlay** (large type + horizontal presence, not tall towers):
   - Mode labels ≥ **22.sp**, selected weight SemiBold, unselected Foreground with clear contrast.
   - Dialog width **~94%** of window (`DialogProperties(usePlatformDefaultWidth = false)`).
   - Art slot **5:4 landscape** via `aspectRatio` (width-driven; grows with dialog, not fixed height).
   - Selected hint ≥ **20.sp**.
3. Default HostSpeaker; Start disabled while `partyStarting`; history link retained.

### Phone — invite QR

1. While `PartyInviteContent` is composed (hub Invite or invite sheet),
   `LocalView.keepScreenOn = true`; cleared on dispose.
2. QR display **260.dp** (was 220); encode size stays **640** px.
3. No phone↔Auto QR bridge.

### Android Auto — Media MVP

1. Root browse includes a **Party** folder (not playable content).
2. **Idle:** two children start Listen along / Shared speaker (browse item
   click → `PartySessionController.startParty`).
3. **Active:** non-playable item shows join code (+ mode) as title/subtitle.
4. Car shows **join code text**, never a QR bitmap / artwork hack.
5. `AutoBrowseCatalog` stays content-only; party nodes + lifecycle live in
   callback / thin helper; `notifyChildrenChanged` when party active/joinCode changes.
6. Start failure: toast/notification on phone; Auto tree stays idle children.

## Non-goals

- Car App Library / PaneTemplate QR
- ModalBottomSheet confirm, stacked cards, 1024px encode
- Mid-session mode switch, SPA changes

## Edges

| Edge | Behavior |
|---|---|
| Already starting | Start disabled (phone); Auto idle start no-ops or returns busy |
| Already active | Phone reopens Invite; Auto shows join-code item |
| Auto connect mid-party | Party folder shows active join-code children |
| Small phone dialog | Scrollable text Column; wide dialog + 5:4 art |
| Invite dismiss | keepScreenOn cleared |
| Join code blank briefly | Active item subtitle “Starting…” until code present |

## Acceptance

- Host can read mode names and choose without squinting; Start still select-then-confirm.
- Invite QR stays lit and is ≥260.dp while sheet/hub Invite visible.
- On Auto DHU: open Party → start a mode → see join code on car; phone QR unchanged.
