# Player Chrome Polish — Plan

Date: 2026-12-03  
Spec: `specs/player-chrome-polish-spec.md`  
ADR: `docs/adr/0183-player-chrome-prefs-and-seek-styles.md`

## Plan Challenge

1. **Waveform style + empty peaks** — Fall back to GradientLinear until bars load; never blank seek.
2. **Disable sleep while countdown active** — `setShowSleepTimer(false)` calls `cancelSleepTimer()` then persists; all sleep UI gated.
3. **Style change mid-scrub** — Style read for gesture scope; cancel or finish drag on style change; next scrub uses new style.
4. **Banner / art height** — Sleep countdown strip only when enabled AND active end ms; fewer header icons when toggles off.

## Steps

1. Add `PlayerChromePrefs` + `PlayerSeekStyle` + SecureStorage keys + SettingsViewModel + BackupKeys + CompositionLocal in Theme.
2. Appearance: Now Playing chrome toggles + position bar style radios; sleep-off cancels timer via callback.
3. Extract `PlayerSeekBar` / mini progress renderer; wire NP + mini.
4. Gate sleep / lyrics / reactions in `PlayerBar`; drop `PlayerBarState.playbackSpeed`; i18n sleep dialog.
5. Unit + compose tests; `assembleDebug` + targeted suites.

## Validate

```bash
cd compose && ./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest --tests '…PlayerChrome…' --tests '…PlayerSurfacesUx…' --tests '…SettingsViewModel…'
```
