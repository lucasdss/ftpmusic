# Spec: Share management UI (getShares / deleteShare)

Related: ADR-0168, ADR-0167, `specs/share-track-guest-link-spec.md`

## Problem

Users can create guest track links (ADR-0167) but cannot list or revoke them
from the app.

## Contract

1. Settings leaf `settings/shares` lists shares from `rest/getShares`.
2. Each row shows: title (description or first entry title), subtitle
   (expires · visit count), actions Share again + Delete.
3. **Share again** opens `ACTION_SEND` with the API `url` exactly (no new
   `createShare`).
4. **Delete** requires confirm dialog, then `rest/deleteShare?id=…`, then
   refresh list. In-flight guard against double delete.
5. **Empty** = Success with zero shares (not the same as error).
6. **Offline / sharing disabled / failed** = body message; do not show empty.
7. Expired shares still listed if the server returns them; show expiry; allow
   delete.

## Non-goals

- `updateShare` (edit expiry/description)
- Create share from this screen
- App Links / open-in-app
