# Spec: Idle party link

Status: Shipped in this change  
Date: 2026-12-03

## Problem

`https://music.xdsa.net/party/` is the SPA shell with no join code. The guest
page still built a display name ("Brave Fox") and rendered the join form.
A party exists only at `/party/{joinCode}` after resolve succeeds.

## Contract

- No join code: render "No party" / "This link does not open a party." No
  name, no form, no resolve or join request.
- Join code still resolving: "Looking up party…" No name and no form yet.
- Resolve fails, or the body is a not-found error: "This party is not open."
  Other errors stay as returned text. No name and no form.
- Resolve succeeds: show the join form and only then suggest a display name.
- Empty `suggestedGuestDisplayName` returns `""` and does not touch storage.

## Security

Live `https://music.xdsa.net` (checked 2026-12-03):

- HTTP `308` to HTTPS. `/party` `307` to `/party/`. Certificate is
  `*.xdsa.net`, Google Trust Services, valid through 2027-01-12.
- CORS stays an allowlist. `Origin: https://evil.example` is not reflected.
  Evil preflight is `403`.
- `GET /rest/ext/party/resolve` without a code is `400 code required`.
  An unknown code is `404 not found`. Neither returns a name.
- Public `GET /metrics` is `404`.
- The HTTPS document response has no HSTS, CSP, frame, or referrer policy.

Response headers added on the gateway (deploy required before they show up):

- `X-Content-Type-Options: nosniff`
- `Referrer-Policy: no-referrer` (join code sits in the path)
- `X-Frame-Options: DENY` and CSP `frame-ancestors 'none'`
- CSP locked to `'self'`, with `'unsafe-inline'` only for style attributes
- `Permissions-Policy` disables camera, microphone, and geolocation
- `Cross-Origin-Opener-Policy` and `Cross-Origin-Resource-Policy: same-origin`
- `Strict-Transport-Security: max-age=15552000` only when the request is HTTPS
  or `X-Forwarded-Proto: https`. No `includeSubDomains`. No `preload`.
- Party HTML is `Cache-Control: no-store`.

Not in this change: HSTS preload, `includeSubDomains`, and a second metrics
listener. The public vhost must keep `/metrics` off the internet.
