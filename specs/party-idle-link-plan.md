# Plan: Idle party link

## Behavior

1. `suggestedGuestDisplayName` returns empty for a blank code and writes nothing.
2. `App` suggests a name only after `resolve` returns a session id.
3. Without a session id the screen is status or alert text. No inputs.

## Headers

`setSecurityHeaders` on the gateway handler and on CORS responses, including
preflight. HSTS follows `requestIsHTTPS`.

## Platform

None. Party web plus `ftpmusic-session` HTTP. No Cast, navigation, or Compose work.

## Uno-reverse

- Cut: no "is anyone hosting?" endpoint. A missing code is the idle state.
- Cut: no name cache for the bare URL.
- Cut: no HSTS preload and no `includeSubDomains` (wildcard cert covers other hosts).
- Cut: no COEP. Audio and covers are same-origin; COEP would add failure modes.
- Kept: CORS allowlist, join-code check, HttpOnly member cookie, `/metrics` off
  the public vhost.

## Tests

- Vitest: empty code returns `""` and does not touch `sessionStorage`.
- Go: header set on HTTP vs forwarded HTTPS; `/party/` is `no-store` and has
  `nosniff`; HSTS absent on plain HTTP.
