# Web Jam SPA — mobile-first wireframe notes

Status: Design-only (no production assets)  
Date: 2026-11-28  
Related: [`specs/web-jam-control-page-spec.md`](../specs/web-jam-control-page-spec.md),
ADR-0169, [`NAVIDROME_SESSION_SIDECAR.md`](NAVIDROME_SESSION_SIDECAR.md) §6.4

## Goal

One temporary page (`/party/{joinCode}`) that works as the **only** control
surface for host and guests: Now Playing + transport, Queue, Library search.

## Layout principles

- **Mobile-first:** single column; min tap target 48dp; bottom transport bar
  always visible when a session is live.
- **One job per tab:** Now / Queue / Search (3 destinations max).
- **No cards in hero:** now-playing is a full-bleed artwork plane + text, not a
  floating card stack.
- **Reserve space:** artwork 1:1 square up to ~40vh; title/artist two lines;
  progress stub (read-only from SSE position) does not reflow on tick.
- **Adaptive:** ≥768px width → optional two-pane (Now+Queue | Search) without
  changing information architecture.
- **Empty / offline:** explicit host-offline banner when playback-node lease
  stale; empty queue CTA → Search.

```text
┌─────────────────────────────┐  phone
│ Party · 4 listening    [×]  │  end visible to host only
│                             │
│     ┌─────────────────┐     │
│     │                 │     │
│     │   cover art     │     │
│     │                 │     │
│     └─────────────────┘     │
│  Track title                │
│  Artist                     │
│  ──●──────── 1:24 / 3:10    │  position from heartbeat
│                             │
│  [ ⏮ ]  [ ⏯ ]  [ ⏭ ]       │  transport
│                             │
│  Queue (12)          [Edit] │
│  1  Song A · Artist     ⋮   │
│  2  Song B · Artist     ⋮   │  ⋮ = remove / play now
│  …                          │
│                             │
│ [ Now ] [ Queue ] [ Search ]│  bottom nav
└─────────────────────────────┘
```

```text
Search tab
┌─────────────────────────────┐
│ 🔍  Search library…         │
│                             │
│ Songs                       │
│  Title · Artist    [+] [▷|] │  + = add, ▷| = play next
│  …                          │
│ Albums                      │
│  Name · Artist         ›    │  drill-in → track list
│                             │
│ [ Now ] [ Queue ] [ Search ]│
└─────────────────────────────┘
```

```text
Join gate (before memberToken)
┌─────────────────────────────┐
│  Join party                 │
│  Code ······ (from URL)     │
│  Display name               │
│  PIN (if required)          │
│  [ Join ]                   │
└─────────────────────────────┘
```

## Component map

| Region | Data source | Actions |
|--------|-------------|---------|
| Header | `members.length`, host flag | Host: End party |
| Artwork / title | `transport` + queue entry meta | — |
| Transport bar | permissions + host-online | play/pause/skip/previous |
| Queue list | `queue[]` via SSE | add (from search), play next, move, remove |
| Search | `GET …/library/search` | add / play next |
| Bottom nav | local UI state | switch tab |

## States

| State | UI |
|-------|-----|
| Joining | Join gate |
| Live + node online | Full controls per permissions |
| Live + node offline | Banner; queue edits allowed; transport disabled |
| Permission denied | Toast; control greyed |
| 409 conflict | Apply snapshot from error body; toast rare |
| Ended | Full-screen “Party ended”; no further API |

## Accessibility

- Transport buttons: `aria-label` Play/Pause/Next/Previous
- Queue rows: name includes title + artist; actions in disclosure
- Live region for track change (polite)
- Focus moves to Join primary button on gate; to Search field on Search tab
- Contrast: text on artwork uses scrim, not raw white-on-photo

## Desktop (≥768px) sketch

```text
┌──────────────────┬────────────────────────┐
│ Now + transport  │  Search                │
│ Queue list       │  results               │
└──────────────────┴────────────────────────┘
```

Same components; no new features.

## Non-goals for wireframe

- Visual brand tokens / final CSS
- Guest local audio player
- BLE / QR camera UI (host app shares the link; SPA may show copyable URL)
- ND web UI embedding
