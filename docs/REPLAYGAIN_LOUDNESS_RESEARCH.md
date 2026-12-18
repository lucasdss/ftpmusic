# ReplayGain loudness + local EQ research

Dated: 2026-12-16. Sourced competitor and Navidrome notes for ftpmusic volume
leveling and Symfonium-class local EQ. Implementation specs:
[replaygain-loudness-spec.md](../specs/replaygain-loudness-spec.md),
[local-equalizer-spec.md](../specs/local-equalizer-spec.md).

## Problem

FTP Music plays Subsonic/Navidrome streams at encoded loudness. Track-to-track
jumps are common on mixed playlists. The app had a dead ReplayGain apply path
(`ReplayGainUtil` + `MediaService.onMediaItemTransition`) that never received
gain extras, and no local equalizer.

## Product locks

1. Loudness: improve via **library / Navidrome** (tag → API → client apply).
2. EQ: **local in-app** capability in Symfonium’s class (PEQ / GEQ / AutoEQ trajectory).
3. Loudness and EQ are separate controls.

---

## Market: loudness

| App | Control | Method / target | Settings | Cast / remote |
| --- | --- | --- | --- | --- |
| **Spotify** | Volume normalization | ITU BS.1770; default **−14 LUFS**; Loud −11 / Quiet −19 (Premium). Playback-time gain; album-order shares one album gain; shuffle/playlist = per-track. Quiet boosts respect true-peak headroom; Loud uses a limiter. | On/off + Loud/Normal/Quiet | Often off on Connect / web / 3rd-party sinks |
| **YouTube Music** | Consistent volume (2025+) | Normalize across tracks; Google does not publish LUFS for YTM | Playback settings toggle (mobile rollout) | Distinct from YouTube video **Stable volume** |
| **Apple Music** | Sound Check | Proprietary metadata (`iTunNORM` historically); not ReplayGain tags. Reported ~**−16 LUFS** (AES TD1008 track-normalized music); Apple docs say “same volume” | System Music → Sound Check | Local Music app; web differs |
| **Symfonium** | ReplayGain | Tags `REPLAYGAIN_*` / `R128_*` and/or OpenSubsonic server values. Modes: Off / Automatic / Track / Album / prefer+fallback. Reference: −18 LUFS (RG 2.0) or −23 LUFS (EBU) | Per-output under Playback → Output → Equalizer | Optional Casting RG processor (phone proxies stream) |
| **Substreamer** | ReplayGain (8.0.89+) | Track and album modes on rebuilt audio engine | Track vs Album | Also documents server ffmpeg `opus_rg` / `mp3_rg` profiles that bake `volume=replaygain=track` |

### Sources (loudness)

