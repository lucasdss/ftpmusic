# Spec: Local equalizer (Symfonium-class trajectory)

Research: [docs/REPLAYGAIN_LOUDNESS_RESEARCH.md](../docs/REPLAYGAIN_LOUDNESS_RESEARCH.md),
[docs/EQ_MARKET_RESEARCH.md](../docs/EQ_MARKET_RESEARCH.md).

## Goals

1. Local-only Media3 `AudioProcessor` GEQ on ExoPlayer.
2. **Global active curve** always applies until a more specific output profile exists.
3. **Named presets** (save / load / delete) — library only; Load writes into the
   current output (or global).
4. **Per-output profiles** (Symfonium): phone speaker / wired / BT / USB keys;
   route change loads that profile; unknown → global default.
5. Keep EQ separate from ReplayGain loudness.
6. Entry: Now Playing → Equalizer.
7. **Preset-first sheet:** built-in presets via dropdown with themed custom icons
   and a richer description; band sliders live under an **Advanced** expander.

## Non-goals (this cut)

- Custom Daily Mix / Genre EQ binds (deferred).
- Cast / UPnP / party web EQ.
- PEQ / AutoEQ (EQ-2 / EQ-3).
- Vertical faders / curve sparkline.
- Late Night / Loudness / Small Speakers / Bass·Treble Reducer presets.
- Raster/PNG preset art (icons are monochrome tintable vectors only).
- Long-press tooltips, clip-warning banner, Bass Boost strength dial, Virtualizer.
- System-EQ redirect (YouTube Music / Spotify Android pattern).

## Resolution

```text
1. If current output has a saved profile → use it
2. Else → global / default profile
```

## Built-in presets (12)

Bands: 31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz; gain ±12 dB.
Curves: Apple/Evermusic reference (see research doc). Applying a built-in
preset turns EQ **on**.

| Preset | Intent |
| --- | --- |
| Flat | Neutral / reset |
| Bass Boost | More low-end punch |
| Treble Boost | More sparkle / air |
| Vocal | Voices forward |
| Pop | Mid clarity |
| Rock | V-ish punch |
| Jazz | Warm lows, airy highs |
| Classical | Clear highs, restrained mud |
| Dance | Strong kick / sub |
| Hip-Hop | Bass-forward |
| Electronic | Sub + air |
| Acoustic | Warm, natural lift |

## Sheet chrome

```text
Title → Output → Equalizer on
→ Preset dropdown (custom icon + name; Custom when no match)
→ Richer description (~2 sentences; hidden for Custom)
→ Advanced (collapsed): Overall level, Bass·Mids·Treble, 10 bands,
  named save/load/delete
```

- Preset icons: shared 24dp monochrome `ImageVector` family; tint via
  `LocalFtpColors.primary` (selected / closed field) and `onSurfaceVariant`
  (menu idle). Survives Classic/Noir without per-theme bitmaps.
- Band labels (inside Advanced): `Hz · role` plus dB; a11y includes role.
- Preamp label: **Overall level** (+ dB).

## Band meaning

| Hz | Role |
| --- | --- |
| 31 | Sub-bass |
| 62 | Bass |
| 125 | Low bass |
| 250 | Low-mid |
| 500 | Mid |
| 1k | High-mid |
| 2k | Upper-mid |
| 4k | Presence |
| 8k | Brilliance |
| 16k | Air |

## Persistence

SharedPreferences `ftpmusic_equalizer`: legacy flat keys + JSON maps for
`output_profiles_json` and `named_presets_json`.

## Edge cases

| Case | Behavior |
| --- | --- |
| Unknown output | Load global default (flat if never seeded) |
| Same output callback | No-op (do not clobber in-flight edits) |
| Named preset Load | Writes into the active output profile |
| Built-in preset Apply | Writes curve + enables EQ |
| Cast | Processor still installed on local Exo; remote path unaffected |
| Curve edited off preset | Dropdown shows Custom; description clears |

## Success

User picks a named built-in from the dropdown, sees icon + description, and
hears a clearer shape without opening Advanced. Fine-tune stays one expand away.
Edits persist per output; named user presets save/load/delete; curve switches
when plugging in headphones — without Mix×Output matrix complexity.
