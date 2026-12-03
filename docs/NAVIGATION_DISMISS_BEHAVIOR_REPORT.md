# Navigation Dismiss Behavior Report

Caveman terse. ADR-0063 (updated 2026-12-03 polish pass).

## Verdict

Dual dismiss = market-correct. Consistency by surface class.
Post-polish: nested back, a11y labels, axis-lock, reduce-motion sheets,
Predictive Back flag, insets, Share M3 hygiene.

## Route → dismiss matrix

| Route / surface | Class | Dismiss |
|-----------------|-------|---------|
| Tabs | TAB | none |
| album/artist/playlist/genre/mix/settings/profile | PUSH_WITH_BACK | ← “Back” + system back |
| `nowplaying` | PLAYER_SWIPE_MINIMIZE | swipe-down **and** ↓ “Minimize” → same `onBack` |
| Queue sheet | SHEET | handle / ↓ / system Back; selection exits first |
| Lyrics overlay | SHEET | handle / ↓ / system Back (mutually exclusive w/ Queue) |
| Share / Cast / Party M3 | SHEET | M3 swipe/scrim/back; Share uses single M3 handle |
| Party history detail | nested SHEET | Back → list before sheet dismiss |

## Nested back order

1. Lyrics open → close lyrics (`PredictiveBackHandler` + progress translate)
2. Else queue selection → exit selection (`BackHandler`)
3. Else queue open → close queue (`PredictiveBackHandler` + fraction progress)
4. Else party history detail → list (`BackHandler`)
5. Else → Nav pop / M3 sheet dismiss / NP minimize

NP swipe disabled while Queue, Lyrics, or Share open.
Opening Lyrics closes Queue (and vice versa).
Predictive Back: activity flag on; custom progress on Lyrics/Queue only.

## Physics

- NP / Lyrics handle: 48dp vertical threshold
- Queue: fraction &lt; 0.5
- Axis-lock after touch slop (vertical vs horizontal art)

## Non-goals still locked

- No swipe-dismiss on Mix/album
- No gesture-vs-arrows user preference
- ↓ stays Minimize; ← stays Back
