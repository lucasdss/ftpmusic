# UI/UX consistency — implementation plan

See [ADR-0173](../docs/adr/0173-ui-ux-consistency-pass.md) and
[ui-ux-consistency-spec.md](ui-ux-consistency-spec.md).

## Shipped in this pass

1. Spec + ADR-0173
2. P0: Home album Play/Shuffle playback, Album/Artist error UX, Playlist remove
   confirm, Mix load error + single spinner, OverwriteModal on Home/Album/Artist/Mix
3. Chrome: DetailActionRow for Playlist + Mix; Library mini bottom pad; Search
   copy honesty; Home Manage always; Sync subtitle fix; Album artist navigate
4. Material PTR on Home (soft = `softRefreshHome`) + Mix detail (`isRefreshing`)
5. Tab re-tap SharedFlow (`TabReselectBus`) for Home / Search / Favorites
6. Settings Appearance IA rename + cover-pack radios
7. Download badge wiring on Library albums + Artist songs/albums
8. SegmentedChip a11y (Role.Tab / selected / minTouchTarget) + scoped token pass
   (Library/Home/DownloadBadges); full hex purge still deferred

## Follow-ups (same ADR)

- Full UI hex/dp purge under `app/ui` (optional cleanup; not blocking)
