# ADR 0188 — Artist Square Hero + About on Art

Date: 2026-12-05  
Status: Accepted  
Related: ADR-0069, ADR-0141, ADR-0173, ADR-0187  
Behavior: `docs/ARTIST_DETAIL_UI_BEHAVIOR_REPORT.md`,
`specs/collection-detail-hero-consistency-spec.md`

## Background and Forces

Collection detail (Mix / Album / Playlist) uses a square full-bleed hero with
title on art. Artist kept a short `adp(130)` banner plus inline MusicBrainz
rating and a 3-line bio teaser under the art. That fought collection-detail
consistency and stole vertical space from Albums/Songs on small screens.
ADR-0187 already collapses Artist chrome so only the TabRow pins; the remaining
gap was hero grammar + progressive disclosure for biography.

## Decision

1. **Square hero** — Artist art uses `aspectRatio(1f)`, Mix-style bottom-only
   scrim, name + album/track counts bottom-start, like/dislike top-end. Hero
   stays inside the ADR-0187 collapsing chrome.
2. **About on art** — When biography and/or public rating exist, an **About**
   control sits bottom-end on the hero (≥48dp hit). It opens a sheet with
   optional ★ rating, full bio, and source line. No inline teaser.
3. **Unchanged** — Floating back; TabRow-only pin; Play All / Desired / Similar
   in collapsing chrome; Play All label (ADR-0141).

## Consequences

- First paint is taller (square); after collapse, chrome is thinner without
  rating/teaser rows — better browse viewport.
- Collection-detail hero contract includes Artist.
- Rating-only artists still get About (sheet shows rating without bio body).

## Verification

- `ArtistBioUi.shouldShowAbout` unit tests.
- Manual: square hero; About when bio/rating; sheet content; no About when
  neither; collapse still leaves TabRow only.
