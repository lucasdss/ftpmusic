# Spec: ReplayGain loudness (Navidrome → local Exo)

Research: [docs/REPLAYGAIN_LOUDNESS_RESEARCH.md](../docs/REPLAYGAIN_LOUDNESS_RESEARCH.md).
Plan reference: Loudness (Navidrome) + local EQ (Symfonium-class).

## Problem

Mixed playlists jump in loudness. Navidrome can expose OpenSubsonic
`Child.replayGain` when files are tagged, but coverage varies by library.
FTP Music historically never parsed or stored those fields; `ReplayGainUtil`
was a dead path until this work.

## Goals

1. Parse OpenSubsonic `replayGain` on song sync into Room and domain `Track`.
2. Put gains/peaks on `MediaItem` extras when building the Dual/Exo queue.
3. On local media-item transition, apply gain as
   `effectiveVolume = userVolume × rgMultiplier` (never overwrite user volume alone).
4. Settings → Playback toggle **Loudness leveling** (default **off** until the
   operator’s library tag coverage is healthy; ops `rsgain` recommended).
5. Prefer track gain; fall back to album gain; treat explicit `0` dB as valid.
6. Reset multiplier to `1.0` when the current item has no usable gain.
7. Peak-clamp boosts when peak is present; if peak missing, clamp gain boost to
   +6 dB max (peaks are often sparsely tagged).

## Non-goals

- Client LUFS analysis of streams.
- Cast / party web listen-along leveling (document follow-ups only).
- Writing tags into MUSIC_DIR from the app (ops: rsgain + ND scan).
- Spotify-style Loud/Quiet LUFS presets.
- Automatic track/album mode from play context (v1.1).

## Data

### OpenSubsonic shape

```json
"replayGain": {
  "trackGain": -9.3,
  "albumGain": -9.26,
  "trackPeak": 0.79,
  "albumPeak": 1.0
}
```

Navidrome omits `baseGain` / `fallbackGain`. Empty object or missing fields =
untagged.

### Room (`TrackEntity`, migration AppDatabase 74 → 75)

| Column | Type | Notes |
| --- | --- | --- |
| `rg_track_gain` | REAL nullable | dB |
| `rg_album_gain` | REAL nullable | dB |
| `rg_track_peak` | REAL nullable | linear peak > 0 |
| `rg_album_peak` | REAL nullable | linear peak > 0 |

### Extras keys (MediaItem)

Keep existing reader keys in `MediaService`:

- `replaygain_track_gain` (Float)
- `replaygain_album_gain` (Float)
- Add `replaygain_track_peak` / `replaygain_album_peak` when present.

Writers: `QueueManager.buildMediaItem`, `PlaybackResumptionMapper` (and any
other MediaItem builders that copy track metadata).

### Parse

In `MetadataSyncWorker.parseSongMapToTrack` (and equivalent song mappers):
read nested `replayGain` map; coerce numbers; leave nulls when absent.

## Apply (`ReplayGainUtil`)

1. If Settings loudness off → do not change RG path (leave `rgMultiplier = 1`).
2. If casting → no-op (Exo may be muted; receiver plays raw).
3. Select gain: track if present (including 0), else album if present.
4. Clamp raw dB to [−20, +20], then peak-limit positive gain:
   - With peak `p`: max boost so `p × 10^(g/20) ≤ 1.0` (or ≤ 0.99).
   - Without peak: max boost +6 dB.
5. `rgMultiplier = 10^(g/20)`; store on `PlayerHolder` / small holder field.
6. `exo.volume = (userVolume.coerceIn(0f, 1f) * rgMultiplier).coerceIn(0f, 1f)`.
7. Missing gain → `rgMultiplier = 1f` and re-apply user volume.

User / party `SET_VOLUME` must multiply by current `rgMultiplier`, not replace it.

## Settings

- Key: e.g. `playback_loudness_leveling` (SharedPreferences / existing settings store).
- UI: `PlaybackSettingsScreen` SectionToggleRow; default `false` (uno-reverse 2026-12-16).
- Changing toggle reapplies for current item immediately.

## Uno-reverse (2026-12-16)

Accepted cuts / fences:

- Single `applyPlaybackVolume(user, item, levelingOn, casting)` for transition,
  SET_VOLUME, settings toggle, cast-disconnect unmute.
- Shared extras helper for `QueueManager` + `PlaybackResumptionMapper`.
- Queue restore **rehydrates** RG from `TrackEntity` by id (no `queue_items` columns).
- Treat `0` dB as valid; always reset on untagged transitions.
- Defer Automatic track/album mode, Cast RG, client LUFS.

## Edge cases

| Case | Behavior |
| --- | --- |
| Untagged after tagged | Reset RG to 1.0 |
| Cast connect | Skip RG; restore Exo volume rules unchanged (mute during cast) |
| Cast disconnect | Re-apply RG for current item after unmute |
| Party `setPartyVolume` | Treat as userVolume; keep × rgMultiplier |
| Process death | Gains restored via Room → resumption extras |
| Continuous Play rebuild | `buildMediaItem` must carry extras |

## Ops prerequisite

Recommend `rsgain easy` on the music volume + full ND scan when OpenSubsonic
sampling shows low ReplayGain coverage. Client still ships for already-tagged
tracks. Do not document hostnames, paths, or inventory counts in shared specs
(see research note for generic measurement steps).

## Tests

- Parse map → Track fields (null / 0 / negative / peak).
- `ReplayGainUtil` selection, clamp, peak limit, user×RG product, reset.
- Extras round-trip from Track → MediaItem → apply.
- Settings off leaves volume = userVolume.

## Success

Local Exo plays tagged tracks at leveled loudness without fighting the volume
slider; untagged tracks do not inherit sticky gain; Cast unchanged.
