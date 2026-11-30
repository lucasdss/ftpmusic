# ADR 0172 — Cast button Wi‑Fi / Ethernet visibility

Date: 2026-11-30
Status: Accepted
Related: ADR-0123, ADR-0165, specs/cast-button-wifi-visibility-spec.md

## Context

ADR-0123 / ADR-0165 made the Cast button **always visible** so the picker could
open under passive-only discovery (zero devices). That also showed the icon on
cellular and offline Home chrome, where Cast discovery/control is not useful
(Cast SDK is same-LAN).

## Decision

1. **Visibility gate (Option 2):** show Cast when
   `NetworkTransportPolicy.isWifiOrEthernet` **or** casting **or** connecting.
2. **Discovery policy unchanged:** passive by default; `ACTIVE_SCAN` while
   picker open / force-scan; zero devices on LAN still show the button.
3. **Reactive transport:** `NetworkPolicyState.wifiOrEthernet` is a
   `StateFlow` so leaving Wi‑Fi recomposes `CastButton` and the dialog host.
4. **Picker:** auto-dismiss when visibility drops.

Supersedes the “Cast button always visible” clause of ADR-0123 / ADR-0165 for
**visibility only**. Battery / ACTIVE_SCAN decisions in those ADRs remain.

## Consequences

- Cellular / airplane Home no longer shows a dead Cast affordance.
- Active Cast after leaving Wi‑Fi still exposes disconnect.
- Tests that asserted always-visible must use the Option 2 matrix.
