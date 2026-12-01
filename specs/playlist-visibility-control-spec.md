# Spec: Playlist visibility control

Date: 2026-12-01  
Related: ADR-0175, ADR-0015, ADR-0076

## Goal

Owners can mark a playlist public or private from playlist detail. Local-first
pending sync mirrors rename. Share Queue keeps immediate online publish.

## Contracts

1. **UI:** Detail overflow + action sheet expose one flip action:
   - private → "Make public"
   - public → "Make private"
2. **Owner gate:** Show only when `owner` is null/blank **or** equals the
   logged-in username (case-insensitive).
3. **Local-first:** Optimistic Room `isPublic` → pending
   `changeType=set_public` payload `public=true|false` → `PlaylistSyncWorker`.
4. **Share Queue:** Unchanged — `setPlaylistPublic(id, true)` direct before
   deep-link share (ADR-0076).
5. **Badge:** Detail subtitle shows "Public" when `isPublic`.
6. **Refresh:** Cached `refreshFromServer` always mirrors `isPublic` and
   `owner` from the server playlist map.
7. **Create remap:** Worker create temp→server upsert preserves prior
   `isPublic`, `owner`, and `comment`.

## Edge cases

- Unsynced `new-*` + pre-flush toggle: Room optimistic; pending remapped with
  create; remap upsert keeps `isPublic`.
- Non-owner: no control.
- Offline toggle: optimistic + pending (same as rename); flush retries.
- Flush status failure: leave Room optimistic; retry via pending (do not
  mark flushed on failed Subsonic status).
