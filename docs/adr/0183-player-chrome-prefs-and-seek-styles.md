# ADR 0183 — Player Chrome Prefs and Seek Styles

Date: 2026-12-03  
Status: Accepted  
Related: ADR-0070 (player surfaces), ADR-0176 (mini progress display-only),
ADR-0104 (list chrome prefs pattern), `specs/player-chrome-polish-spec.md`

## Context

Now Playing mixes waveform scrubber and an inline linear seek with no user
choice. Sleep timer, lyrics chip, and reactions are always on. Mini must stay
progress-only. `PlayerBarState.playbackSpeed` is mapped but has no control.
Appearance already ships list-chrome toggles and style-pack radios.

## Decision

1. **`PlayerChromePrefs`** (CompositionLocal + SecureStorage): `seekStyle`,
   `showSleepTimer`, `showLyricsChip`, `showReactionsAndRating`.
2. **Four seek styles:** Waveform (default; empty peaks → GradientLinear),
   GradientLinear, CapsuleThin, AppleCapsule. Shared interactive seek for NP;
   mini visuals may mirror style but never seek.
3. **Sleep off = hide + disable:** cancel active timer, then persist.
4. **Remove UI speed orphan** from `PlayerBarState` / NavHost; keep engine APIs.
5. **Appearance** hosts chrome toggles + style radios next to existing haptics.

## Consequences

- NavHost/Theme provide `LocalPlayerChromePrefs`.
- Settings sleep toggle needs a cancel callback into `PlaybackViewModel`.
- BackupKeys include new SecureStorage keys.
- Tests cover prefs, cancel-on-hide, waveform fallback, mini no-seek.
