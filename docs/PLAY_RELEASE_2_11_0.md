# Play release 2.11.0

**versionCode:** 55 · **versionName:** 2.11.0 · **Room:** 77

Feature + correctness cut after 2.10.2. Ship signed AAB to **Closed Testing**
first. Safe to upgrade from 2.10.2 / 2.10.1 / 2.10.0 / 2.9.1.

Room migrates 76 → 77 with additive nullable columns only
(`tracks.download_quality`, `tracks.cached_format`,
`cache_queue_items.requested_quality`). No destructive fallback.
Older Play cuts still chain through the existing 74 → 75 → 76 path, then 77.
A 2.10.2 backup zip (`user_version` / `roomDbVersion` 76) restores, then the
next process migrates to 77.

## Play Console (“What’s new”)

Paste into the release notes field. 500-character limit. English only; the
app has no other store locale.

```
• Choose download quality: Original, High 320, Standard 160, or Saver 96. Existing downloads stay until you re-download.
• Downloads show codec and size; failed replacements keep the old file.
• Playlist import and refresh no longer crash on Add from Server, and local edits survive a sync race.
```

Character count: 295. Keep under 500 when pasting.

## Why this release

- ADR-0197 download quality ceiling: Original / High 320 / Standard 160 /
  Saver 96. Stream, prefetch, and warm-up stay at 320. Existing downloads
  keep their bytes until the user re-downloads.
- 2.10.2 in-flight queue rows migrate with `requested_quality = NULL` and
  the worker treats null as High, matching 2.10.2 `maxBitRate=320`.
- Downloads list codec and size. A failed quality replacement restores the
  previous span instead of dropping the pin.
- Prefetch refill of a missing download span imports stream bytes without
  clearing `is_downloaded`. Poison spans still demote.
- Playlist Add from Server uses `ServerPlaylistParser` and no longer crashes
  on a skipped/racy refresh. Local edits survive a fetch race: skip / CAS
  miss reloads Room into the detail list, and remove/add rewrite from Room
  unless a coalesced reorder is in flight.
- Upgrade safety: Room 77 additive; no Manifest / permission / FGS /
  ProGuard delta versus 2.10.2 besides the version bump. Session co-deploy
  is not required. 16 KB native page-size flags retained.

## Upgrade matrix

| From | versionCode | Room | Path |
| --- | --- | --- | --- |
| 2.10.2 | 54 | 76 | `MIGRATION_76_77` |
| 2.10.1 | 53 | 76 | `MIGRATION_76_77` |
| 2.10.0 | 52 | 76 | `MIGRATION_76_77` |
| 2.9.1 | 51 | 76 | `MIGRATION_76_77` |

## Build / upload

```bash
cd /Users/lucasdss/workspace/ftpmusic-oss
rm -rf compose/app/.cxx compose/app/build/intermediates/cxx
make bundle-release
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
```

Upload to Play Console Closed Testing. Release name: **2.11.0**.
Play upload stays manual.

## Accepted follow-ups

- After upgrade, missing `KEY_DOWNLOAD_QUALITY` becomes Original. Existing
  downloads stay until re-download.
- Restore of a 2.10.2 backup heals at Original because the zip has no
  `download_quality`.
- Opening a conflicted playlist still clears `isConflicted` on detail
  refresh (same as 2.10.2). Silent inventory refresh still aborts conflicted
  playlists.
- Compose may still reference `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`
  internally (Play library-owned warning); not removable from app code.
