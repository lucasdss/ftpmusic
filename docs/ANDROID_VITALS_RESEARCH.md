# Android Vitals — research findings for FTP Music

Date: 2026-11-30  
Status: Research + Console ops runbook (no speculative app code changes)  
App under review: FTP Music **2.2.0** (`versionCode` 38)  
Related: [PLAY_POLICY_2026_10_29_COMPLIANCE.md](PLAY_POLICY_2026_10_29_COMPLIANCE.md),
[adr/0018-play-store-release-pipeline-and-remote-import-base-path.md](adr/0018-play-store-release-pipeline-and-remote-import-base-path.md),
[adr/0048-in-app-diagnostics-export.md](adr/0048-in-app-diagnostics-export.md),
[adr/0165-battery-background-best-practices.md](adr/0165-battery-background-best-practices.md),
[BATTERY_BACKGROUND_BEHAVIOR_REPORT.md](BATTERY_BACKGROUND_BEHAVIOR_REPORT.md)

## Verdict

**No mandatory app change is required just to use Android Vitals.** Play collects
stability, battery, rendering, startup, memory, and DEX signals from
Play-installed, opted-in devices and shows them in Play Console. Improving
scores means monitoring Console → fixing the largest crash/ANR/wake-lock/memory
clusters. This repo already addresses many score drivers; third-party crash
SDKs are intentionally deferred and are **not** what powers Vitals.

Primary sources:

