# Spec: Local equalizer (Symfonium-class trajectory)

Research: [docs/REPLAYGAIN_LOUDNESS_RESEARCH.md](../docs/REPLAYGAIN_LOUDNESS_RESEARCH.md).
Peer bar: [Symfonium Advanced EQ](https://docs.symfonium.app/wiki/other/advanced-equalizer-autoeq/).

## Problem

FTP Music has no in-app EQ. Symfonium’s local PEQ/GEQ/AutoEQ is the product bar.
Users need headphone/speaker tuning independent of loudness leveling.

## Goals

1. Local-only DSP equalizer on ExoPlayer via Media3 `AudioProcessor`.
2. Ship **EQ-0.5** this cut (uno-reverse): 10-band GEQ + preamp + on/off +
   Flat/Bass/Treble chips (hardcoded). **Global** profile (not per-output yet).
3. Per-output persistence deferred to EQ-1.1 after HITL.
4. Entry: **Now Playing → Equalizer** only (Settings leaf deferred).
5. Keep EQ separate from ReplayGain loudness (distinct toggles).
6. Document EQ-2 (PEQ) and EQ-3 (AutoEQ import) as follow-on phases.

## Non-goals (v1 / EQ-1)

- Cast / UPnP / party web EQ.
- 64-band expert PEQ, crossfeed, compressor, virtualizer, Hi-Res/DSD engine.
- Embedding the full AutoEQ database in EQ-1.
- Android system `Equalizer` AudioEffect as the sole engine (optional fallback
  only if Media3 processor proves unworkable on a device class — prefer custom
  biquad processor for parity with Symfonium’s independent DSP).

## Architecture

```text
ExoPlayer → DefaultAudioSink → [EqualizerAudioProcessor] → device
                ↑
         EqualizerController (bands, preamp, enabled, active output id)
```

- Install processor in a `DefaultRenderersFactory` subclass used when building
  the local ExoPlayer in `MediaService`.
- PCM-16 stereo path; pass-through when EQ disabled.
- Band updates must be thread-safe vs `queueInput` (lock or atomic profile swap).

## EQ-0.5 product shape (this cut)

| Control | Spec |
| --- | --- |
| Bands | 10 fixed ISO-ish centers: 31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz |
| Gain per band | −12 … +12 dB |
| Preamp | −12 … +12 dB (default 0) |
| Enabled | Boolean; when off, processor is inactive pass-through |
| Presets | Chips only: Flat / Bass / Treble (hardcoded curves; no named preset DB) |
| Persistence | Global SharedPreferences (one profile) |

## Uno-reverse (2026-12-16)

Cut from this sprint: per-output maps, user preset library, Settings duplicate
entry, system Equalizer fallback engine, spectral band-energy tests. Keep Media3
processor trajectory for EQ-2 PEQ / EQ-3 AutoEQ.

## UI

- Hero: one EQ surface — band sliders + preamp + enable; no card clutter.
- Empty/disabled: clear “Equalizer off” state; sliders inert or dimmed.
- A11y: each band has content description with frequency and gain; TalkBack
  adjustable.
- Respect reduced-motion; no decorative animation required for EQ-1.

## Persistence

- SharedPreferences or DataStore JSON: map `outputKey → EqualizerProfile`.
- Profile: `enabled`, `preampDb`, `bands: FloatArray(10)`, `name?`.
- Named presets stored separately from per-output active profile.

## Interaction with loudness

- RG adjusts `ExoPlayer.volume`; EQ shapes PCM in the sink.
- Order: decode → EQ processor → volume/sink. Do not fold RG into EQ bands.
- Cast: EQ processor not in remote path (CastPlayer); no-op.

## Phases after EQ-1

| Phase | Deliverable |
| --- | --- |
| EQ-2 | Parametric bands (freq, Q, gain); optional L/R; migrate GEQ as starting curve |
| EQ-3 | AutoEQ / APO `GraphicEQ.txt` import; optional curated headphone pack |

## Edge cases

| Case | Behavior |
| --- | --- |
| Route change mid-track | Load that output’s saved profile without stopping playback |
| Unknown output | Fall back to phone-speaker profile or Flat |
| Process death | Restore last active output profile |
| Extreme boosts | Preamp + band sum may clip; document; EQ-2+ limiter optional |

## Tests

- Processor: disabled = bit-identical pass-through of silence/fixture buffer.
- Band gain changes alter energy in expected bands (unit on biquad coeffs).
- Profile serialize/deserialize; per-output switch.
- Controller ignores apply while casting flag set.

## Success

User can open Equalizer from Now Playing, boost bass on headphones, save a
preset, and hear the change on local Exo only — without breaking volume slider
or ReplayGain.
