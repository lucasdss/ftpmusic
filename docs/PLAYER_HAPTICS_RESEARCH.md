# Player haptics — research

Date: 2026-12-04
Status: Research
App: FTP Music, `minSdk` 26, `compileSdk` / `targetSdk` 36,
Compose BOM `androidx.compose:compose-bom:2025.08.00`
(`androidx.compose.ui:ui` **1.9.0**, `foundation` **1.9.0**, `material3` **1.3.2**;
`ui-android` 1.9.0 depends on `androidx.core:core` **1.15.0**).

## Answer

Keep haptics on the Compose player only (scrub, play, pause, skip). Stop
calling `LocalHapticFeedback` on this BOM: Compose UI 1.9.0 installs a no-op
unless the vibrator supports the click, tick, and thud primitives, and it
forwards newer constants with no SDK fallback. Map each
`PlayerHapticsPolicy.Kind` to a different `HapticFeedbackType` and perform
that constant with `ViewCompat.performHapticFeedback` (one argument, no
flags). Tick once per pointer event on a media-time minute, or on the
halfway point when the track is under 60 seconds. Fire the end-zone haptic
when a drag enters the zone, not on finger-up. Play, pause, and skip share
`Confirm` only when the command is actually issued. Drop the reduce-motion
gate and the hardcoded `hasVibrator = true`. Do not request `VIBRATE`, and
do not pass `FLAG_IGNORE_GLOBAL_SETTING`. The system touch-feedback setting
remains the platform gate: `View.performHapticFeedback` already honors it.
Read `Settings.System.HAPTIC_FEEDBACK_ENABLED` only to explain a dead
toggle. Do not use that read as a second mute.

## What the app does today

Policy is pure and small (`PlayerHapticsPolicy`):

| Kind | When |
|------|------|
| `Selection` | Integer media minute changes while scrubbing. `durationMs <= 0` returns null. |
| `ImpactHeavy` | Fraction `<= 0.001` or `>= 0.999` (no coerce). |
| `ImpactLight` | `playPauseKind()`, unconditional. |

`enabled` is appearance toggle AND NOT reduce-motion AND `hasVibrator`.
Both call sites pass `hasVibrator = true`.

| Surface | What fires | Constant |
|---------|------------|----------|
| `WaveformScrubber` drag | One `Selection` per pointer event if the minute index changed, including a jump of many minutes | `HapticFeedbackType.TextHandleMove` |
| `WaveformScrubber` finger-up, if not yielded | `ImpactHeavy` if the release fraction is in the end zone, including a tap that started there | `HapticFeedbackType.LongPress` |
| `PlayerBar` mini and full play/pause `Box.clickable` | `ImpactLight`, then `onPlayPause()` | `HapticFeedbackType.LongPress` |
| Full skip prev/next `IconButton`, mini skip-next `Box` | nothing | |
| Shuffle, repeat | nothing | |
| `LinearSeekTrack` (gradient, capsule thin, apple capsule) | nothing. `hapticsEnabled` is not a parameter | |
| Empty waveform | `resolveEffectiveSeekStyle` switches to `GradientLinear`, so the fallback scrubber is silent | |
| `setProgress` on waveform and linear | `onSeek` only | |
| `MiniPlayer.kt` | no haptics. The live shell is `ShellMiniPlayer` → `PlayerBar`, not this composable | |

`duration > 0` is required before `PlayerSeekBar` is composed (comment: skip
live/radio). `FineScrubMath.shouldYieldVertical` sets `yielded` and skips
the release haptic; ticks already emitted in that gesture stand.
`LocalReduceMotion` is animator duration scale `== 0` OR transition
animation scale `== 0` (`ReduceMotionPolicy`, `ProvideReduceMotion`). No
Appearance “force reduce” is passed. The manifest has no `VIBRATE`
permission.

Settings: Appearance → “Chrome & feedback”, hardcoded English title
“Player haptics” and subtitle “Subtle vibration when scrubbing and on
play/pause”. `SettingsViewModel.setPlayerHapticsEnabled` writes
`SecureStorage.KEY_PLAYER_HAPTICS_ENABLED` (`"player_haptics_enabled"`) via
`EncryptedSharedPreferences` `commit()`. Missing, unreadable, or
non-`toBooleanStrictOrNull()` values load as **true**. The key is in
`BackupKeys`. Settings search keywords include `haptics` and `vibration`.
`strings_settings.xml` summary is “Lists, covers, haptics”.
`PlayerHapticsPolicyTest` covers the four `enabled` combinations, one
minute cross (`0.1 → 0.5` at 180_000 ms), one same-minute pair, ends `0`
and `1`, and null `shouldFire`. It does not cover short tracks, the 0.001 /
0.999 edges, or the mapping.

ADR-0173 and `specs/ui-ux-consistency-spec.md` say player scrub/transport
only, gated by Appearance and reduce-motion, no list/nav haptics.

### Now Playing (`nowplaying`)

The full-screen player is the `nowplaying` route. `NavHost` builds
`PlayerBar` with `expanded = true` and passes `playerHapticsEnabled`.
The expanded branch is `PlayerMainBody`. The mini bar is the other
branch, shown only while that route is not current. Both are in scope.
`MiniPlayer.kt` is not the live shell (`ShellMiniPlayer` → `PlayerBar`).

| Now Playing control | Today | After this design |
|---------------------|-------|-------------------|
| Transport play/pause | `LongPress`, then `onPlayPause()` | `Confirm` when that lambda runs |
| Skip previous / skip next buttons | silent | `Confirm` when `onSkipPrev` / `onSkipNext` runs |
| Album-art swipe (`SwipeableAlbumArt` → same skip lambdas) | silent | Same `Confirm`, on `SwipeDecision.NEXT` / `PREV` only. A swipe that settles to `NONE` does not buzz |
| Seek bar, every style including empty-waveform fallback | Waveform only | Shared scrub policy |
| Lyric-line tap (`onSeekToMs`) | silent | Stays silent. Discrete seek, same class as `setProgress`, not a drag across a detent |
| Volume, shuffle, repeat, like, rating, queue rows, party, cast | silent | Stay silent |

Art swipe and the skip buttons must share one helper. Haptic only inside
`IconButton` would leave the cover swipe on this screen silent for the
same command.

Two production facts make the current constants the wrong place to “just
swap types”:

1. `ImpactLight` and `ImpactHeavy` both call `HapticFeedbackType.LongPress`.
   The UI collapsed the two kinds.
