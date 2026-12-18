# Navidrome Cast ReplayGain bake-in

FTPMusic applies ReplayGain on the local ExoPlayer PCM path. Chromecast
receives a raw (or transcoded) stream, so client RG/EQ do not reach the
speaker unless the **server** bakes gain into the bytes.

## Recommended approach (Substreamer-style)

Define Navidrome ffmpeg player profiles that apply ReplayGain at transcode
time, then enable **Settings → Playback → Cast ReplayGain transcode** in
FTPMusic so Cast stream URLs request that format.

### Example `navidrome.toml` player / ffmpeg snippets

```toml
[FFmpeg]
# ... existing ...

# Custom formats (names must match OpenSubsonic `format=` query values)
```

Navidrome custom transcoding (UI or config) — Substreamer-documented pattern:

| Format name | ffmpeg idea |
| --- | --- |
| `opus_rg` | `-af volume=replaygain=track` → Opus |
| `mp3_rg` | `-af volume=replaygain=track` → MP3 |

Example ffmpeg command (track mode; files must already carry ReplayGain tags).
Stdout needs an explicit container (`-f opus`). Navidrome player profiles
should keep `%s` / `%t` / `%b` placeholders:

```bash
ffmpeg -i %s -ss %t -map 0:a:0 -vn -af "volume=replaygain=track" -map_metadata -1 -c:a libopus -b:a %b -f opus -
```

Strip ReplayGain metadata on the output so a client that also applies RG
does not double-apply. FTPMusic disables local RG while casting, so
double-apply is not an issue on the Cast path. Cast-from-phone (Tier 3)
does not request `opus_rg`; the LAN proxy serves the cached original file.

### FTPMusic client

- Preference: `playback_cast_rg_transcode` (default off). The Playback
  toggle stays visible when local loudness mode is Off.
- Optional format override: `playback_cast_rg_format` (default `opus_rg`)
- While `PlayerHolder.isCasting` and the toggle is on, Cast receiver URLs
  append `&format=<name>` in `SubsonicMediaItemConverter`. Receiver
  `contentType` follows that format (`opus_rg` → `audio/ogg;codecs=opus`).
  Local Dual/Exo and download URLs stay original so disconnect cannot
  double-apply baked RG. Policy: [CastRgStreamPolicy](../compose/app/src/main/java/com/lucasdss/ftpmusic/app/playback/CastRgStreamPolicy.kt).
  Cast-from-phone skips `format=` because the phone proxy cannot transcode.
  Changing the toggle while already casting applies on the next Cast queue
  convert; the current receiver queue is not reloaded mid-session.

### Ops checklist

1. Tag the library with `rsgain` (or equivalent) and rescan Navidrome.
2. Add `opus_rg` / `mp3_rg` player formats on the server.
3. Enable Cast ReplayGain transcode in FTPMusic.
4. Start Cast and confirm the stream URL contains `format=opus_rg` (or your name).

### Alternatives (deferred)

- Symfonium-style phone proxy DSP for Cast (battery/network cost).
- Party web leveling (out of scope; party wire carries no RG).
