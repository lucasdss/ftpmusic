# ADR-0184: Player haptics follow system touch feedback

- Status: Accepted
- Date: 2026-12-04
- Authors: ftpmusic
- Deciders: ftpmusic
- RFC Reference: None
- Related: ADR-0173, specs/ui-ux-consistency-spec.md, docs/PLAYER_HAPTICS_RESEARCH.md

## Background and Forces

Player haptics were gated on Appearance and reduce-motion, fired `LongPress` for both play/pause and the end of a scrub, and only the waveform seek style ticked. Compose UI 1.9.0's `LocalHapticFeedback` no-ops unless the vibrator exposes click, tick, and thud primitives, and it does not apply SDK fallbacks. `View.performHapticFeedback` already honors the system Touch feedback switch. That switch and Remove animations are separate user settings.

## Decision

Keep haptics on the Compose player: scrub on every seek style, and a confirm on play, pause, skip, and a committed album-art swipe. Map the three policy kinds to distinct effects and perform them with one-argument `ViewCompat.performHapticFeedback`. Drop the reduce-motion gate. Do not request `VIBRATE` and do not pass `FLAG_IGNORE_GLOBAL_SETTING`.

Read `Settings.System.HAPTIC_FEEDBACK_ENABLED` only in Appearance. When the user turns Player haptics on and the key is `0`, save on and explain that system Touch feedback is off, with a button to sound settings. When the toggle is already on and the key is `0`, the row says so and does not dialog on entry. A missing or unreadable key shows neither.

## Consequences

- ADR-0173's haptics bullet no longer matches the app. The rest of that record stands.
- Animator duration scale `0` no longer silences player haptics.
- Devices without the premium vibrator primitives can still receive the ViewCompat fallbacks.
- Shuffle, repeat, lyric taps, lists, and navigation stay silent.

## Verification

`PlayerHapticsPolicyTest` locks minute, halfway, end-zone entry, and distinct effects. `SystemTouchFeedbackTest` locks the dialog and subtitle conditions. `SettingsViewModelTest` locks the stored toggle.
