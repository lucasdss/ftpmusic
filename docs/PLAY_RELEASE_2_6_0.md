# Play release 2.6.0

**versionCode:** 46 · **versionName:** 2.6.0 · **Room:** 74

Ship signed AAB to **Closed Testing** first, then promote when green.
Build locally; upload in Play Console (no CI upload).

Minor after 2.5.2: Now Playing layout (full-bleed art, actions off the cover,
queue gestures), Custom Mix Home reorder, and party listen-along / Shared
Speaker seek fixes.

## Play Console (“What’s new”)

Paste into the release notes field. 500-character limit. English only; the
app has no other store locale.

```
• Now Playing art fills the screen. Sleep timer, playlist, share, and artist links are in the menu. Downloads show progress while they save.
• Reorder the queue with a swipe or the drag handle. Up Next follows the current song and no longer covers lyrics.
• Drag Custom Daily Mixes into the order you want. Home follows that order.
• End Party is on the invite screen. Shared speaker no longer jumps when a guest joins. Listen along keeps playing through a brief dropout.
```

## Why this release

Everything in [PLAY_RELEASE_2_5_2.md](PLAY_RELEASE_2_5_2.md), plus:

- Now Playing: hide the tab bar, drop the 224dp art cap, full-bleed hero.
  Skip stays on the art; overflow holds sleep, playlist, share, and artist
  links. Download pins the track and shows progress. About reads the cached bio.
- Queue: deliberate swipe, right-side handle, peek drag follows the current
  song. Lyrics peek no longer sits under Up Next or opens the queue. Party
  icon aligns in the 48dp box. End Party lives on the invite hub.
- Custom Mixes: editor hero; drag order persists in `custom_mixes.sort_order`
  and drives the Home shelf (Room 73→74 backfills `sort_order = id`).
- Shared Speaker: phone Exo stays source of truth; welcome/snapshot does not
  `seekTo` the session position. Guest scrub still works on the SPA.
- Listen-along: one Audio element across prefetch, offline grace/lease, ignore
  stale resync after the party ends. Suggest “Play now” seats the queue entry
  when the add was already committed.

## Upgrade paths (do not wipe)

| From | App | Room | To |
|------|-----|------|-----|
| Play / local 2.5.2 | 45 | 73 | **46 / Room 74** |
| Play / local 2.5.1 | 44 | 73 | **46 / Room 74** |
| Play / local 2.5.0 | 43 | 73 | **46 / Room 74** |
| Play / local 2.4.0 | 42 | 73 | **46 / Room 74** |
| Fresh install | — | — | **46 / Room 74** |

Migration `73→74` adds `custom_mixes.sort_order` and sets it from `id`, so
existing Home order is unchanged. **No** `fallbackToDestructiveMigration`.

**Deploy note:** Ship matching `ftpmusic-session` image with the Android cut.
Pin the sidecar built from the same monorepo revision as this AAB. Android Start
Party fails closed unless `GET /rest/ext/party/health` returns
`protocolVersion >= 2`. This cut also changes suggest seating and listen-along.

## Pre-upload gates

```bash
make test
make session-test
cd ftpmusic-session/web/party && npm test -- --run
make bundle-release
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
```

## Manual smoke (Closed Testing)

- Upgrade over 2.5.2: About shows `2.6.0 (46)`; Custom Mix Home order unchanged
- Now Playing: full-bleed art, tab bar hidden, download progress, queue swipe
- End Party is on the invite hub
- Shared Speaker: a session snapshot does not seek the phone
