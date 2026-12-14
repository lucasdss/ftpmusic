# ADR-0192: Serve the library upload page at `/library`

Date: 2026-12-13
Status: Accepted; page auth superseded by [ADR-0193](0193-library-upload-pairing.md)
Related: [ADR-0190](0190-private-upload-hardlink-share.md),
[specs/library-upload-spec.md](../../specs/library-upload-spec.md),
[specs/library-upload-web-spec.md](../../specs/library-upload-web-spec.md)

## Background and Forces

ADR-0190 already writes one authenticated Subsonic user’s audio into
`private/{username}/` and hard-links a publish into
`public/shared/{username}/`. There is no Navidrome upload UI. The Android
app is a reader of the indexed catalog, not an ingest client.

People still need a place to put a file on the server. Folding that into
the party SPA would mix Subsonic passwords with guest `memberToken` auth.
A second origin would need CORS against a CSP of `connect-src 'self'`.

## Decision

1. Serve a same-origin SPA at `GET /library` and `GET /library/` with hashed
   assets at `GET /library/assets/`. `LIBRARY_STATIC_DIR` (default
   `./web/library/dist`) is independent of party `STATIC_DIR`.
2. Reuse the ADR-0190 routes only. No `scope` field, no capabilities GET,
   no public-scope write. Upload is always private. Public is
   `POST /rest/ext/library/shares` after a successful upload.
3. Auth is Subsonic `u` + `p` on XHR query strings, never in the page URL.
   Tab `sessionStorage` holds the password. Party cookies are not used.
4. The Android app does not grow an upload sheet. After Navidrome indexes
   the file, existing browse/stream calls see it.

Rejected: Filebrowser on the music volume; a party-SPA route; restoring
ADR-0186 admin public upload; enabling `MUSIC_UPLOAD_ROOT` by default.

## Consequences

- Operators still must mount the music volume, set `MUSIC_UPLOAD_ROOT`, and
  provision `private/{username}/` plus the Navidrome ACL. The page returns
  the existing `501` / `503` JSON when those are missing.
- The Docker image carries a second Vite bundle. Traefik (or any proxy)
  must allow request bodies of at least `UPLOAD_MAX_BYTES` (default 100 MiB).
- Two static env vars is a deploy footgun if only one dist is copied.

## Verification

`GET /library` is `no-store` HTML with document CSP/CORP. Asset paths cannot
escape `LIBRARY_STATIC_DIR/assets`. Vitest covers login, one `file` part,
share-after-upload, unshare, mapped errors, and a no-op second upload.
`go test ./...` in `ftpmusic-session`.
