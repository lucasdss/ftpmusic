# Spec: Share track via guest createShare links

## Problem

Users can share a queue as a public Navidrome playlist (ADR-0076) but cannot
share a single track as a guest link that anyone can play without an account.

## Contract

1. **Create** a guest share with Subsonic `rest/createShare` for one song `id`.
2. **Always** send `expires` (ms since epoch). Never omit it (server default is
   often 1 year via `DefaultShareExpiration`).
3. **Client default expiry:** 7 days. Presets: 1 day / 7 days / 30 days / 1 year.
4. **Share text:** `"${title}" by ${artist}\n${url}` using the API `url` field
   exactly (do not rewrite host/path).
5. **Surfaces:** track ⋮ action sheets (album / artist / mix / playlist) and
   Now Playing. Flow: Share → expiry sheet → create → system `ACTION_SEND`
   chooser.
6. **Failures:**
   - Offline / software offline mode → toast; no create; no fake link.
   - Sharing disabled / not authorized (Subsonic error ~50 or create failed) →
     toast that Navidrome sharing must be enabled; **no** fallback to public
     playlist.
   - Generic API failure → toast; no chooser.
7. **Out of scope:** max visit/play caps (server has no `maxVisitCount`),
   passwords, share management UI, App Links, replacing queue share.

## Edge cases

- Reverse proxy that does not expose `/share` → recipient 404; client cannot
  detect; keep API `url` as returned.
- Empty title/artist → still share; use "Unknown" for blank artist in text.
- Rapid double-tap Share → single in-flight create (mutex / in-flight flag).
