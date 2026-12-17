# Play release 2.9.0

**versionCode:** 50 · **versionName:** 2.9.0 · **Room:** 76

Feature + correctness cut after 2.8.0. Ship signed AAB to **Closed Testing**
first, then promote when green. Build locally; upload in Play Console (no CI
upload).

## Play Console (“What’s new”)

Paste into the release notes field. 500-character limit. English only; the
app has no other store locale.

```
• Optional themed album and artist cover filters that match your app theme (Appearance setting; authentic art stays untouched).
• Louder, clearer theme looks for anime, futuristic, and watercolor covers.
• ReplayGain fixes: keep tags through search and playlist import, stop the volume slider from compounding leveling, and keep party speaker volume aligned with loudness.
```

Character count: keep under 500 when pasting (trim a bullet if the console warns).

## Why this release

- Optional themed cover art (ADR-0195): ColorMatrix recipes under
  `covers_themed/`, Appearance toggle (default off), stable scroll-cache keys,
  ALGORITHM_VERSION 2 strength pass for anime / futuristic / watercolor.
- ReplayGain correctness after 2.8.0: persist OpenSubsonic `rg_*` on search
  cache and playlist first-seen tracks; enrich search play lists from Room so
  server∪local merge does not drop local LUFS / hasLocalAudio; report
  `userVolume` in PlaybackState; apply RG on party SSE volume; parse Auto
  search3 tags; reject non-finite gain/peak at parse/clamp.

## Build / upload

```bash
cd /Users/lucasdss/workspace/ftpmusic-oss
make bundle-release
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
```

Upload to Play Console Closed Testing. Release name: **2.9.0**.

## Accepted follow-ups (not blocking this cut)

- Now Playing / mini-player art still unfiltered when themed covers are on
  (v1 non-goal).
- EQ curves still live outside the config backup zip (loudness prefs are in).
- Live Exo queue extras are not patched mid-track when a catalog sync first
  writes server RG tags; next play / queue rebuild picks them up.
- Cast / party receiver paths still do not apply RG or EQ (by design).
