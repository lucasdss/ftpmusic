# Uno-Reverse: EQ meaning + presets

Isolated auditor scorecard (2026-12-17) against the accepted plan.
Implementation already shipped the plan’s 12-preset + meaning chrome cut;
further auditor prunes below are **recorded, not applied**, unless product
asks to shrink again.

## 1. Executive inversion summary

- **Proposed complexity:** Additive slice on shipped GEQ (9 new curves, 12
  chips, band roles, zone row, tip, 12 blurbs, Overall level rename).
- **Auditor verdict:** Prune further within the plan (stacked education +
  genre cardinality past 90/10).
- **Shipped vs auditor MVP:** Shipped full accepted plan (12 + tip + zone +
  roles + blurb). Auditor’s 10% MVP would drop to 6 chips and a11y-only roles.

## 2. Cut list

| Item | Auditor | Disposition |
| --- | --- | --- |
| Late Night / Loudness / tooltips / clip / vertical GEQ / AutoEQ | Cut | **Applied** (never shipped) |
| Selected-preset subtitle | Cut as duplicate of chip + ear | **Kept** (plan hero for beginners) |
| Bass · Mids · Treble zone row | Cut as third glossary | **Kept** (plan highest-ROI meaning) |
| Visible per-band roles | Prefer a11y-only or zone-only | **Kept** visible (plan: Hz · role) |
| Title tip | Cut as static FAQ | **Kept** (one line; plan) |
| Jazz…Acoustic (6 genre) | Cut to Flat/Bass/Treble/Vocal/Pop/Rock | **Kept** (plan market core set) |
| Fractional Apple dB + Bass/Treble replace | Preserve legacy Bass/Treble literals | **Accepted risk** — Bass/Treble now Apple/Evermusic; named “Boost” |
| Dual curve tables (research + spec) | Single source | **Accepted** dual docs; code enum is source of truth |
| Per-preset `when` in Compose | Collapse to labelRes on enum | **Deferred** (follow-up cleanup) |

## 3. Collapsed primitives (follow-up only)

Optional later: `BuiltinPreset(id, labelRes, blurbRes, preamp, bands)` array
driving chips; one visible meaning primitive if tip+zone+roles feel crowded.

## 4. Minimalist reference design (auditor — not shipped)

```text
6 chips: Flat, Bass Boost, Treble Boost, Vocal, Pop, Rock
Overall level rename; Hz · dB on screen; roles a11y-only
No tip / zone / blurb
```

## 5. Chesterton boundary

**Retained:** Media3 GEQ, per-output + same-output no-op, named presets,
`matchesPreset` / `CURVE_EPS`, applyPreset enables EQ, EQ≠ReplayGain,
horizontal sliders, no system-EQ redirect.

**Risks accepted with ship:**

- Silent Bass/Treble curve change for upgraders (fence preferred legacy
  literals; plan chose Apple/Evermusic + rename to Boost).
- 12-chip `FlowRow` wrap on narrow portrait — sheet already scrolls.
