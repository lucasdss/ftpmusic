# EQ market research — meaning and presets

Research date: 2026-12-17. Informs the local EQ sheet meaning chrome and
built-in preset expansion. Product contract:
[specs/local-equalizer-spec.md](../specs/local-equalizer-spec.md).

## Problem

ftpmusic shipped a 10-band GEQ with Flat / Bass / Treble only and raw
`Hz` + `dB` labels. Experts can read that; beginners cannot.

## Surveyed apps

Apple Music (iOS presets), Spotify (desktop/iOS EQ; Android often redirects to
system EQ), Poweramp, VLC, Wavelet, Symfonium, Neutron, plus Amcfy / Olly /
Coda-style docs and Evermusic’s published Apple-aligned 10-band tables.

### Patterns that matter

| Pattern | Who | Takeaway |
| --- | --- | --- |
| Preset-first | Spotify, Apple Music | Chips first; hear a sound, then tweak |
| Universal core presets | ≥3 surveyed apps | Flat, Bass/Treble Boost, Vocal, Pop, Rock, Classical, Jazz, Dance, Hip-Hop, Acoustic, Electronic |
| Band nicknames + Bass·Mids·Treble zones | Amcfy, Coda, EQ charts | Highest-ROI meaning without a FAQ |
| Published 10-band dB tables | Apple / Evermusic (ISO centers) | Prefer over OEM Dolby curves |
| Horizontal GEQ in portrait | ftpmusic, Wavelet-ish | Keep; vertical GEQ deferred |
| System-EQ redirect | YTM / Spotify Android | Do **not** copy — loses Media3 processor |

### Do not copy

- Apple’s full ~23 list (Late Night, Piano, Latin, Lounge, …)
- AutoEQ / PEQ as primary UI (EQ-2 / EQ-3 backlog)
- Poweramp tone knobs + reverb on the same screen
- Curve sparkline / long-press tooltips / clip banners in this cut

## Chosen built-in set (12)

Bands: 31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz (±12 dB).

Curves below are Apple/Evermusic reference values (dB), clamped to ±12.
Preamp is chosen to roughly cancel peak positive band gain.

| Preset | 31 | 62 | 125 | 250 | 500 | 1k | 2k | 4k | 8k | 16k | Preamp |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Flat | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 |
| Bass Boost | 5.5 | 4.3 | 3.5 | 2.5 | 1.3 | 0 | 0 | 0 | 0 | 0 | −1 |
| Treble Boost | 0 | 0 | 0 | 0 | 0 | 1.3 | 2.5 | 3.5 | 4.3 | 5.5 | −1 |
| Vocal | −1.5 | −3.0 | −3.0 | 1.5 | 3.8 | 3.8 | 3.0 | 1.5 | 0 | −1.5 | −1 |
| Pop | −1.5 | −1.0 | 0 | 2.0 | 4.0 | 4.0 | 2.0 | 0 | −1.0 | −1.5 | −1 |
| Rock | 5.0 | 4.0 | 3.0 | 1.5 | −0.5 | −1.0 | 0.5 | 2.5 | 3.5 | 4.5 | −1 |
| Jazz | 4.0 | 3.0 | 1.5 | 2.3 | −1.5 | −1.5 | 0 | 1.5 | 3.0 | 3.8 | −1 |
| Classical | 4.8 | 3.8 | 3.0 | 2.5 | −1.5 | −1.5 | 0 | 2.3 | 3.3 | 3.8 | −1 |
| Dance | 3.6 | 6.6 | 5.0 | 0 | 1.9 | 3.7 | 5.2 | 4.5 | 3.6 | 0 | −2 |
| Hip-Hop | 5.0 | 4.3 | 1.5 | 3.0 | −1.0 | −1.0 | 1.5 | −0.5 | 2.0 | 3.0 | −1 |
| Electronic | 4.3 | 3.8 | 1.2 | 0 | −2.2 | 2.3 | 0.9 | 1.3 | 4.0 | 4.8 | −1 |
| Acoustic | 5.0 | 4.9 | 4.0 | 1.1 | 2.2 | 1.8 | 3.5 | 4.1 | 3.6 | 2.2 | −2 |

## Band meaning

| Hz | Role |
| --- | --- |
| 31 | Sub-bass |
| 62 | Bass |
| 125 | Low bass |
| 250 | Low-mid |
| 500 | Mid |
| 1k | High-mid |
| 2k | Upper-mid |
| 4k | Presence |
| 8k | Brilliance |
| 16k | Air |

UI also shows a quiet **Bass · Mids · Treble** zone row above the band list.

## Sources

- [Apple Music EQ presets (How-To Geek)](https://www.howtogeek.com/405942/how-to-adjust-music-equalizer-on-iphone-and-ipad/)
- [Evermusic / Flacbox Apple-aligned EQ values](https://everappz.com/docs/howto/how-to-use-the-audio-equalizer-on-your-iphone-ipad-mac-with-evermusic-and-flacbox/)
- [Spotify equalizer support](https://support.spotify.com/us/article/equalizer/)
- [Wavelet features](https://pittvandewitt.github.io/Wavelet/Features/)
- [Symfonium advanced EQ / AutoEQ](https://docs.symfonium.app/wiki/other/advanced-equalizer-autoeq/)
- [VLC equalizer_presets.h](https://github.com/videolan/vlc/blob/master/modules/audio_filter/equalizer_presets.h)
- [EQ frequency roles chart](https://frequencychecker.com/learn/eq-frequency-chart/)
