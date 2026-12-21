# Play release 2.10.0

**versionCode:** 52 · **versionName:** 2.10.0 · **Room:** 76

Feature + correctness cut after 2.9.1. Ship signed AAB to **Closed Testing**
first, then promote when green. Build locally; upload in Play Console (no CI
upload). Safe to upgrade from 2.9.1 (Room stays 76; no destructive migration).

## Play Console (“What’s new”)

Paste into the release notes field. 500-character limit. English only; the
app has no other store locale.

```
• ReplayGain now boosts quietly tagged tracks in PCM (volume slider stays yours), with −18/−23 reference and a soft limiter.
• Optional Cast ReplayGain bake-in via your Navidrome server (Playback setting; off by default).
• Equalizer: AutoEQ/PEQ import, gapless on/off, and EQ curves included in config backup.
• Daily Mix covers update on Home as soon as you pick them.
```

Character count: keep under 500 when pasting (trim a bullet if the console warns).

## Why this release

- PCM ReplayGain path: `LoudnessGainAudioProcessor` + `SoftLimiterAudioProcessor`
  after EQ; `ExoPlayer.volume` stays user/party intent; −18 (RG 2.0) / −23 (EBU)
  remap; mid-queue OpenSubsonic tag sync patches live Exo extras.
- Optional Cast RG bake-in (`format=opus_rg` / configured token) via
  `CastRgStreamPolicy`; default off; format sanitized; stripped on Cast→local.
- EQ AutoEQ APO paste + PEQ mode; processors stay chain-armed so enable/disable
  stay gapless; `equalizer.json` in config backup (older zips omit → leave device).
- Daily Mix Home shelf patches covers/name/genres from recipe Flow without
  full reload.
- Netty 4.1.142 / tcnative 2.0.87 and Guava 33.7.2-android for OSV advisories.
- Upgrade safety: Room remains 76; no Manifest/permission changes; 16 KB native
  page-size flags retained from 2.9.1.

## Build / upload

```bash
cd /Users/lucasdss/workspace/ftpmusic-oss
# Clean native intermediates so linker flags apply:
rm -rf compose/app/.cxx compose/app/build/intermediates/cxx
make bundle-release
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
```

Upload to Play Console Closed Testing. Release name: **2.10.0**.

## Accepted follow-ups (not blocking this cut)

- Changing Cast RG while already casting applies on the next queue convert
  (avoids mid-session silence/hiccup).
- Party paths still do not apply client RG or EQ (by design).
- Session private library cloud ingest (ADR-0196) is gateway/web-library only;
  not required to co-deploy for this Android AAB.
