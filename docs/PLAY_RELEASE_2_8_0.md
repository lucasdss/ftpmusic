# Play release 2.8.0

**versionCode:** 49 · **versionName:** 2.8.0 · **Room:** 76

Feature release after 2.7.1. Ship signed AAB to **Closed Testing** first, then
promote when green. Build locally; upload in Play Console (no CI upload).

## Play Console (“What’s new”)

Paste into the release notes field. 500-character limit. English only; the
app has no other store locale.

```
• Loudness leveling (ReplayGain) with Automatic / Track / Album modes, optional on-device fill for untagged downloads, and a local 10-band equalizer from Now Playing.
• Theme-coupled logo and Surprise Me art, plus preset-first EQ controls.
• Safer upgrade from 2.7.1: Room 74→76 migrations, metadata refresh for ReplayGain tags, and EQ enable that takes effect mid-song.
```

Character count: keep under 500 when pasting (trim a bullet if the console warns).

## Why this release

- OpenSubsonic ReplayGain loudness (Room 75) and optional offline LUFS fill
  (Room 76) with Settings Playback modes; default remains off.
- Local Media3 graphic EQ (presets, preamp, per-output profiles) with mid-song
  enable flushing so the curve joins the active processor list immediately.
- Theme chrome (logo / Surprise Me) coupled to app themes (ADR-0194).
- Play-path ReplayGain coverage for Home, Daily Mix, artist, favorites,
  downloads, continuous play, Android Auto, and party host (Room enrich).
- `METADATA_VERSION` 3 forces existing albums to refill `rg_*` after upgrade.
- Upgrade safety: additive nullable `rg_*` columns only; no destructive
  migration; backup restore still migrates user_version ≤ 76 after process
  restart; EMPTY_BUFFER EQ restore fix retained.

## Build / upload

```bash
cd /Users/lucasdss/workspace/ftpmusic-oss
make bundle-release
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
```

Upload to Play Console Closed Testing. Release name: **2.8.0**.

## Accepted follow-ups (not blocking this cut)

- EQ curves live in `ftpmusic_equalizer` SharedPreferences and are not in the
  config backup zip (loudness prefs are).
- Live Exo queue extras are not patched mid-track when a catalog sync first
  writes server RG tags; next play / queue rebuild picks them up.
- EQ output profile still prefers a connected device over the active media
  route when both are present.
