# ADR 0173 — App-wide UI/UX consistency pass

Date: 2026-11-30
Status: Accepted (haptics bullet superseded by ADR-0184)
Related: ADR-0069, ADR-0141, ADR-0143, ADR-0114, ADR-0107,
specs/ui-ux-consistency-spec.md

## Context

Section audits (Home, Library, Albums, Artists, Playlists, Settings, Search,
Daily Mixes) plus a cross-cutting chrome review found: forked Play/Shuffle/⋮
rows, missing mini-player bottom insets, zero Material pull-to-refresh with
false “pull to sync” copy, tab re-tap stubs, and several P0 behavior bugs
(Home album Shuffle ≡ open, Album error early-return, etc.).

## Decision

1. **DetailActionRow** is the sole Play | Shuffle | More chrome. Playlist and
   Mix call it (Mix keeps sticky wrapper). Artist keeps `onShuffle = null` and
   label **Play All** (ADR-0141).
2. **Pull-to-refresh:** Material3 PTR on **Home** (soft = `onHomeResume`, not
   full resync / not mix regenerate) and **Mix detail** (`refreshMix`). Shares
   keeps its Refresh button. Library / Album / Artist / Playlist: no PTR;
   Sync stays in menus / Settings.
3. **Haptics:** player-only (Appearance “Player haptics” + reduce-motion). No
   list/nav haptics in this pass.
4. **Lexicon:** Play (entity) / Play All (Artist) / Download All (bulk) /
   Download Album (album sheet) / Refresh Mix / Sync ≠ Download / Import =
   first ingest.
5. **Artist collapsing chrome** stays distinct from Album overlay (ADR-0069).
6. **Mini bottom pad:** all primary Lazy lists use
   `LocalMiniPlayerBottomContentPadding` (ADR-0143).
7. **Touch floor:** More / chrome hits ≥ `minTouchTarget()` (48dp adaptive).

## Consequences

- Visual pad shifts on Playlist/Mix when adopting DetailActionRow.
- Home PTR must not regenerate Daily Mixes (icon Refresh still does).
- Tab re-tap Home/Search/Favorites become real behaviors.
- Compose tests asserting empty Home Manage gating / 40dp More need updates.
