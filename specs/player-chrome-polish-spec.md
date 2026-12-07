# Player Chrome Polish — Spec

Date: 2026-12-03  
Related: ADR-0070, ADR-0176, ADR-0183

## Goal

Let users choose Now Playing position-bar style and hide optional NP chrome
(sleep timer, lyrics chip, reactions/rating) from Appearance settings, while
keeping mini-player progress display-only and removing the orphaned UI
playback-speed surface.

## Surfaces

| Surface | Behavior |
|---------|----------|
| Now Playing (`PlayerBar` expanded) | Interactive seek uses selected style; chrome gated by prefs |
| Mini (`PlayerMiniBar`) | Non-interactive progress strip; style may change thickness/fill only |
| Queue sheet | Sleep strip gated by `showSleepTimer` |
| Appearance | "Now Playing chrome" toggles + "Position bar style" radios |

## Prefs (`PlayerChromePrefs`)

| Field | Default | Notes |
|-------|---------|-------|
| `seekStyle` | `Waveform` | `Waveform` \| `GradientLinear` \| `CapsuleThin` \| `AppleCapsule` |
| `showSleepTimer` | `true` | Hide header Timer, countdown strip, queue sleep; off → cancel active timer |
| `showLyricsChip` | `true` | Hide the lyrics button in the Now Playing action bar |
| `showReactionsAndRating` | `true` | Hide like/dislike + star rating; playlist/share stay |

Persisted in `SecureStorage`; CompositionLocal `LocalPlayerChromePrefs`.

## Seek styles

| Style | NP | Mini |
|-------|----|------|
| Waveform | `WaveformScrubber` when bars non-empty; else GradientLinear | Thin gradient strip |
| GradientLinear | 4dp teal→purple + knob | 2dp gradient |
| CapsuleThin | 3–4dp full-round brand fill, no/minimal knob | Matching thin capsule |
| AppleCapsule | 6–8dp soft track, solid accent/white fill, no knob | Slightly taller soft fill |

Fine-scrub + tip: waveform only. Mini never seeks (ADR-0070).

## Speed

Remove `playbackSpeed` from `PlayerBarState` / NavHost mapping. Engine
`PlaybackState.playbackSpeed` / `toggleSpeed` remain (no UI).

## Edge cases

- Waveform selected, empty peaks → GradientLinear fallback (never blank)
- Sleep toggled off with active countdown → cancel then persist
- Style change mid-scrub → finish/cancel current drag; new style on next gesture
- Sleep strip only when `showSleepTimer && sleepTimerEndMs > 0`
- Live/radio (`duration <= 0`) → no seek / no mini progress

## Non-goals

Mini interactive seek; PlayerBar monolith split; exposing speed UI; NP error banner.
