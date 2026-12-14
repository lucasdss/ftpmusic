# ADR-0193: Pair library upload with a phone code

Date: 2026-12-13
Status: Accepted
Related: [ADR-0192](0192-serve-library-upload-spa.md),
[ADR-0190](0190-private-upload-hardlink-share.md),
[specs/library-upload-web-spec.md](../../specs/library-upload-web-spec.md)

## Background and Forces

ADR-0192 served `/library` with Subsonic `u`/`p` in `sessionStorage`. That puts
the Navidrome password in script-visible storage and lets anyone who knows
the password upload without the phone. The user wants the signed-in app to
start the grant, type a short code on the page, see connected sessions on
both Settings and the SPA, and drop idle or revoked sessions.

Party join codes live in the URL and mint anonymous guests. They must not
authorize writes into `private/{username}/`.

## Decision

1. Drop password login on `/library`. The phone (Subsonic) calls
   `POST /rest/ext/library/sessions` and shows an 8-character Crockford code
   (grouped 4-4, never a URL path). The page redeems that code.
2. Redeem sets `libraryToken` HttpOnly, Secure, SameSite=Lax,
   Path=`/rest/ext/library`. Upload and share accept that cookie **or**
   Subsonic (ops). Party `memberToken` stays `401`.
3. Sliding idle 15 minutes (renew on success), absolute 6 hours from Start,
   Sign out, and per-row revoke. One unused pending code per user; up to 8
   live rows. A new Start does not kill other active sessions.
4. `GET /rest/ext/library/sessions` lists `{id,status,label,createdAt,lastSeen,current}`
   with no code or token. Settings and the SPA show the same list.

Rejected: password as a second factor; `/library/{code}`; one session per
user; showing pairing digits on GET list.

## Consequences

- The SPA cannot upload until a phone that already has Navidrome credentials
  starts a code. Curl with `u`/`p` still works for operators.
- SQLite grows a `library_sessions` table beside party KV. Codes are stored
  as SHA-256 only.
- Guessing is bounded by TTL (~40-bit Crockford codes) and 10 redeems/min
  per proxy-observed IP (rightmost `X-Forwarded-For` hop). `fail_count` burns
  a pending row only when the submitted code hash matches that row five times
  (for example repeated redeem of an already-invalid matched code); wrong
  guesses do not burn a live code (see `TestLibraryPairWrongGuessesDoNotBurnLiveCode`).

## Verification

Go tests: Start needs Subsonic; redeem cookie upload; `memberToken` 401;
list omits hashes; idle/max; cap 8; logs omit the code. Vitest covers
redeem and revoke. Android JVM tests cover Start/list/revoke on the Settings
leaf.
