# Spec: ReplayGain loudness (Navidrome → local Exo)

Research: [docs/REPLAYGAIN_LOUDNESS_RESEARCH.md](../docs/REPLAYGAIN_LOUDNESS_RESEARCH.md).

## Problem

Mixed playlists jump in loudness. Navidrome can expose OpenSubsonic
`Child.replayGain` when files are tagged, but coverage varies by library.

## Goals

1. Parse OpenSubsonic `replayGain` on song sync into Room and domain `Track`.
2. Put gains/peaks on `MediaItem` extras when building the Dual/Exo queue.
3. On local media-item transition, keep `Player.volume` at user intent and
   apply ReplayGain in PCM (`LoudnessDsp` / `LoudnessGainAudioProcessor`).
4. Settings → Playback **loudness mode**: Off / Automatic / Track / Album
   (default **Off**). Legacy boolean `true` migrates to Automatic.
5. Optional **Cached and downloads only** gate.
6. Optional **offline LUFS fill** (libebur128, MIT) for local files missing tags;
   stores `rg_local_gain` / `rg_local_peak` in Room; never overwrites tags;
   never measures remote streams; never writes MUSIC_DIR.
7. Automatic: album journal context → album gain; else track gain.
8. Peak-clamp boosts; missing peak → max +6 dB boost.
9. Reference remap −18 (RG 2.0) / −23 (EBU) — remap only, no re-scan.
10. Positive RG via PCM **LoudnessGainAudioProcessor** (Exo volume stays user
    intent); **SoftLimiterAudioProcessor** after EQ+gain.
11. Mid-queue OpenSubsonic tag sync patches live Exo extras.
12. Optional Cast RG bake-in via Navidrome `format=opus_rg` (server profiles).

## Non-goals

- Client LUFS of remote streams.
- Party web leveling.
- Writing tags into the music library from the app.
- Spotify Loud/Quiet LUFS presets.
- Mix/Genre EQ binding (EQ is separate; Symfonium per-output).
- Symfonium-style phone-proxy Cast DSP (prefer server bake-in).

## Apply

`ReplayGainUtil.applyPlaybackVolume` sets `Player.volume = userVolume`, pushes
RG linear gain into `LoudnessDsp`, and considers mode, album context,
cached-only, target LUFS remap, and optional local fill. Tags win over local fill.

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
| Offline LUFS decode failure | Write 0 dB local gain with no peak so the row leaves the workset; apply keeps that sentinel at unity for −18 and −23. A real 0 dB fill with a peak still remaps |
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
| Casting + applyPlaybackVolume | Do not write Exo volume (preserves Cast mute); reset RG DSP to identity only |
| Cast disconnect restore | Restore Exo volume to `userVolume`, never hardcode 1.0 |
| Offline LUFS store | Always vs −18 LUFS; apply-path `remapGainDb` handles −23 (no double offset) |
| Soft limiter + positive RG | Gain stage writes linear PCM16 (representable clamp only); SoftLimiter after EQ+gain owns the musical knee and enables on boost or EQ. The limiter stays chain-armed on the local sink so EQ enable does not seek |
| EQ preset / AutoEQ / named load / output enable | Same limiter enable as the EQ switch; applying a preset while EQ was off must not leave boosts unlimited |
| PEQ JSON / profile load | Cap peaking bands at 10 so backup or output-map JSON cannot grow the live curve past the sheet/processor limit |
| Auto search3 Room-empty synthesize | Parse `replayGain` into thin TrackEntity so browse extras carry tags |
| Cast RG transcode | Toggle is visible even when local loudness is Off. Receiver URLs get `format=opus_rg` at Cast convert time; local/download URLs stay original. Changing the toggle while already casting applies on the next Cast queue convert. Cast-from-phone (Tier 3) skips bake-in because the LAN proxy serves the cached original bytes |
| Loudness pipeline flush | Keep gain in the sink while leveling is on so per-track unity flips do not seek. Keep the limiter chain-armed on the local sink even when leveling and EQ are off. Internal flush seeks must not reset the auto-skip error circuit and log `intent=PIPELINE_FLUSH` |
| Failed config restore | Prefs snapshot includes `ftpmusic_equalizer`; rollback restores EQ curves |
| Cast RG MIME | Receiver contentType follows the bake-in format (`opus_rg` → ogg/opus, `mp3_rg` → mpeg), not the original file MIME |
| Cast disconnect restore | After local seat, re-apply ReplayGain DSP; seek-only restore may not fire `onMediaItemTransition`. If Room restore throws, still re-apply DSP so Cast identity gain does not stick. Cast reverse conversion must restore ReplayGain extras (customData) so a cache-miss `toMediaItem` cannot drop leveling. Non-finite extras must be omitted from Cast customData so `JSONObject.put` cannot abort convert |

## Success

User can choose Off/Automatic/Track/Album, optionally restrict to local audio,
and optionally estimate loudness for untagged downloads — without leaking lab
hosts/paths in docs.