- [Android vitals](https://developer.android.com/google/play/vitals) (updated 2026-10-19)
- [Play Console technical quality requirements](https://support.google.com/googleplay/android-developer/answer/17492799)
- [Crashes (Android vitals)](https://developer.android.com/google/play/vitals/crash)
- [ANRs (Android vitals)](https://developer.android.com/google/play/vitals/anr)

## What Android Vitals is

```mermaid
flowchart LR
  Device[Opted_in_Play_device] -->|system_metrics| Play[Play_backend]
  Play --> Console[Android_vitals_dashboard]
  Play --> API[Developer_Reporting_API]
  Dev[You] -->|fix_top_clusters| App[FTP_Music_code]
  App -->|new_AAB| Play
```

- Device OS tracks quality when the user shares diagnostics; **not** an in-app
  analytics SDK.
- Dashboard + optional
  [Developer Reporting API](https://developer.android.com/google/play/developer-reporting);
  Android Studio App Quality Insights can surface the same crash/ANR clusters.
- Rates are **per daily active user** (differs from Crashlytics session rates).
- Assessment window: **last 28 days**; “emerging issues” after ~7 days leave
  ~21 days to act before full bad-behavior pressure.

## Core metrics that affect Play visibility

| Metric | Bad-behavior bar (overall) | Relevance to this app |
|--------|----------------------------|------------------------|
| User-perceived crash rate | ≥ **1.09%** DAU (8% per phone model) | Crashes while Activity or FGS is up (media playback FGS counts) |
| User-perceived ANR rate | ≥ **0.47%** DAU (8% per phone model) | Mainly input-dispatch timeouts |
| Excessive partial wake locks | ≥ **5%** DAU | `WAKE_LOCK` + media/WifiLock paths |
| Memory / bitmap memory | RAM-tier thresholds | Media + artwork; visibility impact from **Feb 2027** |
| DEX optimization | Apps with >10 MB DEX need ≥**25%** opt/obfuscate/shrink each | Already on R8 minify + optimize rules |

Exceeding thresholds can reduce discoverability and may show store-listing
warnings.

## How Vitals helps improve this app

1. **Prioritize real pain:** Fix crash/ANR clusters with the most affected users
   first (overall, then bad device models).
2. **Catch system-level events SDKs miss:** Pre-SDK crashes, some ANRs, wake
   locks, LMKs, permission denials, slow sessions.
3. **Battery / FGS hygiene signal:** Excessive wake locks and related battery
   vitals validate or refute work in
   [BATTERY_BACKGROUND_BEHAVIOR_REPORT.md](BATTERY_BACKGROUND_BEHAVIOR_REPORT.md)
   and ADR-0165.
4. **Feb 2027 readiness:** Record memory P90 / bitmap / DEX % after each AAB.
5. **Process:** Console email alerts + emerging-issue triage beat reactive
   “users complain” loops.

## Is an app change necessary?

### Not required to *see* Vitals

- Upload a Play AAB and wait for opted-in usage.
- Upload **R8 mapping** in Console (or via Play App Signing pipeline) for
  readable Java/Kotlin stacks.
- Release already sets `ndk.debugSymbolLevel = "SYMBOL_TABLE"` in
  `compose/app/build.gradle.kts` (ADR-0018) for native stacks.
- **No** Firebase Crashlytics / Performance / Sentry needed for the Vitals
  dashboard (ADRs 0048/0060 keep those out of scope; in-app diagnostic share
  covers OSS support).

### Already helping scores (no net-new “enable Vitals” work)

- R8 minify + `proguard-android-optimize.txt` → DEX optimization path for Feb 2027.
- Baseline Profiles + ProfileInstaller + macrobenchmark frame timing (local QA only).
- FGS contracts (`mediaPlayback`, `dataSync`), WorkManager battery constraints,
  ProcessLifecycleOwner sync health, WifiLock acquire/release discipline.

### Change app code only when Console shows problems

See [Evidence-gated triage map](#evidence-gated-triage-map) below. Do **not**
preemptively add monitoring SDKs or speculative rewrites “for Vitals.”

---

## Console ops 1 — 28-day baseline recording

**Owner:** Play Console operator (credentials not available in agent environment).  
**When:** After each production / open-testing AAB that has ≥~7 days of opted-in
traffic; refresh at least every release cut before Feb 2027 memory/DEX enforcement.

### Steps

1. Open [Play Console](https://play.google.com/console) → FTP Music →
   **Quality → Android vitals** (or **Monitor and improve → Android vitals**).
2. Set range to **Last 28 days**.
3. Record the metrics into the table below (copy a new dated row per snapshot).
4. Confirm R8 **deobfuscation file** is associated with the uploaded version
   (App bundle explorer / Deobfuscation files).
5. Optionally open Android Studio → **App Quality Insights** for the same
   crash/ANR clusters.

### Baseline log (fill from Console)

| Snapshot date | App version / versionCode | User-perceived crash % | User-perceived ANR % | Excessive partial wake locks % | Memory note (worst RAM tier vs bar) | Bitmap memory note | DEX opt / obfuscate / shrink % | Passes bars? | Operator |
|---------------|---------------------------|------------------------|----------------------|--------------------------------|-------------------------------------|--------------------|--------------------------------|--------------|----------|
| _pending — next AAB with enough DAU_ | 2.2.0 / 38 | | | | | | | | |

**Pass criteria (overall):**

- Crash &lt; 1.09%
- ANR &lt; 0.47%
- Excessive partial wake locks &lt; 5%
- Memory / bitmap under RAM-tier tables in
  [Android vitals](https://developer.android.com/google/play/vitals)
- If DEX &gt; 10 MB: each of optimization, obfuscation, shrinking ≥ 25%

**Current in-repo readiness (not a Console measurement):**

| Control | Status |
|---------|--------|
| R8 minify | On (`isMinifyEnabled = true`) |
| Optimize rules | `proguard-android-optimize.txt` + `proguard-rules.pro` |
| Native symbols | `ndk.debugSymbolLevel = "SYMBOL_TABLE"` |
| Crashlytics / Sentry | Out of scope by ADR |
| Live Console numbers | **Not yet recorded** — template above |

---

## Console ops 2 — Email alerts for emerging issues

**Owner:** Play Console operator.  
**Goal:** Get notified when crash/ANR issues persist &gt;7 days so there are ~21
days left inside the 28-day window to fix before bad-behavior pressure sticks.

### Steps (Play Console)

1. Play Console → FTP Music → **Settings** (gear) or account **Users and permissions**
   as needed for notification preferences.
2. Open **Quality → Android vitals** (or **Errors / Crashes & ANRs**).
3. Enable **email alerts** / notifications for:
   - Emerging crash issues
   - Emerging ANR issues
   - Bad behavior / threshold warnings when offered
4. Confirm the alert destination is the release owner’s email (and any backup).
5. Optional: subscribe via
   [Play Developer Reporting API](https://developer.android.com/google/play/developer-reporting)
   if automating later — not required for this cut.

### Alert checklist status

| Item | Status |
|------|--------|
| Documented enable steps | Done (this section) |
| Alerts toggled in Console | **Human Console action** — check box in [PLAY_POLICY_2026_10_29_COMPLIANCE.md](PLAY_POLICY_2026_10_29_COMPLIANCE.md) |
| Reporting API automation | Deferred |

---

## Evidence-gated triage map

**Decision (2026-11-30):** No Console snapshot in-repo shows exceeded bad-behavior
thresholds. Therefore **no production code change** is opened for Vitals in this
cut. If a future baseline row fails a bar, triage in this order:

| Vital signal | Likely hotspot in this codebase | First investigation docs / code |
|--------------|----------------------------------|----------------------------------|
| User-perceived crash | BT autoplay / FGS start denials API 31+ | `BtAutoplayStarter.kt`, `MainActivity.kt`, `LibrarySyncService.kt`; `docs/BT_CONNECT_AUTOPLAY_MARKET_BEHAVIOR_REPORT.md` |
| User-perceived crash | Warm FGS destroy races | `docs/PLAY_WARM_FGS_DESTROY_BEHAVIOR_REPORT.md`, ADR-0019 |
| User-perceived ANR | `MediaService` `runBlocking` restore/teardown | `MediaService.kt` (cast/local restore, teardown); ADR-0065 / ADR-0066 |
| User-perceived ANR / slow sessions | Large-library scroll / DB | `Daos.kt` `ORDER BY RANDOM()`; scroll ADRs 0096–0107; post-2.1.7 review N4 |
| Excessive partial wake locks | WifiLock during metadata drain; media wake locks | `MetadataSyncWorker.kt`; ADR-0165; battery behavior report |
| Memory / bitmap (Feb 2027) | Artwork decode / Coil caches during FGS playback | Cover art paths; bitmap vitals vs 200 MB service/background bars |
| DEX optimization | Already R8 — if Console &lt;25% | Re-check minify/mapping upload; only then consider shrinkResources |

### Fix gate

1. Baseline row shows fail **or** emerging issue alert fires for ≥7 days.
2. Identify top cluster by affected users in Console.
3. Reproduce / confirm against in-app diagnostics export if needed.
4. Ship smallest fix; re-measure after next AAB’s 28-day window moves.

### Explicit non-goals (unless product asks)

- Add Crashlytics / Sentry / Firebase Performance.
- Add JankStats / StrictMode for Play Vitals (local QA only if desired).
- Speculative removal of all `runBlocking` / `ORDER BY RANDOM()` without a
  Console cluster pointing at them.

---

## Recommended ongoing process

1. After each Play upload: wait for traffic → fill [Baseline log](#baseline-log-fill-from-console).
2. Keep email alerts on ([Console ops 2](#console-ops-2--email-alerts-for-emerging-issues)).
3. Tick the human checklist in
   [PLAY_POLICY_2026_10_29_COMPLIANCE.md](PLAY_POLICY_2026_10_29_COMPLIANCE.md).
4. Open app fixes **only** when the [fix gate](#fix-gate) passes.
