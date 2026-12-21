# Play release 2.10.1

**versionCode:** 53 · **versionName:** 2.10.1 · **Room:** 76

Play Console recommendation cut after 2.10.0. Ship signed AAB to **Closed Testing**
first. Safe to upgrade from 2.10.0 / 2.9.1 (Room stays 76).

## Play Console (“What’s new”)

Reuse 2.10.0 user-facing notes, or paste:

```
• Edge-to-edge system bars use the modern WindowCompat path (Android 15+), with resource shrinking enabled for a leaner install.
```

Character count: keep under 500 when pasting.

## Why this release

- Migrate `MainActivity` from `androidx.activity.enableEdgeToEdge()` to
  `WindowCompat.enableEdgeToEdge(window)` (`androidx.core:core-ktx:1.17.0`).
  The activity helper still called deprecated `Window.setStatusBarColor` /
  `setNavigationBarColor` (Play flagged R8 names `d.o.b` / `d.q.b`).
- Light system-bar icons for always-dark app chrome; disable nav-bar contrast
  scrim so the bottom `NavigationBar` reaches the edge.
- `android:windowSoftInputMode="adjustResize"` on `MainActivity` for IME insets.
- Release `isShrinkResources = true` (Play R8 recommendation).
- AGP remains 8.9.1: Play’s “upgrade to AGP 9.0+” is deferred (AGP 9 is a
  breaking migration; core 1.20 would also force compileSdk 37).

## Build / upload

```bash
cd /Users/lucasdss/workspace/ftpmusic-oss
rm -rf compose/app/.cxx compose/app/build/intermediates/cxx
make bundle-release
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
```

Upload to Play Console Closed Testing. Release name: **2.10.1**.

## Accepted follow-ups

- AGP 9.x upgrade (Play R8 recommendation) — separate migration; requires
  Upgrade Assistant / built-in Kotlin DSL work.
- Compose may still reference `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`
  internally (Play `V.l.x`); library-owned, not removable from app code.
