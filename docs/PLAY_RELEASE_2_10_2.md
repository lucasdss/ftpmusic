# Play release 2.10.2

**versionCode:** 54 · **versionName:** 2.10.2 · **Room:** 76

Toolchain cut after 2.10.1: Android Gradle Plugin 9.5 + related Play R8
recommendation. Ship signed AAB to **Closed Testing** first. Safe to upgrade
from 2.10.1 / 2.10.0 / 2.9.1 (Room stays 76; targetSdk stays 36).

## Play Console (“What’s new”)

Reuse 2.10.0/2.10.1 user-facing notes, or paste:

```
• Build toolchain updated to Android Gradle Plugin 9 for Play’s current packaging recommendations (same app features as 2.10.1).
```

Character count: keep under 500 when pasting.

## Why this release

- AGP **9.5.0** + Gradle **9.6.0**; migrate to AGP built-in Kotlin (remove
  `org.jetbrains.kotlin.android`); Kotlin Compose/serialization plugins **2.2.10**.
- KSP **2.3.16**, Hilt **2.60.1**, Baseline Profile plugin **1.5.0**.
- `android.kotlinOptions` → `kotlin.compilerOptions`; Jetifier off (AndroidX-only).
- `compileSdk` **37** + `androidx.core:core-ktx:1.20.0` (WindowCompat edge-to-edge
  path retained); **targetSdk remains 36** (ADR-0153).
- Test harness: ViewModel clear reflection updated for lifecycle-viewmodel 2.10
  (`clear$lifecycle_viewmodel`).
- Room remains 76; minify + shrinkResources retained from 2.10.1; 16 KB native
  page-size flags retained.

## Build / upload

```bash
cd /Users/lucasdss/workspace/ftpmusic-oss
rm -rf compose/app/.cxx compose/app/build/intermediates/cxx
make bundle-release
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
```

Upload to Play Console Closed Testing. Release name: **2.10.2**.

## Accepted follow-ups

- Compose may still reference `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`
  internally (Play library-owned warning); not removable from app code.
- Room 2.8+ / BundledSQLiteDriver when migrations dual-override is ready.
