# ADR 0169: Web Jam control plane via sidecar (plugin later)

Date: 2026-11-28  
Status: Accepted (design lock; implementation gated on product reopen)  
Related: ADR-0010, ADR-0015, ADR-0067, ADR-0076, ADR-0153, ADR-0167,
[`specs/web-jam-control-page-spec.md`](../../specs/web-jam-control-page-spec.md),
[`docs/NAVIDROME_SESSION_SIDECAR.md`](../NAVIDROME_SESSION_SIDECAR.md),
[`docs/SPOTIFY_JAM_AND_FTPMUSIC_LOCAL_PARTY.md`](../SPOTIFY_JAM_AND_FTPMUSIC_LOCAL_PARTY.md),
[`docs/PARTY_PUSH_TRANSPORT_SSE_VS_WS.md`](../PARTY_PUSH_TRANSPORT_SSE_VS_WS.md)

## Context

Prior Jam exploration assumed native LAN guests talking to a host mesh
(Dual + phone WS) or a future Navidrome WASM plugin. Product now wants:

- A **temporary webpage** (mobile-first) shared as a link
- **All users** (host and guests) use that page for library browse, queue, and
  transport control
- The Android app **listens** and applies actions to Dual / Exo / Cast

Stock Navidrome cannot host this: anonymous shares are not full-library ACL;
playlist writes are owner-only; inbound plugin HTTP ([#5045](https://github.com/navidrome/navidrome/pull/5045))
is still draft; plugins do not serve guest SPAs (JSONForms is admin config only).

## Decision

1. **Primary control plane:** `ftpmusic-session` **sidecar** in front of
   Navidrome — Subsonic pass-through + session KV/CAS + static SPA at
   `/party/{joinCode}` + SSE fanout.
2. **Canonical API:** `/rest/ext/party/*` (unchanged path family from the
   sidecar design doc). Guest SPA auth is `memberToken` after joinCode (+
   optional PIN), not ND passwords.
3. **Push transport:** **SSE + REST** for v1. Mutations REST-only with
   `expectedRevision`. Android playback node and browsers subscribe to
   `GET …/sessions/{id}/events`. WebSocket remains optional Phase-2.
   **Why not WS / WASM for v1:** Party needs unidirectional fanout + one CAS
   mutation path (cookie-friendly HTTP), not a bidir command bus; WASM is a
   later ND plugin host for the same REST/KV contract, not a push transport.
   See [`PARTY_PUSH_TRANSPORT_SSE_VS_WS.md`](../PARTY_PUSH_TRANSPORT_SSE_VS_WS.md).
4. **Library:** **Host-mediated session proxy**
   (`…/library/search` etc.). Guests need no ND account. Link secrecy + TTL +
   PIN + rate limits bound exposure.
5. **Audio (Mode A / `host_speaker`):** Host playback node only (phone / Cast /
   BT). Guests never Cast senders; no guest local audio in Mode A. Mode B
   Listen Along (`listen_along`) is defined in ADR-0174.
6. **Native UI during party:** Dual is a **playback projection**. Control SoT
   is sidecar CAS. Native queue mutation either blocked or forwarded through
   party APIs.
7. **Future plugin:** When #5045 (or equivalent) ships, move REST/KV into an
   in-process `ftpmusic-jam` plugin **keeping the same `/rest/ext/party`
   contract**. SPA assets and SSE/WS may remain on a thin edge process if the
   plugin cannot host them. Do **not** block v1 on #5045.
8. **Scope gate:** Reopen product OOS for **Web Jam / Local Party** only —
   not Blend / collab playlist multi-writer on stock ND.

## Consequences

- Ops must deploy the sidecar (or equivalent gateway) for Web Jam; raw ND
  alone will fail `GET /rest/ext/party/health`.
- Host-mediated search can expose the full reachable library to anyone with
  the live link — require short TTL, optional PIN, rate limits, and an
  in-app kill switch.
- Phone must keep a playback-node lease + SSE (FGS / battery CTA) while
  hosting or the SPA cannot affect audio.
- Mesh-first phone-as-SoT remains a LAN fallback only when health is absent;
  never run mesh SoT and sidecar SoT for the same party.
- `createShare` / public playlist share stay read-only invite/bootstrap tools
  (ADR-0076 / ADR-0167); they are not Jam control SoT.

## Amendments (2026-11-29 remediation)

- Guest **cover proxy**: `GET …/library/cover/{coverId}` (memberToken) → ND
  `getCoverArt` with host creds.
- Playback-node **heartbeat** patches projection **without** bumping CAS
  revision and fans out SSE `event: projection` (throttled) so SPA progress
  updates without fighting queue/transport intents.
- **Kick** revokes member token rows; **seek** uses the same guest ACL as
  play/pause. See [`specs/web-jam-spa-mobile-remediation-spec.md`](../../specs/web-jam-spa-mobile-remediation-spec.md).
