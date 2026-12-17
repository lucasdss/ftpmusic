# Spec: ReplayGain loudness (Navidrome → local Exo)

Research: [docs/REPLAYGAIN_LOUDNESS_RESEARCH.md](../docs/REPLAYGAIN_LOUDNESS_RESEARCH.md).

## Problem

Mixed playlists jump in loudness. Navidrome can expose OpenSubsonic
`Child.replayGain` when files are tagged, but coverage varies by library.

## Goals

1. Parse OpenSubsonic `replayGain` on song sync into Room and domain `Track`.
2. Put gains/peaks on `MediaItem` extras when building the Dual/Exo queue.
3. On local media-item transition, apply gain as
   `effectiveVolume = userVolume × rgMultiplier`.
4. Settings → Playback **loudness mode**: Off / Automatic / Track / Album
   (default **Off**). Legacy boolean `true` migrates to Automatic.
5. Optional **Cached and downloads only** gate.
6. Optional **offline LUFS fill** (libebur128, MIT) for local files missing tags;
   stores `rg_local_gain` / `rg_local_peak` in Room; never overwrites tags;
   never measures remote streams; never writes MUSIC_DIR.
7. Automatic: album journal context → album gain; else track gain.
8. Peak-clamp boosts; missing peak → max +6 dB boost.

## Non-goals

- Client LUFS of remote streams.
- Cast / party web leveling.
- Writing tags into the music library from the app.
- Spotify Loud/Quiet LUFS presets.
- Mix/Genre EQ binding (EQ is separate; Symfonium per-output).

## Apply

`ReplayGainUtil.applyPlaybackVolume` considers mode, album context, cached-only,
and optional local fill. Tags win over local fill.

## Persistence

- `playback_loudness_leveling` → mode key (`off|automatic|track|album`)
- `playback_loudness_cached_only`
- `playback_loudness_offline_lufs`
- Room v76: `rg_local_gain`, `rg_local_peak`

## Edge cases

| Case | Behavior |
| --- | --- |
| playNext / addToQueue | MediaItem extras include RG + local fill + hasLocalAudio |
| Process death | Album-context flag restored from SecureStorage |
| Cached-only + remote stream | RG multiplier forced to 1 |
| Offline LUFS decode failure | Write 0 dB local gain so the row leaves the workset |
| Offline LUFS WorkManager | Re-enqueue when retired (`ok` + failed) > 0, batch was full, and offline LUFS still enabled (REPLACE continuation) |
| Tags present | Local fill ignored |
| pushContext / playStream | Album-context flag updates (radio clears) |
| Genre populate INSERT OR REPLACE | Preserves rg_* (tags + local fill) |
| Densify upsertTracksPreserveCache | Merges server RG tags; clears local when tags arrive |
| Offline LUFS while queued | Exo MediaItem extras patched + volume re-applied |
| getAlbum / search / starred / album-track sync | Parse `replayGain` into Track / Room (not only densify) |
| Album detail cache path | Enrich Track from Room rg_* + hasLocalAudio before play |
| Offline LUFS toggle off | Cancel unique WorkManager job |
| Offline LUFS multi-batch | Continuation enqueue uses REPLACE (KEEP while RUNNING is no-op) |
| Offline LUFS while casting | Patch `PlayerHolder.exoPlayer`, not CastPlayer |
| EQ + float PCM | Local Exo sink forces float output off (EQ is PCM16) |
| Playlist / album UI lists | Map Room rg_* (toPlaybackTrack / LoudnessTrackEnricher) |
| Search server∪local merge | LoudnessTrackEnricher after union (server-first drops Room local LUFS / hasLocalAudio) |
| Malformed OpenSubsonic RG | Non-finite gain/peak dropped at parse; clamp treats NaN as 0 dB |
| Local PlaybackState.volume | Report `PlayerHolder.userVolume`, not Exo effective gain (avoids slider×RG compounding) |
| Party SSE setPartyVolume | Local: set userVolume then `applyPlaybackVolume` (same as SET_VOLUME); Cast stays absolute |
| Auto search3 Room-empty synthesize | Parse `replayGain` into thin TrackEntity so browse extras carry tags |

## Success

User can choose Off/Automatic/Track/Album, optionally restrict to local audio,
and optionally estimate loudness for untagged downloads — without leaking lab
hosts/paths in docs.
