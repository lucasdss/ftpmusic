# Spec: Party SPA mobile nav fluidity (Option 2)

Status: Active  
Date: 2026-12-01  
Related: [`web-jam-spa-mobile-remediation-spec.md`](web-jam-spa-mobile-remediation-spec.md),
[`web-jam-control-page-spec.md`](web-jam-control-page-spec.md),
[`party-spa-artist-album-suggest-spec.md`](party-spa-artist-album-suggest-spec.md),
ADR-0176

## Problem

Mobile party SPA chrome is a 3-tab remote that does not feel like a web music
player while browsing:

1. Sticky bar is transport-only (no cover/title/artist); Mode B hides it outside Now.
2. Leaving Search unmounts the pane and wipes query + artist/album stack.
3. System Back exits the party URL instead of unwinding Search drill-in.
4. Toast/shell padding assumes Mode A dual chrome even when transport is absent.

## Decision (locked)

Keep **Now / Queue / Search** tabs (no Now-as-sheet). Borrow industry
**mini-player identity**, **Search persistence**, and **History back within
Search** only.

## Contracts

### Tabs / desktop

| Viewport | Layout |
|----------|--------|
| &lt;768px | Tabs Now / Queue / Search; bottom nav; mini player above nav when joined |
| ≥768px | Two-pane Now+Queue \| Search; **no** bottom mini player or bottom nav |

Primary tab IA is unchanged.

### Mini player (mobile, joined)

Always render when `joined` and session is live (empty stub when nothing queued).

| Mode | Content | Controls |
|------|---------|----------|
| A (host speaker) | Cover (or letter), title, artist; optional thin **non-seekable** progress | Prev / Play-Pause / Next (same ACL as today’s sticky transport) |
| B (listen along) | Cover, title, artist; listen status (“Listening…”, “Start listening”, host offline, catching up) | **No** prev/next/play. Tap identity → `setTab('now')` for unlock/volume. Optional mute stays on Now pane |

Mini row height target ≈56–64px content (+ safe-area handled by nav). Must not
cause horizontal page scroll on ≤420px. Touch targets ≥48px.

### Search persistence

Search query, results, and artist/album view survive primary tab switches.
Implementation: keep Search pane mounted while joined (hide when inactive on
mobile) **or** lift state to `App` — either is acceptable if state survives.

Do not re-fire search solely because the tab became visible again.

### History back (Search only)

- `history.pushState` when entering artist or album detail from Search.
- `popstate` unwinds via the same back stack as ← Back
  (`album → artist|results → results`).
- Do **not** pushState for primary tab changes.
- `replaceState` (or no-op) when resetting to results from a new query.
- Ignore `popstate` when view is already `results` (avoid trapping join URL).

### Viewport / toast

Shell bottom padding and toast `bottom` derive from actual chrome stack:

```text
bottom-nav + mini-player + safe-area-inset-bottom
```

Mode B (no transport buttons) must not leave a Mode-A-sized dead band under
toasts.

### Desktop

Now pane remains the identity + Mode A transport surface. No bottom mini bar.

## Non-goals

- Now-as-sheet / removing Now tab (Option 1)
- Seek scrubber UI
- Drag-and-drop reorder
- Library / Home tab
- Host kick UI in SPA
- Brand redesign

## Acceptance

- [x] Mobile Mode A: Queue/Search show mini player with art + title + transport
- [x] Mobile Mode B: Queue/Search show mini player with art + title + status; no prev/next
- [x] Mode B mini tap focuses Now tab
- [x] Switch Now → Search → artist → Queue → Search restores artist view + query
- [x] Android/browser Back from album → artist → results; further Back leaves party
- [x] No horizontal overflow on ≤420px with mini + labeled queue actions
- [x] Toast clears Mode B dead-band (offset matches chrome)
- [x] Desktop ≥768 unchanged (no mini / bottom nav)
- [x] Unit tests for search history helpers + pane keep-alive / `paneVisible`
