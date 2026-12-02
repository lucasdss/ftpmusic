# BT autoplay tip + persisted crumbs — behavior report

**Date:** 2026-12-02  
**Related:** ADR-0154, ADR-0119

## Problem

Share dumps often showed `btResumeEvents=(empty)` after a car connect because
crumbs lived only in process memory. Users also missed the opt-in Path B toggle.

## Behavior

1. **Persisted crumbs** — each `BtResumeEvents.record` appends to SecureStorage
   (`KEY_BT_RESUME_EVENTS`, cap 20). Application bind hydrates on cold start.
2. **Share header** — `btResume enabled=… mode=… allowlistN=… ignoreRemoteStop=…
   tipShown=…` then `btResumeEvents=N` (or `(empty)`).
3. **One-shot tip** — when autoplay is OFF and tip not yet shown, a dialog offers
   Open Bluetooth settings / Not now after first home (setup) or first A2DP
   connect (`tip_pending` crumb). Either action sets `KEY_BT_AUTOPLAY_TIP_SHOWN`.
   Enabling autoplay in Settings also marks the tip shown.

## Non-goals

No change to Path B default (still OFF), SELECTED/ANY policy, or play-after-seat.