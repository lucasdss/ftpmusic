# Spec: Party SPA search art, guest names, queue highlight, feedback

Status: Active  
Date: 2026-11-30  
Related: [`party-spa-queue-ux-and-skip-spec.md`](party-spa-queue-ux-and-skip-spec.md), ADR-0169

## Problem

1. Search rows show text only; `coverId` exists for songs/albums but is unused. Artists omit `coverId` in the sidecar redaction even though Navidrome `search3` returns `coverArt`.
2. Join requires typing a display name from scratch.
3. Queue marks the current entry with a weak `.active` tint — hard to spot.
4. Successful queue/search/transport actions are mostly silent (toasts only on errors).

## Goals

| ID | Goal |
|----|------|
| G1 | Search shows cover art for songs, albums, and artists. |
| G2 | Join prefills a random editable display name; PIN unchanged. |
| G3 | Queue clearly highlights the now-playing entry (thumb, chip, scroll). |
| G4 | Successful actions give brief UX feedback (toast and/or row microfeedback). |

## Non-goals

- New `getArtist` library endpoint / full artist album browser.
- Post-join display-name rename API.
- Queue redesign beyond now-playing affordances.

## Contracts

### C1 — Artist cover redaction

`parseSearch3` maps Subsonic artist `coverArt` → JSON `coverId`. Missing/empty cover → empty string; SPA letter-fallback.

### C2 — Join display name

Client generates `Adjective Noun`, persists suggestion per join code in `sessionStorage`, prefills the join form. User may edit. Empty submit falls back to the generated name (never blank). Cookie rejoin still skips the form.

### C3 — Queue now playing

Active row keyed by `transport.entryId`: accent highlight, cover thumb, “Now playing” / play-state chip, `aria-current="true"`, scroll-into-view on entry change.

### C4 — Action feedback

Successful Queue / Play next / Remove / Move show a short status toast. Search add buttons show brief “Queued” / “Next” microfeedback. Errors keep existing toast path. One toast at a time.

## Plan challenge (mitigations)

1. **Upstream artist cover missing** → letter fallback; do not break layout.
2. **Transport entry lag vs UI** → highlight from `transport.entryId`; chip reflects play/pause from `transport.state`.
3. **Toast + button label double noise** → short toast copy; button microfeedback is local 1s label change, not a second toast message.

## Acceptance

- [ ] Artists in search JSON include `coverId` when ND provides `coverArt`.
- [ ] Search songs/albums/artists render thumbs; empty only when all three empty.
- [ ] Join form shows random prefilled name; editable; PIN when required.
- [ ] Active queue row visibly distinct + scrolled into view.
- [ ] Queue/Play next/Remove/Move show success feedback.
