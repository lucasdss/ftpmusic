# ADR 0176 — Party SPA mini-player chrome (keep 3-tab IA)

Date: 2026-12-01  
Status: Accepted  
Related: ADR-0169, ADR-0174, specs/party-spa-mobile-nav-fluidity-spec.md

## Context

Industry web/mobile music players use discovery tabs + a persistent mini player
+ Now as an overlay. The party SPA already locked Now / Queue / Search as
primary tabs (remediation + wireframe). Guests still need track identity while
browsing Queue/Search, durable Search drill-in, and Mode B chrome without
host transport controls.

## Decision

1. **Keep** Now / Queue / Search tabs (no Now-as-sheet migration).
2. On mobile when joined, always show a **mini player** above the bottom nav:
   cover + title/artist; Mode A adds prev/play/next; Mode B shows listen status
   only and tap focuses Now.
3. Persist Search state across tab switches (keep pane mounted / hide).
4. Integrate **History API only for Search artist/album depth**, not for tabs.
5. Progress on the mini player remains **display-only** (no seek scrubber).

## Consequences

- Mode A mobile transport moves from a controls-only sticky strip into the mini
  player (Now pane still has no mobile TransportBar; desktop unchanged).
- Mode B guests always see what’s playing while queuing suggestions.
- Browser Back unwinds Search detail before leaving the party URL.