- [Spotify: Loudness normalization (artists)](https://support.spotify.com/us/artists/article/loudness-normalization/)
- [Spotify: Volume normalization (listeners)](https://support.spotify.com/us/article/volume-normalization/)
- [Apple Support: Sound Check](https://support.apple.com/en-us/109331)
- [Apple Digital Masters (Sound Check section)](https://www.apple.com/apple-music/apple-digital-masters/docs/apple-digital-masters.pdf)
- [AES TD1008](https://aes.org/wp-content/uploads/2026/10/20210924_TD1008_v3.13.pdf) (−16 LUFS track-normalized music recommendation)
- [9to5Google: YTM Consistent volume](https://9to5google.com/2025/04/18/youtube-music-consistent-volume/)
- [OpenSubsonic ReplayGain](https://opensubsonic.github.io/docs/responses/replaygain/)
- [Symfonium ReplayGain docs](https://docs.symfonium.app/wiki/other/replay-gain-support/)
- [Substreamer 8.0.89 notes](https://www.reddit.com/r/substreamer/comments/1v3cqn9/substreamer_8089_release_notes_its_a_big_one/)
- [Substreamer SERVERS.md RG profiles](https://github.com/ghenry22/substreamer/blob/master/SERVERS.md)

### Implication for ftpmusic

Catalog apps own upload-time LUFS analysis. A Subsonic client should **consume
OpenSubsonic `replayGain`** (and/or tags) like Symfonium/Substreamer, not build
a Spotify ingest pipeline. Settings on/off is table stakes; track vs album
(Automatic later) matches peers.

---

## Market: equalizer (Symfonium bar)

Symfonium is the peer bar for local EQ depth:

| Feature | Symfonium |
| --- | --- |
| Engine | Own 64-bit local DSP (not Cast / UPnP) |
| GEQ | 5 / 10 / 15 / 31 bands |
| PEQ | 10 default, up to 64 expert; L/R; min ~5 Hz |
| AutoEQ | Embedded AutoEQ DB + GraphicEQ.txt / APO import |
| Other | Preamp, limiter/compressor, crossfeed; per-output profiles |
| Cast | EQ off on remote; optional RG proxy for cast |

Sources:

- [Symfonium PEQ/GEQ/AutoEQ](https://symfonium.app/android-music-player-peq-autoeq/)
- [Symfonium Advanced Equalizer docs](https://docs.symfonium.app/wiki/other/advanced-equalizer-autoeq/)

**ftpmusic target:** Media3 `AudioProcessor` on local ExoPlayer; phased
EQ-1 GEQ+preamp → EQ-2 PEQ → EQ-3 AutoEQ import. Cast EQ out of scope for v1.

---

## Navidrome: what it can and cannot do

### Does

| Capability | Detail |
| --- | --- |
| Tag import | `REPLAYGAIN_TRACK/ALBUM_GAIN|PEAK`, `R128_TRACK/ALBUM_GAIN` via [mappings.yaml](https://github.com/navidrome/navidrome/blob/master/resources/mappings.yaml). R128 Q7.8 ÷256 +5 dB → RG −18 LUFS alignment. |
| API | OpenSubsonic `Child.replayGain`: `trackGain`, `albumGain`, `trackPeak`, `albumPeak`. Omits `baseGain` / `fallbackGain`. |
| Config | `EnableReplayGain` / `ND_ENABLEREPLAYGAIN` (default true) — web UI options, not a scanner. |
| Rescan | Watcher or `startScan` / full scan after tags change. |
| Optional bake-in | Custom ffmpeg transcoding with `-af volume=replaygain=track\|album` per Player ([discussion #5799](https://github.com/navidrome/navidrome/discussions/5799)). Needs tags on files. |

### Does not

- No built-in loudness analysis / LUFS scan of the library.
- No tag writer — use **rsgain**, loudgain, or Picard on the music volume, then scan ([Lagu guide](https://lagu.fm/guides/navidrome-replaygain/), Dec 2026).
- No API to inject gains without files on disk.
- Raw streams (e.g. Opus without forced transcode) leave leveling to the client.

### Generic ops: tag then rescan

```bash
# Backup the music volume first, then tag in place (audio bytes unchanged)
rsgain easy /path/to/music          # first full pass
rsgain easy -S /path/to/music       # later: skip already tagged (use carefully)

# Then force Navidrome to re-read tags
# UI: Settings → Scan, or:
# docker compose exec navidrome navidrome scan
# or Subsonic startScan?fullScan=true (admin)
```

Verify with authenticated `getSong` / `getRandomSongs` and inspect
`replayGain.trackGain` / `albumGain` / peaks. Do not publish hostnames, library
sizes, or sample track titles in shared docs.

### Cast follow-up options

1. Client apply only (local Exo) — first cut (shipped).
2. ND player-specific `*_rg` ffmpeg profile (Substreamer-style) — shipped as
   opt-in Cast ReplayGain transcode + [NAVIDROME_CAST_RG.md](NAVIDROME_CAST_RG.md).
3. Symfonium-style phone proxy DSP for Cast (expensive) — deferred.

---

## How to measure ReplayGain coverage (generic)

Sample OpenSubsonic song payloads (e.g. `getRandomSongs` with a large `size`,
or walk albums). Count how often `replayGain.trackGain` / `albumGain` /
peaks are present vs omitted/empty.

| Finding | Operator action |
| --- | --- |
| Near 0% tagged | Tag the library with rsgain (or equivalent) before relying on client leveling |
| Partial coverage | Client apply still helps tagged tracks; schedule a full tag pass for the rest |
| Peak fields sparse | Clients should cap positive boosts when peak is missing (e.g. +6 dB) |

Prefer API sampling over publishing database paths or inventory counts in docs.

---

## Navidrome deployment improvements (generic)

These apply to any self-hosted Navidrome used with ReplayGain-aware clients:

1. **Tag the library offline** — Navidrome will not invent gains. Schedule
   `rsgain` (or Picard / loudgain) on ingest or as a periodic job; then full
   scan so `Child.replayGain` is populated.
2. **Confirm OpenSubsonic** — Clients should call `getOpenSubsonicExtensions`
   and treat `replayGain` on `Child` as the contract; empty objects mean
   untagged, not an error.
3. **Transcode profiles for dumb sinks** — For Cast / car / players that ignore
   tags, optional ffmpeg profiles with `volume=replaygain=track|album` assigned
   per Navidrome Player. Tags must already exist; raw “direct” streams skip
   this path.
4. **Keep `EnableReplayGain` on** — Default is true; it only affects Navidrome’s
   own web player UI options, not tag import.
5. **Watcher / scan after tag writes** — File mtime updates should trigger a
   rescan; force full scan if gains stay empty after tagging.
6. **Do not rewrite masters for loudness** — Prefer tags + client (or
   transcode-time) apply so originals stay bit-identical.

---

## ftpmusic code (post-ship notes)

| Area | Intended state |
| --- | --- |
| `ReplayGainUtil` | `applyPlaybackVolume` = userVolume × RG; reset on missing; Exo local only |
| Extras / Room | OpenSubsonic gains persisted and copied onto MediaItem extras |
| Settings | Loudness leveling toggle (default off until library tag coverage is healthy) |
| EQ | Local Media3 GEQ + preamp (EQ-0.5); Cast EQ deferred |

---

## Recommendations

1. Ops-tag music files with rsgain → full ND scan when API coverage is low.
2. Client: parse OpenSubsonic `replayGain` → Room → extras → `ReplayGainUtil`.
3. Ship local EQ-0.5/EQ-1 on Media3; plan EQ-2/3 toward Symfonium.
4. Defer Cast RG bake-in / proxy and full AutoEQ DB until after local HITL.
