# Spec: Party SPA artist albums + album suggest

Status: Active  
Date: 2026-12-01  
Related: ADR-0174, [`party-listen-along-spec.md`](party-listen-along-spec.md),
[`party-spa-search-art-feedback-spec.md`](party-spa-search-art-feedback-spec.md)

## Problem

1. Search artist rows only re-query by name — guests expect artist → albums.
2. Mode B can suggest tracks only; guests expect to suggest a whole album.
3. Cover/stream share `SEARCH_RATE_PER_MIN` with search, causing SPA 429s.

## Contract (locked)

1. **`GET …/library/artist/{artistId}`** — member-auth; ND `getArtist`; redacted
   `{ artist, albums[] }` (`id`, `name`, `artist`, `coverId`).
2. **Artist tap** opens artist detail (albums). Album tap opens existing album
   detail (tracks). Back stack: album → artist|results → results.
3. **Suggest album (Mode B):** `POST …/suggestions` with `{ albumId }` XOR
   `{ trackId }`. One pending suggestion per member. Payload
   `kind=album|track`, `albumId?`, `trackCount?`; album `title`/`artist`/`coverId`
   from album meta; `trackId` = first track (legacy Android).
4. **Host resolve album:** Play now / Play next / Add inserts **all** album
   tracks in order (PRIORITY for play_now/play_next, CONTEXT for add). Play now
   then `playEntry` on first new entry. Max **100** tracks on create.
5. **Mode A album actions:** Queue album / Play next album (multi `queue add`).
6. **Rate limit:** search / getAlbum / getArtist / CreateSuggestion use
   `SEARCH_RATE_PER_MIN`. **Covers and stream do not.**

## Non-goals

- Suggest whole artist discography in one suggestion.
- Mid-session mode switch.

## Plan challenge mitigations

| Failure | Mitigation |
|---|---|
| Artist tap no-op | Real getArtist view + error toast |
| One-pending rule | Single album suggestion replaces prior pending |
| Partial queue on accept | Fail resolve without finalize on first ApplyQueue error |
| Cover storm 429 | Covers/stream off search bucket |
| Huge album | Reject create if >100 tracks |
| Old Android | `trackId`=first; title=album name; optional kind subtitle |
