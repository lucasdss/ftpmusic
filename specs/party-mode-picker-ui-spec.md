# Spec: Party Mode picker UI (select → Start)

Status: Active  
Date: 2026-12-01  
Related: ADR-0174,
[`party-listen-along-spec.md`](party-listen-along-spec.md),
[`party-mode-picker-ui-plan.md`](party-mode-picker-ui-plan.md)

## Problem

Start Party confirm dialog starts a mode immediately on TextButton tap.
Hosts need a clearer **select-then-confirm** picker: visual mode cards,
sliding highlight, Start (green) / Cancel (light red), and branded art
(colorful when selected, greyscale when not).

## Contract (locked)

1. **Select then Start.** Mode cards / sliding highlight only change
   `selectedMode`. Party create runs only on **Start**.
2. **Default selection.** `PartyListeningMode.HostSpeaker` when dialog opens.
3. **Modes unchanged.** Still `host_speaker` | `listen_along` (ADR-0174);
   immutable after create.
4. **Art.** Two bundled colorful WebPs
   (`party_mode_listen_along`, `party_mode_host_speaker`). Unselected card
   uses Compose saturation-0 ColorFilter (+ muted alpha). No grey asset files.
5. **Actions.** Start = `StatusOk` filled button; Cancel = light
   `DestructiveRed` text button. Cancel / dismiss never starts.
6. **Starting gate.** Start disabled while `partyStarting` (or equivalent).
7. **A11y.** Mode row is a radio group; selected hint announced; Start/Cancel
   use existing string resources.

## Non-goals

- Mid-session mode switch
- On-device / in-app image generation
- SPA guest UI changes

## Acceptance

- Host can select Listen along or Shared speaker, see color vs grey art,
  then Start or Cancel.
- Start passes the selected `PartyListeningMode` into existing
  `confirmStartParty`.
- Dialog fits small phones: ~94% window width (`usePlatformDefaultWidth = false`),
  landscape art slot **5:4** (width-driven), single selected hint, scrollable body.
