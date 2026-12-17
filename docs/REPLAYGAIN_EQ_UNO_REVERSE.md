# Uno-Reverse: ReplayGain loudness + local EQ

Dated: 2026-12-16. Full scorecard from impartial auditor.

## Verdict

- **Loudness:** Collapse and ship (Sprint A).
- **EQ:** Prune EQ-1 → **EQ-0.5** (global GEQ + preamp + on/off + Flat/Bass/Treble).
- Default loudness toggle **off** until tag coverage rises.

## Ship this cut

1. Room migration + parse + extras + `applyPlaybackVolume` + Settings toggle.
2. Global Media3 `EqualizerAudioProcessor` + NP Equalizer sheet.

## Explicit cuts

Per-output EQ, named preset DB, Settings EQ leaf, Cast RG, Automatic RG mode,
client LUFS, queue_items RG columns.