2. On Compose UI 1.9.0 that call often never reaches `View`. See below.

## Platform facts

### Which API to use

[Add haptic feedback to events](https://developer.android.com/develop/ui/views/haptics/haptic-feedback)
(opened 2026-12-04) ranks three mechanisms. The recommended one is
`View.performHapticFeedback` with `HapticFeedbackConstants`: action-oriented,
widest support, **no `VIBRATE` permission**. `VibrationEffect` predefined
constants and `VibrationEffect.Builder` need `VIBRATE`. The same page says
all haptic methods respect touch-feedback settings by default, and:

> The `performHapticFeedback` method also honors the system setting
> `HAPTIC_FEEDBACK_ENABLED`, which allows the user to potentially disable
> them for the entire system.
>
> Unlike other haptic APIs, using `HapticFeedbackConstants` with a `View`
> doesn't require the `VIBRATE` permission.
>
> When using `View` components with `HapticFeedbackConstants`, there's no
> need to evaluate specific device support, as these constants will have
> fallback behavior if necessary. The only consideration is the SDK level
> of the desired constant.

The keypress sample uses `VIRTUAL_KEY` on press and `VIRTUAL_KEY_RELEASE`
on release. The submit sample uses `CONFIRM` when the action succeeded and
`REJECT` when it failed. The page describes `CONFIRM` as a short light
vibration and `REJECT` as stronger failure feedback.

[Android haptics API reference](https://developer.android.com/develop/ui/views/haptics/haptics-apis)
says `HapticFeedbackConstants` needs no special permission, is subject to
`View.hapticFeedbackEnabled` (false disables every haptic call on that view,
including defaults), and honors the system touch-feedback setting. “There
is no need to provide fallback behavior when using `HapticFeedbackConstants`.”
The same page’s device section: a missing vibrator makes vibration calls
do nothing, so apps do not need to gate every haptic on hardware;
`Vibrator.hasVibrator()` is available when an app does need to tell a real
vibrator from a stub. Touch-feedback off is `Settings.System.HAPTIC_FEEDBACK_ENABLED`
equal to 0, for implementations that check it themselves. Playing a
`VibrationEffect` requires `VIBRATE`. One-shot and waveform vibrations are
discouraged for touch feedback (“avoid them except as a last resort”; the
principles page says prefer no haptics over buzzy haptics).

Those two “no fallback” sentences are about **device capability** once the
constant exists on that SDK. The events guide still says the SDK level of
the constant is the compatibility consideration. androidx encodes that
second part; Compose UI 1.9.0 does not (next section).

[Haptics design principles](https://developer.android.com/develop/ui/views/haptics/haptics-principles):
use the predefined `HapticFeedbackConstants` action when one fits; that
consistency is called out as an accessibility consideration. Very frequent
events (scrolling, moving a text handle) stay subtle. More important events
are stronger than a toggle or a list scroll. The same interaction gets the
same effect so users can learn the meaning. Strength can rise as a drag
reaches a target. Too much vibration is a reason users turn haptics off.

### Constants

Integers below are from
[HapticFeedbackConstants](https://developer.android.com/reference/android/view/HapticFeedbackConstants).
The rendered reference included an “Added in API level” line for
`FLAG_IGNORE_GLOBAL_SETTING` only (API 3, deprecated API 33). SDK thresholds
in the table are the substitutions in `HapticFeedbackConstantsCompat` from
**core 1.15.0** (the version `ui-android` 1.9.0 declares), not a guess from
the reference HTML. `minSdk` 26 makes the API 21 and API 23 substitutions
dead on this app; they are listed because the compat source has them.

| Constant | Value | Meaning (reference) | core 1.15.0 below its SDK |
|----------|------:|---------------------|---------------------------|
| `LONG_PRESS` | 0 | Long press that performs an action | No substitution |
| `VIRTUAL_KEY` | 1 | Pressed a virtual on-screen key | No substitution |
| `KEYBOARD_TAP` / `KEYBOARD_PRESS` | 3 | Soft / virtual keyboard key | No substitution (`KEYBOARD_PRESS` is `KEYBOARD_TAP`) |
| `CLOCK_TICK` | 4 | Pressed an hour or minute tick of a clock | API &lt; 21 → `NO_HAPTICS` |
| `CONTEXT_CLICK` | 6 | Context click | API &lt; 23 → `CLOCK_TICK` |
| `TEXT_HANDLE_MOVE` | 9 | Selection or insertion handle moved | API &lt; 27 → `NO_HAPTICS` |
| `GESTURE_END` | 13 | Finished a gesture (soft keyboard example) | API &lt; 30 → `CONTEXT_CLICK` |
| `CONFIRM` | 16 | Confirmation or successful completion | API &lt; 30 → `VIRTUAL_KEY` |
| `REJECT` | 17 | Rejection or failure | API &lt; 30 → `LONG_PRESS` |
| `TOGGLE_ON` | 21 | Switch or button toggled on | API &lt; 34 → `CONTEXT_CLICK` |
| `TOGGLE_OFF` | 22 | Switch or button toggled off | API &lt; 34 → `CLOCK_TICK` |
| `GESTURE_THRESHOLD_ACTIVATE` | 23 | Drag crossed the point where release will commit (pull-to-refresh example) | API &lt; 34 → `CONTEXT_CLICK` |
| `GESTURE_THRESHOLD_DEACTIVATE` | 24 | Drag crossed back under that threshold | API &lt; 34 → `CLOCK_TICK` |
| `SEGMENT_TICK` | 26 | Discrete choices: list items, slider points | API &lt; 34 → `CONTEXT_CLICK` |
| `SEGMENT_FREQUENT_TICK` | 27 | Many choices: clock minutes, individual percentages. Very soft. If the device cannot be that soft, it may vibrate not at all. `CLOCK_TICK` and `TEXT_HANDLE_MOVE` are named specializations | API &lt; 34 → `CLOCK_TICK` |
| `NO_HAPTICS` | -1 | Do not vibrate. The call may be skipped, or it returns false immediately. Compat comment: API &lt; 34 behaves the same | `ViewCompat` returns false and does not call the view |

`ViewCompat.performHapticFeedback(view, constant)` in core 1.15.0 runs
`getFeedbackConstantOrFallback`, returns false on `NO_HAPTICS`, otherwise
calls `view.performHapticFeedback(int)` with **no flags**.

### `performHapticFeedback` and the system setting

[View.performHapticFeedback(int)](https://developer.android.com/reference/android/view/View#performHapticFeedback(int))
says the framework already haptics some built-in actions such as long
presses, and that this call runs only if `isHapticFeedbackEnabled()` is
true. The int overload’s reference text does not document the return value
and does not mention the global setting. The two-argument overload takes
flags from `HapticFeedbackConstants` and also leaves the return
undocumented in that fetch.

The `HapticFeedbackRequest` overload does document a return: false if haptics
are disabled on the view, the view is not attached to a visible window, or
the usage is not a feedback usage; true means the request was sent, and
true can still produce no vibration “if the service decides that the
device's states do not allow for this haptic feedback (for example, the
user disabled vibrations for this usage).”

[FLAG_IGNORE_GLOBAL_SETTING](https://developer.android.com/reference/android/view/HapticFeedbackConstants)
is value 2, added in API 3, deprecated in API 33: “Starting from
`TIRAMISU` only privileged apps can ignore user settings for touch
feedback.” `FLAG_IGNORE_VIEW_SETTING` is value 1 and ignores the view flag
only.

[Settings.System.HAPTIC_FEEDBACK_ENABLED](https://developer.android.com/reference/android/provider/Settings.System#HAPTIC_FEEDBACK_ENABLED)
(`"haptic_feedback_enabled"`, boolean 1 or 0) is deprecated in API 33:
“Replaced by using `VibrationAttributes.USAGE_TOUCH` on vibrations. User
settings are applied automatically by the service and should not be
applied by individual apps.”

So the app issues the one-argument view call and stops. It does not read
the setting, and it does not pass `FLAG_IGNORE_GLOBAL_SETTING`. From API 33
the service applies touch-feedback policy. A true return is not proof that
a motor ran.

[Vibrator.hasVibrator()](https://developer.android.com/reference/android/os/Vibrator#hasVibrator())
(API 11) reports whether the hardware has a vibrator.
`VibratorManager.getDefaultVibrator()` was not opened (fetch timed out).
The haptics API guide’s check is `context.getSystemService(Vibrator.class)`
then `hasVibrator()`, and it says not to gate every effect on that check.
This app should not add a `VibratorManager` gate.

### Compose UI 1.9.0 (this BOM)

BOM mapping from the published
`compose-bom-2025.08.00.pom`: `androidx.compose.ui:ui` 1.9.0,
`foundation` 1.9.0, `material3` 1.3.2. August 2025 blog:
[What’s new in the Jetpack Compose August ’25 release](https://android-developers.googleblog.com/2025/08/whats-new-in-jetpack-compose-august-25-release.html)
says that BOM is Compose 1.9 and does not mention haptics.

[Compose UI release notes](https://developer.android.com/jetpack/androidx/releases/compose-ui),
version 1.8.0 (23 April 2025):

> Compose 1.8 supports additional types of haptic feedback: `Confirm`,
> `ContextClick`, `GestureEnd`, `GestureThresholdActivate`, `Reject`,
> `SegmentFrequentTick`, `SegmentTick`, `ToggleOn`, `ToggleOff`,
> `VirtualKey`. This is accessible via `LocalHapticFeedback` and on
> Android, this is available by default when the Vibrator API indicates
> that haptics are supported.

1.8.0-alpha06 (change I5083d) uses the same sentence and adds that **Wear**
long-clickable `Button`, `IconButton`, `TextButton`, and `Card` perform
`LONG_PRESS` when a long-click handler is set. That sentence is Wear, not
phone Material3.

1.9.0 (the BOM) has no haptic behavior note. The ViewCompat change is
**1.10.0-beta01** (22 October 2025): “Use `ViewCompat` to perform haptic
feedback constants supported at the platform level, relying on its
fallback support for newer constants. (Ib5a00).” This app is not on 1.10.

Sources opened: `ui-android-1.9.0-sources.jar`
(`PlatformHapticFeedback.android.kt`, `HapticFeedback.android.kt`,
`AndroidCompositionLocals.android.kt`) and `core-1.15.0-sources.jar`.

`ProvideAndroidCompositionLocals` does this:

```kotlin
val hapticFeedback = remember {
    if (HapticDefaults.isPremiumVibratorEnabled(context)) {
        DefaultHapticFeedback(owner.view)
    } else {
        NoHapticFeedback()
    }
}
```

`isPremiumVibratorEnabled` is true only when `SDK_INT >= 31` (`S`) **and**
`Vibrator.areAllPrimitivesSupported(PRIMITIVE_CLICK, PRIMITIVE_TICK, PRIMITIVE_THUD)`.
Otherwise `NoHapticFeedback.performHapticFeedback` returns immediately.
`LongPress` and `TextHandleMove` included. The release note’s “Vibrator API
indicates that haptics are supported” is implemented as that primitive
check, not as `hasVibrator()`.

`DefaultHapticFeedback` / `PlatformHapticFeedback` then call
`view.performHapticFeedback` with the raw platform constant. There is no
`SDK_INT` branch and no `ViewCompat` call. `HapticFeedbackType`’s Android
actual stores that same integer (`Confirm` is `HapticFeedbackConstants.CONFIRM`,
and so on). Unlisted types are not in the 1.9 `when`; the public set is
exhaustive there. `GestureThresholdDeactivate` is **not** a
`HapticFeedbackType` in 1.9.0.

| `HapticFeedbackType` (1.9.0) | Platform constant | Int | What 1.9.0 does | What `ViewCompat` 1.15.0 does on minSdk 26 |
|------------------------------|-------------------|----:|-----------------|--------------------------------------------|
| `LongPress` | `LONG_PRESS` | 0 | Raw call, if premium gate passed | `LONG_PRESS` |
| `VirtualKey` | `VIRTUAL_KEY` | 1 | Raw call, if premium gate passed | `VIRTUAL_KEY` |
| `KeyboardTap` | `KEYBOARD_TAP` | 3 | Raw call, if premium gate passed | `KEYBOARD_TAP` |
| `ContextClick` | `CONTEXT_CLICK` | 6 | Raw call, if premium gate passed | `CONTEXT_CLICK` (API 23+) |
| `TextHandleMove` | `TEXT_HANDLE_MOVE` | 9 | Raw call, if premium gate passed | API &lt; 27: no call (`NO_HAPTICS`) |
| `GestureEnd` | `GESTURE_END` | 13 | Raw call, if premium gate passed | API &lt; 30: `CONTEXT_CLICK` |
| `Confirm` | `CONFIRM` | 16 | Raw call, if premium gate passed | API &lt; 30: `VIRTUAL_KEY` |
| `Reject` | `REJECT` | 17 | Raw call, if premium gate passed | API &lt; 30: `LONG_PRESS` |
| `ToggleOn` | `TOGGLE_ON` | 21 | Raw call, if premium gate passed | API &lt; 34: `CONTEXT_CLICK` |
| `ToggleOff` | `TOGGLE_OFF` | 22 | Raw call, if premium gate passed | API &lt; 34: `CLOCK_TICK` |
| `GestureThresholdActivate` | `GESTURE_THRESHOLD_ACTIVATE` | 23 | Raw call, if premium gate passed | API &lt; 34: `CONTEXT_CLICK` |
| `SegmentTick` | `SEGMENT_TICK` | 26 | Raw call, if premium gate passed | API &lt; 34: `CONTEXT_CLICK` |
| `SegmentFrequentTick` | `SEGMENT_FREQUENT_TICK` | 27 | Raw call, if premium gate passed | API &lt; 34: `CLOCK_TICK` |

“Raw call” on an SDK that does not define the constant is the case the
events guide says to consider. 1.9.0 does not substitute. core 1.15.0 does.
A device that fails the primitive check never reaches either column:
`LocalHapticFeedback` is `NoHapticFeedback`.

`ui-test` 1.9.0 sources contain no haptic type, spy, or assertion. The
only in-tree test named in the 1.10 change is the library’s own
`androidHostTest` `HapticFeedbackTest`, which is not an app API.

### Phone Material3 and Foundation on this BOM

Docs for phone `IconButton`, `Switch`, and `Slider` do not describe haptic
calls. Sources:

- `material3-1.3.2-sources.jar`: `IconButton.kt`, `Switch.kt`, and
  `Slider.kt` have **no** `haptic` / `performHapticFeedback` match.
  `IconButton` uses `Modifier.clickable`.
- `foundation-1.9.0-sources.jar` `Clickable.kt`: the only
  `performHapticFeedback` is inside `combinedClickable`, in `onLongPress`,
  and only when `onLongClick != null` and `hapticFeedbackEnabled` (default
  **true**). It runs **after** `onLongClick` and always uses
  `HapticFeedbackType.LongPress`. A plain `clickable { }` tap does not
  haptic. Key up on a plain clickable calls `onClick()` once.

Wear Compose is the library that haptics its own buttons (release note
above). This app’s transport is not Wear.

Play/pause is a `Box` + `Modifier.clickable`, not `IconButton` and not
`combinedClickable`. Putting `Confirm` in that `onClick` does **not**
double-fire. The same is true of `IconButton(onClick = …)` for skip.
Adding `combinedClickable(onLongClick = …)` later would add a second,
`LongPress`, haptic on the long-press only. Do not do that for transport.

### Accessibility, reduce motion, WCAG

[Use accessibility features on Android](https://support.google.com/accessibility/android/answer/16323943)
puts **Remove animations** under motion sickness / photosensitivity
(“reduce various system and image transition effects”) and, separately,
under Hearing, **Vibration and haptics** (“physical feedback cues
(haptics) to ring, notification, and touch”).

[Change vibration settings](https://support.google.com/accessibility/android/answer/9078946):
Accessibility → Vibration & haptics → Use vibration & haptics, then Ring,
Notification, **Touch feedback**, Alarm. Touch feedback is not described
as following Remove animations.

[Change text & display settings](https://support.google.com/accessibility/android/answer/11183305)
was opened. The fetched body covers font, display size, color, and cursor.
It did not include a Remove-animations paragraph in the returned text; the
overview page above is the one that states the feature.

[Settings.Global.ANIMATOR_DURATION_SCALE](https://developer.android.com/reference/android/provider/Settings.Global#ANIMATOR_DURATION_SCALE)
(API 17): float, default 1, **0 ends animations immediately**.
[TRANSITION_ANIMATION_SCALE](https://developer.android.com/reference/android/provider/Settings.Global#TRANSITION_ANIMATION_SCALE)
(API 17): **0 disables window animations**. The app treats either 0 as
reduce-motion. No source opened here says the Accessibility “Remove
animations” toggle writes those two keys. What is sourced: the app reads
the keys, and those keys at 0 turn animations off.

[ValueAnimator.areAnimatorsEnabled](https://developer.android.com/reference/android/animation/ValueAnimator):
animators are on by default and can be off “if either the user sets a
Developer Option to set the animator duration scale to 0 or by Battery
Saver mode being enabled (which disables all animations).” The app does
not call `areAnimatorsEnabled`. It reads the two Global floats. A developer
option that sets animator duration scale to 0 therefore turns off player
haptics today. Whether Battery Saver writes that Global, or only affects
`areAnimatorsEnabled`, was not established.

[WCAG 2.2 Understanding SC 2.3.3 Animation from Interactions](https://www.w3.org/WAI/WCAG22/Understanding/animation-from-interactions.html)
(Level AAA), success criterion:

> Motion animation triggered by interaction can be disabled, unless the
> animation is essential to the functionality or the information being
> conveyed.

Glossary: motion animation is steps between conditions to create the
illusion of movement or a smooth transition. It “does not include changes
of color, blurring, or opacity” that do not change perceived size, shape,
or position. The criterion, intent, benefits, and examples discuss
vestibular motion. **They do not mention haptics.** This note does not
claim that no other WCAG 2.2 criterion mentions haptics; 2.3.3 is the one
that matches a reduce-motion gate, and it does not.

### Comparison label only (not a requirement)

[Playing haptics](https://developer.apple.com/design/human-interface-guidelines/playing-haptics)
was requested and the fetch returned an empty body. No Apple rule is used
below.

## Recommended design

Player surfaces only. No list rows, no navigation, no tab re-tap, no
queue-sheet drag, no vertical-yield dismiss, no notification or headset
buttons, no Android Auto session callbacks.

### One mapping, performed outside `LocalHapticFeedback`

```text
PlayerHapticsPolicy.feedbackType(kind: Kind): HapticFeedbackType
```

| Kind | `HapticFeedbackType` | Why this constant |
|------|----------------------|-------------------|
| `Selection` | `SegmentFrequentTick` | The reference’s own examples are clock minutes and percentages. core 1.15.0 falls back to `CLOCK_TICK`, the minute specialization, on API 26–33. |
| `ImpactLight` | `Confirm` | Successful transport command. The events guide uses `CONFIRM` for a completed action. Below API 30, ViewCompat plays `VIRTUAL_KEY`, the on-screen key. |
| `ImpactHeavy` | `GestureThresholdActivate` | Drag crossed a commit threshold. Below API 34, ViewCompat plays `CONTEXT_CLICK`, which is not `CLOCK_TICK`, so the end hit stays distinct from the scrub tick on minSdk 26. |

UI code must not pick a `HapticFeedbackType` itself. The test below fails
if light and heavy return the same type. Today both are `LongPress`.

Perform with one Android function: `LocalView.current` +
`ViewCompat.performHapticFeedback(view, constant)` using the platform int
for that `HapticFeedbackType` (the 1.9.0 type’s value **is** that int).
Do not also call `LocalHapticFeedback` (double fire on premium devices).
Do not pass flags.

That bypasses the 1.9.0 premium no-op and picks up core 1.15.0 SDK
substitution. It still honors `isHapticFeedbackEnabled()` and the system
touch-feedback setting, because ViewCompat’s one-argument method calls
`View.performHapticFeedback(int)`.

Do not hand-copy `getFeedbackConstantOrFallback` into the app. If the
resolved `androidx.core` moves past 1.15.0, re-read that method before
assuming the fallback column.

### Same policy on every interactive seek style

`PlayerSeekBar` passes `hapticsEnabled` into waveform **and** into
`LinearSeekTrack`. Gradient, capsule thin, apple capsule, and the empty-peak
fallback (`Waveform` → `GradientLinear`) share the minute / half / end-zone
rules. `MiniProgressStrip` stays display-only: it does not seek
(`settings_player_seek_style_sub` already says the mini strip does not
seek).

`MiniPlayer.kt` is not on the live shell path. If it is called again, its
play and skip buttons use the same transport helper. Do not leave a second
silent player.

### Play, pause, and skip

**Recommendation:** play, pause, skip previous, and skip next share
`ImpactLight` → `Confirm`, on the mini bar and the full transport, and
only when the click will call the provider.

Rejected alternative: haptic play/pause only (what ships). Skip is the same
class of control — it changes what is heard — and the principles page says
the same interaction gets the same effect. Leaving skip silent makes the
play buzz mean “this circle” rather than “transport accepted.”

Also rejected: `TOGGLE_ON` / `TOGGLE_OFF`. The click handler does not know
the resulting play state before `playPause()` returns, skip is not a
toggle, and below API 34 the two toggle constants fall back to different
effects (`CONTEXT_CLICK` vs `CLOCK_TICK`). `Confirm` is one effect for
“the command was issued.”

Shuffle and repeat stay silent. They are mode flags with a tint change,
not a new audible event. Haptics on every `IconButton` in the row is the
rejected expansion.

Fire from the `onClick` lambda (or a shared helper the lambda calls), not
from a pointer `ACTION_DOWN` beside it. Plain `clickable` key-up calls that
same lambda, so D-pad center matches touch. TalkBack activating the button
uses that click too.

Now Playing album-art swipe calls the same `onSkipNext` / `onSkipPrev`.
The helper runs when `swipeDecision` is `NEXT` or `PREV`, not on
`ACTION_DOWN` and not when the swipe settles to `NONE`. Lyric-line taps
call `onSeekToMs` and stay silent.

### Scrub tick cadence

**Recommendation:** one `Selection` per pointer event when the integer
media minute changes. If `durationMs < 60_000`, there is no minute to
cross (`position < 60_000`), so the single interior detent is the halfway
point (fraction crosses 0.5). `durationMs <= 0` stays null. If that same
event also enters the end zone, fire `ImpactHeavy` only and suppress
`Selection` for that event (stronger at the target, not two buzzes).

| Cadence | Why it loses |
|---------|----------------|
| Minute grid with no short-track clause (today) | A track under 60s never ticks. A 60_000 ms track ticks only if a sample lands on exactly 60_000 ms (`0.999 * 60_000 = 59_940`, minute index still 0). |
| Fixed short quantum (for example 5 s) | A long item becomes hundreds of ticks. The principles page treats that as the case that makes people disable haptics. A clip shorter than the quantum goes silent, which is the bug this rule is supposed to fix. |
| Spatial steps (every N px) | `FineScrubMath.sensitivity` scales **time** down to 0.05 as the finger pulls down, and does not scale pixels. Spatial ticks would not slow down in fine scrub, and they change with width and density. |
| `SegmentTick` instead of `SegmentFrequentTick` | `SEGMENT_TICK` is the sparse slider/list constant. Its pre-34 fallback is `CONTEXT_CLICK`, heavier than a clock tick. `SEGMENT_FREQUENT_TICK` names minutes and falls back to `CLOCK_TICK`. |
| One haptic per crossed minute inside a single pointer event | A flick from 0 to 1 on a 180_000 ms item crosses minutes 0→3. Firing three times in one callback stacks buzzes. `SEGMENT_FREQUENT_TICK` is allowed to play nothing when the device cannot be soft; a burst makes that worse. One tick per event keeps the “you crossed a detent” meaning and drops the count. |

`TextHandleMove` is the wrong specialization: the constant is a text
handle, and core 1.15.0 turns it into `NO_HAPTICS` below API 27, so API 26
would be silent even after leaving the premium gate.

### End zone: during the drag, on entry

**Recommendation:** `ImpactHeavy` when the drag **enters** the zone
(`fraction <= 0.001` or `>= 0.999`), once per entry. Not on finger-up. Not
again while the finger stays inside. Not when the gesture starts inside
the zone (tap on the current end, or a scrub that begins at the end and
moves inward).

`GESTURE_THRESHOLD_ACTIVATE` is “motion has just passed the threshold.”
A tap is not that motion. A release haptic (today’s `LongPress`) fires
late, uses the long-press constant, and fires for a finger that was
already at the end.

Rejected: `GestureThresholdDeactivate` on the way out. Compose UI 1.9.0
has no such `HapticFeedbackType`. The platform constant’s pre-34 fallback
is `CLOCK_TICK`, the same fallback as the scrub tick, so on API 26–33 the
“left the end” buzz would not be a different signal. Leaving the zone is
silent; minute or halfway ticks still apply once the finger is outside.

Coerce the fraction into `0..1` inside `boundaryKind` before the compare.
The current function does not, so a caller that passes `-0.1` or `1.5`
looks like an end hit. `0.001` and `0.999` are inside (`<=` and `>=`).
`0.002` and `0.998` are outside.

### Reduce motion: split it

**Recommendation:** stop passing `LocalReduceMotion` into the haptic
policy. Keep it on the player’s tweens.

Accessibility Help documents Remove animations and Touch feedback as
different settings. WCAG 2.3.3 is about motion animation and does not
mention haptics. `Settings.System.HAPTIC_FEEDBACK_ENABLED` is deprecated
specifically so apps do not re-apply touch policy themselves; animator
scale is not that policy. The developer option that sets animator duration
scale to 0 would keep silencing haptics if the ADR gate stays, which is
not a haptic preference.

This revises one sentence of ADR-0173 and the spec line “Gate: Appearance
+ reduce-motion.” The Appearance toggle remains the app gate. No list/nav
haptics, that part stays.

Because the gate is dropped, the setting subtitle must **not** say haptics
follow Remove animations. If a later change keeps the gate, the subtitle
has to say so in the same string the user reads. The current subtitle does
not, and it is already wrong: non-waveform scrubbers and skip are silent,
and reduce-motion hides the toggle’s effect.

### Hardware, permission, system setting

- Do not request `VIBRATE`. Stay on `View` / `ViewCompat`.
- Do not pass `FLAG_IGNORE_GLOBAL_SETTING` or `FLAG_IGNORE_VIEW_SETTING`.
- `View.performHapticFeedback` follows system touch feedback. The policy
  does not read the setting to mute.
- Read `HAPTIC_FEEDBACK_ENABLED` only for the Appearance explanation
  below. `0` means touch feedback is off. A missing key or a failed read
  means “unknown”: save the toggle and show no dialog. The
  [haptics API guide](https://developer.android.com/develop/ui/views/haptics/haptics-apis)
  (updated 2026-10-26) still names this key for “has the user disabled
  touch haptics.” The API 33 deprecation says apps must not re-apply the
  mute; the service does that for `USAGE_TOUCH`.
- Remove `hasVibrator` from `PlayerHapticsPolicy.enabled`. The hardcoded
  `true` makes `enabled(true, false, false) == false` a test of a path
  production never runs. A `VibratorManager` check is the wrong
  replacement: the guide says not to gate view haptics on hardware, and
  Compose 1.9.0’s real silent path is the primitive check, not
  `hasVibrator()`. After the ViewCompat switch, no motor means the
  platform call does nothing.

### Settings

Stay on Appearance → Chrome & feedback.

| Item | Contract |
|------|----------|
| Title | `settings_player_haptics` → “Player haptics” |
| Subtitle | `settings_player_haptics_sub` → “Scrub ticks, and a short confirmation on play, pause, and skip.” |
| Summary | Keep `settings_summary_appearance` (“Lists, covers, haptics”) |
| Keywords | Keep `haptics`, `vibration`. Add `scrub` and `touch feedback` |
| Default | ON |
| System touch feedback off, user turns this on | Save ON. Dialog: player haptics follow the system Touch feedback switch, which is off. Button opens `Settings.ACTION_SOUND_SETTINGS` when `resolveActivity` is non-null. The public Settings reference has no vibration-settings action. Dismiss leaves the app toggle on |
| System touch feedback off, toggle already on | No dialog on screen entry. Subtitle adds that system Touch feedback is off, so this switch currently has no effect |
| System touch feedback unknown | No dialog, no extra subtitle |
| Preview buzz | None. No primary source requires one. A buzz every time the row is composed is the “gratuitous” case the principles page warns against |

The subtitle matches the actions that will vibrate. It does not mention
reduce-motion, because that no longer applies.

### Double-fire

Confirmed from foundation 1.9.0 and material3 1.3.2 sources, not from a
doc (the phone component docs are silent):

- Plain `clickable` does not call `performHapticFeedback`.
- `combinedClickable` calls it only for a long-press that has `onLongClick`,
  and only as `LongPress`.
- Material3 `IconButton`, `Switch`, and `Slider` do not call it.

Play/pause adding `Confirm` inside `clickable`’s lambda does not
double-fire. Skip adding `Confirm` inside `IconButton`’s `onClick` does
not double-fire. Do not also call `LocalHapticFeedback`.

## Edge-case matrix

“Command issued” means the click lambda calls `playPause`, `skipPrev`, or
`skipNext`. Today those methods always delegate to the provider. The
haptic is tied to issuing the call, not to a later audible result (Cast
buffering, remote latency).

| Condition | Expected haptic | Why |
|-----------|-----------------|-----|
| Appearance toggle off | None | App gate. `shouldFire` false for every kind |
| System touch feedback off, toggle on | None from the motor | `View.performHapticFeedback(int)` honors the setting. The policy does not mute a second time. Turning the app switch on while the key is `0` saves ON and shows the settings dialog |
| Remove animations on, or animator/transition scale 0, toggle on | Scrub and transport still fire | Split from reduce-motion. Those settings are documented as motion, not as touch feedback. Player tweens still collapse |
| No vibrator, or primitives missing | No motor motion; the call is still allowed | Platform no-op. Do not use the 1.9.0 `NoHapticFeedback` path, which drops `LongPress` on non-premium hardware too |
| `duration <= 0` | No scrub haptic. Play/pause/skip still `Confirm` if issued | Seek UI is not composed. `minuteCrossingKind` is null. Live/radio uses this path |
| Live/radio (`duration` not `> 0`) | Same as `duration <= 0` | `PlayerBar` comment and `if (duration > 0)` |
| Waveform peaks empty | Same scrub policy as gradient | `resolveEffectiveSeekStyle` → `GradientLinear`, and that track must take `hapticsEnabled` |
| Seek style gradient, capsule thin, or apple capsule | Same scrub policy as waveform | One policy. Today only waveform is wired |
| TalkBack `setProgress` | No scrub tick, no end-zone haptic | Not a drag across a detent. The action seeks. No platform doc requires a haptic on this accessibility action |
| TalkBack or D-pad activates play/pause or skip | One `Confirm` | Same `onClick` as touch. Plain `clickable` key-up calls `onClick` once |
| D-pad on the seek track | None | No key seek handler. Do not add one in this pass |
| `shouldYieldVertical` true | No end-zone haptic after the yield. Ticks already emitted stay | The gesture stopped seeking and must not dismiss-buzz (nav). `AXIS_LOCK_THRESHOLD_PX` is 140 |
| Buffering, play/pause still enabled | `Confirm`, then `playPause()` | The spinner replaces the icon; the `Box` stays `clickable`. The provider still accepts the call |
| Cast connected, phone UI | Local `Confirm` / scrub haptics | The Compose controls are on the phone. The Cast device is not a vibrator target. `isCasting` does not disable the buttons |
| Android Auto | None from this toggle | Playback is `MediaLibrarySession` in `MediaService`. There is no Compose player on the head unit |
| Notification, headset, Bluetooth media buttons | None from this toggle | Those are session commands, not the Compose click |
| Party guest, play not allowed | No `Confirm` on a client that does not issue play | Web `canControl` is false unless `guestsCanControlPlayback` (`sessionStore.ts`). That UI is not the Android player. The Android host always calls `provider.playPause()`, so a host tap does `Confirm` |
| Now Playing album-art swipe commits next or previous | One `Confirm` | Same skip lambdas as the transport buttons. Fires on `SwipeDecision`, not on finger-down |
| Now Playing album-art swipe cancelled or below threshold | None | `SwipeDecision.NONE` does not call skip |
| Now Playing lyric-line tap | None | `onSeekToMs` seeks. It is not a scrub detent |
| Now Playing volume, shuffle, repeat, like, rating, queue | None | Not scrub or transport |
| Finger already in the end zone and taps the end | Seek, no `ImpactHeavy` | No threshold crossing |
| Scrub starts in the end zone and moves inward | No `ImpactHeavy`. `Selection` if a minute or halfway detent is crossed | Did not enter the zone |
| Several minutes crossed in one pointer event | One `Selection`, not one per minute | 180_000 ms, fraction `0 → 1` is minute index 0→3, one kind |
| Same event enters the end zone and crosses a minute | `ImpactHeavy` only | One stronger signal at the target |
| Fraction exactly `0.001` or `0.999` | Inside the zone | `<=` and `>=` |
| Fraction `0.002` or `0.998` | Outside the zone | |
| Process death | Toggle restored | `commit()` on encrypted prefs; init uses `toBooleanStrictOrNull() ?: true`. Absent, failed read, `"yes"`, or `"1"` load ON. `"false"` stays off. Backup includes the key |

## Settings contract

| | |
|--|--|
| Key | `SecureStorage.KEY_PLAYER_HAPTICS_ENABLED` = `"player_haptics_enabled"` |
| Default | `true` when the key is missing, unreadable, or not the strict boolean literal |
| Write | `setPlayerHapticsEnabled` updates state and `storage.put` (`commit`) |
| Read | `SettingsViewModel` init |
| Backup | `BackupKeys` includes the key |
| Copy | String resources above. Placement stays Appearance |
| The toggle turns off | Scrub ticks and transport `Confirm` on the Compose player (mini and full) |
| The toggle does not control | System touch feedback (`USAGE_TOUCH` / legacy `HAPTIC_FEEDBACK_ENABLED`); `View.hapticFeedbackEnabled`; notification, headset, and Bluetooth media buttons; Android Auto / `MediaLibrarySession`; the Cast receiver; the web party guest SPA; list and navigation clicks; shuffle and repeat; the non-seeking mini progress strip |

## Test plan

Style matches `PlayerHapticsPolicyTest` and `SettingsViewModelTest`:
JUnit4, `` `backtick names` ``, `org.junit.Assert`. No device.

### `PlayerHapticsPolicyTest.kt`

Drop `hasVibrator` and `reduceMotion` from `enabled` / `shouldFire` once
the split lands. Replace `` `enabled requires appearance vibrator and not reduce motion` ``
with `` `enabled follows the appearance toggle only` ``:
`enabled(true)` true, `enabled(false)` false.

Keep and extend the numeric cases:

| Test name | Inputs | Expect |
|-----------|--------|--------|
| `` `minute crossing fires selection` `` | `0.1 → 0.5`, `180_000` | `Selection` (18_000 ms minute 0, 90_000 ms minute 1) |
| `` `same minute no tick` `` | `0.1 → 0.2`, `180_000` | null (18_000 and 36_000, both minute 0) |
| `` `multi minute jump fires one selection` `` | `0 → 1`, `180_000` | `Selection` once (index 0→3, not a count) |
| `` `sixty second track ticks only on the exact minute` `` | `0.9 → 0.999`, `60_000` | null (`59_940` ms still minute 0) |
| `` `sixty second track end crosses a minute` `` | `0.9 → 1`, `60_000` | `Selection` (54_000 → 60_000) |
| `` `short track halfway fires selection` `` | `0.4 → 0.6`, `45_000` | `Selection` |
| `` `short track below halfway is silent` `` | `0.1 → 0.4`, `45_000` | null |
| `` `short track full drag fires one selection` `` | `0 → 1`, `45_000` | `Selection` |
| `` `non positive duration has no tick` `` | `0 → 1` at `0` and at `-1` | null |
| `` `boundary heavy at ends` `` | `0`, `0.001`, `0.999`, `1` | `ImpactHeavy` |
| `` `boundary just outside the zone is null` `` | `0.002`, `0.998`, `0.5` | null |
| `` `boundary coerces out of range fractions` `` | `-0.1`, `1.5` after the coerce change | `ImpactHeavy` (they clamp to 0 and 1) |
| `` `staying inside the zone does not re-enter` `` | previous `0`, next `0.0005` | no new `ImpactHeavy` (entry helper, not the release helper) |
| `` `tap that starts in the zone is not an entry` `` | previous already `<= 0.001`, next still inside | null entry |
| `` `end zone suppresses the tick on the same event` `` | minute change and zone entry together | `ImpactHeavy`, not `Selection` |
| `` `shouldFire false when kind null` `` | toggle on, kind null | false |
| `` `shouldFire false when toggle off` `` | toggle off, `Selection` | false |
| `` `impact light and impact heavy do not share a haptic type` `` | `feedbackType(ImpactLight)`, `feedbackType(ImpactHeavy)` | not equal |
| `` `selection confirm and threshold map to distinct types` `` | the three kinds | `SegmentFrequentTick`, `Confirm`, `GestureThresholdActivate` |

`playPauseKind()` and the skip helper both return `ImpactLight`.

### `SettingsViewModelTest.kt`

Same shape as `` `playback notifications default to enabled` `` and
`` `stored hide nav labels pref is restored on init` ``:

- `` `player haptics default to enabled` `` — fresh storage, `state.playerHapticsEnabled` true.
- `` `setPlayerHapticsEnabled false persists to storage` `` — state false, `verify { storage.put(KEY_PLAYER_HAPTICS_ENABLED, "false") }`.
- `` `setPlayerHapticsEnabled true persists to storage` `` — `"true"`.
- `` `stored player haptics pref is restored on init` `` — `get` returns `"false"`, new ViewModel, state false.
- `` `invalid player haptics pref defaults to true on init` `` — `get` returns `"yes"`, state true.

### What a unit test cannot see

No public spy in `ui-test` 1.9.0. `View.performHapticFeedback` returning
true does not mean a motor ran (`HapticFeedbackRequest` docs). Do not add
a device test whose assertion is “the phone vibrated.”

Smallest check that is not a unit test, once, by hand:

1. API 34 phone, touch feedback on, toggle on. Waveform and gradient both
   tick at a minute. Play and skip feel the same, and both feel different
   from the tick. Toggle off silences all of them. Touch feedback off
   silences them with the toggle still on.
2. An emulator or device that fails `areAllPrimitivesSupported(CLICK, TICK, THUD)`,
   or API 26–30. Play/pause still vibrates. If it does not, the call is
   still `LocalHapticFeedback`.

TalkBack `setProgress`, Android Auto, and a Cast session are the same
manual pass: slider adjust and the head unit do not buzz; the phone’s own
play button still does while casting.

## Discarded alternatives

| Alternative | Why not |
|-------------|---------|
| Keep `LocalHapticFeedback` and only change the type | 1.9.0 no-ops the whole local unless click, tick, and thud primitives exist, and it does not apply SDK fallbacks. 1.10’s ViewCompat switch is not in this BOM |
| `VibrationEffect` / one-shot / `VIBRATE` | Events guide: view constants are the wide, permission-free path. Principles: buzzy one-shots are worse than silence for touch |
| `FLAG_IGNORE_GLOBAL_SETTING`, or muting in the policy from `HAPTIC_FEEDBACK_ENABLED` | Flag is privileged-only since API 33. The deprecation says the service applies touch policy. The read is only for the Appearance dialog and subtitle |
| `hasVibrator = true` or a new `VibratorManager` gate | The boolean is a lie. The guide says not to gate view haptics on hardware. The silent bug is the primitive check, which `hasVibrator()` would not fix |
| Keep the reduce-motion gate | Motion and touch feedback are separate user settings. WCAG 2.3.3 does not mention haptics. Animator scale 0 is also a developer option. Keeping it requires the subtitle to say haptics die with animations; splitting does not |
| `LongPress` for play and for the end zone | Wrong action (this is not a long press). Collapses light and heavy. Foundation already uses `LongPress` for `combinedClickable` long-press |
| `TextHandleMove` for the scrub | Text-handle action. Becomes `NO_HAPTICS` below API 27 |
| `SegmentTick` for the scrub | Sparse-slider constant. Pre-34 fallback is `CONTEXT_CLICK`, heavier than `CLOCK_TICK` |
| Percent steps, 5 s quanta, or pixel steps | Too dense on long items, or silent on short ones, or blind to fine-scrub time scaling |
| N ticks when one event crosses N minutes | Stacks in one frame |
| End haptic on finger-up | Late, and it fires when the finger started at the end |
| `GESTURE_THRESHOLD_DEACTIVATE` on the way out | Not a 1.9.0 `HapticFeedbackType`. Pre-34 fallback matches the scrub tick |
| `TOGGLE_ON` / `TOGGLE_OFF` for play/pause | Resulting state is not known at the call, and the pre-34 fallbacks differ from each other |
| Skip stays silent | Same transport class as play/pause |
| Haptics on shuffle, repeat, lists, nav, notification buttons, Android Auto | Outside player scrub/transport. Session callbacks would buzz the phone for hardware buttons |
| Settings preview vibration | No platform source asks for one |
| Swap the seek UI for Material3 `Slider` to “get slider haptics” | `Slider.kt` in material3 1.3.2 does not call `performHapticFeedback` |

## References opened

- https://developer.android.com/develop/ui/views/haptics/haptics-apis
- https://developer.android.com/develop/ui/views/haptics
- https://developer.android.com/develop/ui/views/haptics/haptic-feedback
- https://developer.android.com/develop/ui/views/haptics/haptics-principles
- https://developer.android.com/reference/android/view/HapticFeedbackConstants
- https://developer.android.com/reference/android/view/View#performHapticFeedback(int)
- https://developer.android.com/reference/android/provider/Settings.System#HAPTIC_FEEDBACK_ENABLED
- https://developer.android.com/reference/android/provider/Settings.Global#ANIMATOR_DURATION_SCALE
- https://developer.android.com/reference/android/animation/ValueAnimator
- https://developer.android.com/reference/android/os/Vibrator#hasVibrator()
- https://developer.android.com/jetpack/androidx/releases/compose-ui
- https://android-developers.googleblog.com/2025/08/whats-new-in-jetpack-compose-august-25-release.html
- https://dl.google.com/dl/android/maven2/androidx/compose/compose-bom/2025.08.00/compose-bom-2025.08.00.pom
- `ui-android-1.9.0-sources.jar` (PlatformHapticFeedback, HapticFeedback.android.kt, AndroidCompositionLocals)
- `foundation-1.9.0-sources.jar` (`Clickable.kt`)
- `material3-1.3.2-sources.jar` (`IconButton.kt`, `Switch.kt`, `Slider.kt`)
- `ui-test-1.9.0-sources.jar` (no haptic API)
- `core-1.15.0-sources.jar` (`HapticFeedbackConstantsCompat.java`, `ViewCompat.performHapticFeedback`)
- https://cs.android.com/androidx/platform/frameworks/support/+/androidx-main:compose/ui/ui/src/androidMain/kotlin/androidx/compose/ui/hapticfeedback/PlatformHapticFeedback.android.kt (current main; newer than 1.9.0; uses ViewCompat)
- https://raw.githubusercontent.com/androidx/androidx/androidx-main/core/core/src/main/java/androidx/core/view/HapticFeedbackConstantsCompat.java
- https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/view/HapticFeedbackConstants.java
- https://support.google.com/accessibility/android/answer/16323943
- https://support.google.com/accessibility/android/answer/9078946
- https://support.google.com/accessibility/android/answer/11183305
- https://www.w3.org/WAI/WCAG22/Understanding/animation-from-interactions.html

Not opened, so not used: https://developer.apple.com/design/human-interface-guidelines/playing-haptics
(empty body) and https://developer.android.com/reference/android/os/VibratorManager#getDefaultVibrator()
(timed out). https://developer.android.com/reference/kotlin/androidx/compose/ui/hapticfeedback/HapticFeedbackType
timed out; the 1.9.0 sources jar is the mapping cited above. The first fetch
of the `View.performHapticFeedback` anchor timed out; the retry is the page
cited.
