# Navigation Dismiss Behavior Report

Caveman terse. ADR-0063 (updated 2026-12-03).

## Verdict

Dual dismiss = market-correct (Spotify / Apple Music / YT Music).
Not one-size-fits-all. Surface type picks affordance.
Consistency = same class → same chrome + gesture + system-back semantics.

## Route → dismiss matrix

| Route / surface | Class | Dismiss |
|-----------------|-------|---------|
| `home` / `search` / `library` / `favorites` | TAB | none |
| `album/` `artist/` `playlist/` `genre/` `mix/` | PUSH_WITH_BACK | `DetailBackButton` → `popBackStack` |
| `profile` / `customMixes` | PUSH_WITH_BACK | `DetailBackButton` → `popBackStack` |
| `settings` | PUSH_WITH_BACK | `DetailBackButton` + system Back → `popBackStack`; **no** AppHeader |
| `nowplaying` | PLAYER_SWIPE_MINIMIZE | swipe-down **and** ↓ chevron → same `onBack` → minimize |
| Mini PlayerBar | expand half | tap → `navigate("nowplaying")` |
| Queue sheet (in player) | SHEET | handle swipe / tap / system Back → close sheet only |
| Lyrics overlay | SHEET | handle swipe / ↓ / Close / system Back → close overlay |
| ModalBottomSheet actions | SHEET | M3 swipe / scrim |
| splash / connect / syncing / rebuildmix | OTHER | auto-nav / complete |

## Nested back order (player)

1. Lyrics open → Back closes lyrics
2. Else Queue open → Back closes queue (animated)
3. Else → Nav pops `nowplaying` (minimize)

NP swipe-down disabled while Queue or Lyrics open.

## Market note

- Content stack: top back chrome. Match. **No** swipe-dismiss on Mix/album.
- Full player: demote overlay via swipe-down + ↓. Match.
- Unifying Mix into swipe-down → anti-pattern vs peers + fights PTR/scroll.
- User pref “gestures vs arrows” → **rejected** (test matrix / muscle memory). Always both for player/sheets.

## Edge cases

- Queue / lyrics open → player vertical dismiss disabled.
- Settings: gear from any tab → stack push; Back returns prior route.
- Profile from Settings → Back → Settings (not tab).
- System Back ≡ DetailBackButton on stack routes.
- Expand asymmetric: mini = tap only; collapse = swipe + ↓ (peer apps same).
- Shared helpers: `shouldDismissVerticalDrag`, `shouldCloseSheetFraction`, `PlayerDragDismissBox`.

## Consistency fix (history)

- Settings was AppHeader + no chevron → Profile pattern (DetailBackButton).
- 2026-12: nested BackHandlers for Queue/Lyrics; Lyrics SHEET parity (handle + ↓);
  shared dismiss contract; ADR rejects gesture-vs-chrome preference.
