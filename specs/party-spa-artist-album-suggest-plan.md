# Plan: Party SPA artist albums + album suggest

Status: Active  
Date: 2026-12-01  
Spec: [`party-spa-artist-album-suggest-spec.md`](party-spa-artist-album-suggest-spec.md)

## Steps

1. Sidecar: getArtist + rate-limit split (cover/stream off search bucket).
2. Sidecar: album Create/ResolveSuggestion multi-track.
3. SPA: artist/album navigation + Suggest/Queue album.
4. Android: parse/display album suggestion kind.
5. Tests + rebuild/deploy `ftpmusic-session`.
