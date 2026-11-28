# ADR 0168: Share management UI (getShares / deleteShare)

Date: 2026-11-28  
Status: Accepted  
Related: ADR-0167, `specs/share-management-spec.md`

## Context

ADR-0167 shipped guest `createShare` for tracks. Users need to list and revoke
links. OpenSubsonic provides `getShares` and `deleteShare`. `updateShare`
exists but is deferred.

## Decision

1. Settings Account leaf `settings/shares` (“Shared links”).
2. `ShareRepository.listShares` / `deleteShare` over new Subsonic API methods.
3. Row actions: re-share existing `url` via system chooser; delete with
   AlertDialog confirm + refresh.
4. Empty vs offline/disabled distinguished in UI state.
5. `updateShare` remains out of scope.

## Consequences

- Requires `EnableSharing` (same as create).
- Expired rows may still appear until deleted or server drops them.
