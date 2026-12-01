# ADR 0175 — Playlist visibility (`set_public`)

Date: 2026-12-01
Status: Accepted
Related: ADR-0015, ADR-0076, specs/playlist-visibility-control-spec.md

## Context

`PlaylistEntity.isPublic` and `SubsonicApi.updatePlaylist(publicFlag=…)` already
existed, but the only write path was Share Queue forcing `public=true`. Owners
could not reclaim privacy or publish from playlist detail. Visibility also
bypassed the local-first pending-change machine.

## Decision

1. Add pending change type `set_public` with payload `public=true|false`.
2. Detail UI (overflow + action sheet) toggles visibility for owners (or unset
   owner) via Room-first + pending flush.
3. Keep Share Queue on direct `setPlaylistPublic` so publish is confirmed before
   the deep-link chooser opens.
4. Mirror `isPublic`/`owner` on every detail server refresh; preserve
   `isPublic`/`owner`/`comment` across create id remap.

## Consequences

- Visibility edits work offline like rename.
- Share Queue remains an intentional local-first exception (ADR-0076).
- Non-owners never see the control; server ownership rules still apply on flush.
