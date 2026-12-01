# Plan: Party Mode picker UI

Status: Active  
Date: 2026-12-01  
Spec: [`party-mode-picker-ui-spec.md`](party-mode-picker-ui-spec.md)

## Approach

1. LiteLLM script generates two square WebPs into `drawable-nodpi/`.
2. Extract `PartyModeConfirmDialog` composable with local `selectedMode`,
   image cards, sliding highlight, Start/Cancel styling.
3. Replace NavHost AlertDialog mode TextButtons with the new dialog.
4. Unit-test selection → `onStart(mode)` mapping.

## Plan challenge mitigations

| Failure mode | Mitigation |
|---|---|
| Tall dialog clips on small screens | Art ≤120.dp; one hint; scrollable Column if needed |
| Grey art still looks “active” | Greyscale + Dimmed border; BrandTeal ring + slight scale only on selected |
| Wrong mode after Start (immutable) | Select-then-Start; default HostSpeaker; selected hint before confirm |
| Missing/failed drawable | Surface2 placeholder + label; Start still works |
| Rapid double-Start | Disable Start while `partyStarting`; existing VM gate |

## Files

- `scripts/generate-party-mode-art.py`
- `compose/app/src/main/res/drawable-nodpi/party_mode_*.webp`
- `compose/.../ui/player/PartyModeConfirmDialog.kt`
- `compose/.../ui/NavHost.kt` (wire)
- `compose/app/src/test/.../PartyModeConfirmSelectionTest.kt`
