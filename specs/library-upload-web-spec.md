# Spec: Library upload web page

See [ADR-0193](../docs/adr/0193-library-upload-pairing.md),
[ADR-0192](../docs/adr/0192-serve-library-upload-spa.md),
[ADR-0190](../docs/adr/0190-private-upload-hardlink-share.md),
[library-upload-spec.md](library-upload-spec.md).

**Status:** ADR-0193 accepted (2026-12-13). The page uses a phone pairing
code, not a Navidrome password.

## Problem

Authenticated users need a browser page that posts into the existing
session library API without putting the Navidrome password in the page.
The Android app only reads the catalog. The phone starts the grant.

## Goals

1. Same-origin page at `/library`.
2. Phone Settings starts a pairing code bound to the signed-in Subsonic user.
3. The page redeems that code and uploads with an HttpOnly cookie.
4. Settings and the page list pending and active sessions; either can revoke.
5. Idle timeout, Sign out, and phone Stop end the grant.

## Non-goals

- Android file upload, Open-with, or a library switcher.
- QR, WebAuthn, CAPTCHA, geolocation on the session list.
- Password login on `/library`.
- Party `memberToken` as upload auth.
- Folder/directory path preserve under `private/{username}/` (`webkitdirectory`
  relative paths). Catalog layout comes from audio tags, not upload paths.
- Multipart multi-file in one request (still exactly one `file` part per POST).

## Pairing

Phone (Subsonic `u`/`p`):

- `POST /rest/ext/library/sessions` optional `{ "label": "Pixel 8 Pro" }`
  → `{ "code", "expiresIn": 180, "pageUrl", "id" }`. Replaces an unused
  pending row only. `409 sessionLimit` at 8 live rows. `501` when upload is off.
- `GET /rest/ext/library/sessions` → array of public rows (no code).
- `DELETE /rest/ext/library/sessions/{id}` and `DELETE /rest/ext/library/sessions`
  (all).

Browser:

- `POST /rest/ext/library/sessions/redeem` `{ "code" }` → `204` +
  `Set-Cookie: libraryToken`. Generic `401` on failure. 10 attempts/min per
  proxy-observed IP. Wrong guesses do not burn a live pending code; a matched
  code hash that fails redeem five times burns that pending row.
- Cookie Path=`/rest/ext/library`, HttpOnly, Secure on HTTPS, SameSite=Lax.
- Code is 8 Crockford chars, display `XXXX-XXXX`. Hyphen optional. Case
  insensitive. `O`→`0`, `I`/`L`→`1`. Never in the page URL.

Idle 15 min (sliding), max 6 h from Start. Defaults:
`LIBRARY_PAIR_TTL=3m`, `LIBRARY_SESSION_IDLE=15m`, `LIBRARY_SESSION_MAX=6h`,
`LIBRARY_SESSION_LIMIT=8`.

List fields: `id`, `status` (`pending`|`active`), `label`, `createdAt`,
`lastSeen`, `current` (true only for the cookie that called GET).

## Page

Hero before redeem: type the code from Settings (`XXXX-XXXX`; hyphen optional).

After redeem: pick one or more audio files (file picker with `multiple`, or
drag-and-drop onto the same control). Optional “Also add to the public library”.
Uploads run **sequentially** — one existing `POST /rest/ext/library/upload` per
file, flat basenames only. Soft client cap of 200 audio files per selection.
Share failures after a successful private store are announced per file and do
not stop the rest of the queue. Session ended (`401`) stops the queue.
Session list and published names follow. Sign out deletes the current session
and is disabled while an upload queue is running.

Copy for upload/share errors stays as in the previous spec. Redeem failure:
“That code did not work.” Idle/revoke `401`: return to the code form.

## Serving

Unchanged from ADR-0192 (`LIBRARY_STATIC_DIR`, `/library`, `/library/assets/`).
