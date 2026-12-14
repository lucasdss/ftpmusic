# Spec: Session capability negotiation

Discovery for Party and Library Upload against `ftpmusic-session`, including
direct Navidrome (no sidecar) bases.

**Status:** implemented with `/rest/ext/party/health` `capabilities[]`.

## Problem

The Android app shared one base URL for Subsonic and `/rest/ext/*`. Stock
Navidrome has no party/library-ext APIs. Party already used health
`protocolVersion`, but Library Upload Settings stayed visible and Start only
failed after a `501`. Clients needed a single capability document and UI that
shows version/caps for support.

## Goals

1. Extend `GET /rest/ext/party/health` with `capabilities: string[]` and optional
   `build`.
2. Emit `library.upload` / `library.pair` only when `MUSIC_UPLOAD_ROOT` is set.
3. App gates Party chrome and Library Upload Settings/Start from that probe.
4. Absent / non-OK health ⇒ empty capabilities (ND-only music still works).
5. Surface version / protocol / push / ndReachable / capabilities in About and
   `diagnosticsSnapshot()`.

## Capability tokens

| Token | Meaning |
| --- | --- |
| `party` | Party sessions / chrome |
| `party.listen_along` | Listen-along mode |
| `library.upload` | Private library upload API |
| `library.pair` | Browser pairing for `/library` |

Always include `party` + `party.listen_along` when the sidecar is healthy.
Include `library.*` only when upload root is configured.

## Client gating

| Probe result | Party | Library Upload Settings |
| --- | --- | --- |
| 404 / network / null | off | hidden |
| `ok` + `protocolVersion >= 2` + empty `capabilities` | on (legacy sidecar) | hidden |
| caps include `party` (+ protocol floor) | on | — |
| caps include `library.upload` | — | visible; Start enabled when signed in |

Do not invent capabilities from Subsonic alone. Keep HTTP `501 uploadDisabled`
as defense-in-depth for older apps.

## Diagnostics

About → Session sidecar:

- Unavailable when health missing (ND-only / offline).
- Otherwise: version, build, protocolVersion, push, ndReachable, capability
  list, Party/Upload on/off.

`diagnosticsSnapshot()` writes the same fields (`sessionSidecar=unavailable` or
a version/caps block).

## Out of scope

- Per-endpoint fine-grained negotiation beyond these tokens.
- Changing Party wire `protocolVersion` semantics (ADR-0178).
- Teaching stock Navidrome to advertise ftpmusic capabilities.
