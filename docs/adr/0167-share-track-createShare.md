# ADR 0167: Share track via createShare guest links

Date: 2026-11-28  
Status: Accepted  
Related: ADR-0076, `specs/share-track-guest-link-spec.md`

## Context

ADR-0076 ships queue share as local playlist + `public=true` + Navidrome web
hash URL. Guest anonymous links (`createShare`) were deferred. Users need a
single-track link anyone can stream without an account. Navidrome supports
`createShare` / `updateShare` with `expires`; it records `visitCount` but has
no max-visit or password API.

## Decision

1. Add `SubsonicApi.createShare` + `ShareRepository.createTrackShare`.
2. Always pass explicit `expires` from client presets (default 7 days).
3. Wire Share into track action sheets and Now Playing via shared
   `ShareTrackSheet` → `PlaybackViewModel.shareTrack` → system chooser.
4. On sharing-disabled / offline, toast and stop — do not fall back to public
   playlist (different recipient semantics).
5. Queue share remains the ADR-0076 public-playlist path.

## Consequences

- Requires server `EnableSharing` (and reachable `/share` behind proxies).
- No play-count expiry until the server adds it.
- Share list/delete UI remains a follow-up (`getShares` / `deleteShare`).
