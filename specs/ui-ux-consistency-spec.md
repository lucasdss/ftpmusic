# UI/UX consistency — spec

Status: Accepted (ADR-0173)
Date: 2026-11-30

## Goals

Unify Play/Shuffle/More chrome, mini-player list insets, refresh affordances,
lexicon, and fix confirmed P0 behavior/a11y bugs without breaking Artist Play
All (ADR-0141), Mix sticky actions, or Daily Mix regenerate semantics.

## Contracts

### Action row

- Shared `DetailActionRow` for Album, Artist, Playlist, Mix.
- Artist: `playLabel = "Play All"`, `onShuffle = null`.
- Mix: sticky wrapper around shared row; empty state keeps Refresh CTA.
- More hit ≥ `minTouchTarget()`.

### Pull-to-refresh

| Surface | Gesture | Action |
|---------|---------|--------|
| Home | Material PTR | Soft refresh (`onHomeResume`) — not full resync, not mix regenerate |
| Mix detail | Material PTR | `refreshMix` |
| Shares | Button | existing Refresh |
| Elsewhere | none | Sync/menus/Settings |

Home Daily Mixes trailing Refresh icon remains **regenerate all mixes**.

### Haptics

Player scrub and transport only (play, pause, skip, committed album-art swipe). Gate: Appearance. System Touch feedback stays the platform mute. No list/nav. Reduce-motion does not silence haptics (ADR-0184).

### Lexicon

| Term | Meaning |
|------|---------|
| Play | Play entity in order |
| Play All | Artist catalog (Settings order) |
| Download All / Download Album | Offline save |
| Sync from Server | Pull playlist structure (not Download) |
| Import from Server | First-time playlist ingest |
| Refresh Mix | Regenerate mix tracklist |

### Mini bottom pad

Primary + detail Lazy lists above mini player use
`LocalMiniPlayerBottomContentPadding`.

### Tab re-tap

- Home → scroll to top (+ soft refresh optional)
- Search → clear query + scroll top
- Favorites → soft refresh

## Non-goals

- Merging Artist collapse chrome with Album overlay
- Library grid PTR
- List/nav haptics
- Renaming Artist “Play All”
