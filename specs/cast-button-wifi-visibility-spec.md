# Spec: Cast button Wi‑Fi / Ethernet visibility

## Goal

Hide the Cast affordance when the phone cannot usefully discover or control
Cast receivers (cellular / offline / airplane), while keeping the icon during
an active or in-flight Cast session so the user can disconnect.

## Contracts

### Visibility (Option 2)

`CastButton` / `CastButtonState.isButtonVisible` is true iff:

1. Active network is **Wi‑Fi or Ethernet with `NET_CAPABILITY_INTERNET`**
   (`NetworkTransportPolicy.isWifiOrEthernet`), **or**
2. `CastButtonState.isCasting == true`, **or**
3. `CastButtonState.connectingDeviceName != null` (connect in flight).

Zero discovered devices on Wi‑Fi/Ethernet still show the button so the picker
can open and request `ACTIVE_SCAN` (passive discovery unchanged — ADR-0123 /
ADR-0165 discovery flags).

### Transport reactivity

- `NetworkPolicyState.wifiOrEthernet` updates from the existing
  `NetworkCallback` path (`ConnectivityNetworkWatcher` /
  `ServerReachabilityMonitor`) and must drive Compose recomposition
  (StateFlow → `collectAsState` in `CastButton` / dialog host).
- Optimistic default remains `true` until the first probe (same as today).

### Picker dismiss

When visibility becomes false while `showDialog` is true: close the picker and
invoke `onConnectCancelled` (clear connecting timeout / connecting name).

### Out of scope

- Cast control over cellular / remote networks (not supported by Cast SDK path).
- Changing MediaRouter passive vs ACTIVE_SCAN policy.
- Web Jam / party remote control plane.

## Plan challenge (failure modes)

1. **Stale `wifiOrEthernet` → icon stuck on cellular** — mitigated by StateFlow
   updated on `onAvailable` / `onLost` / `onCapabilitiesChanged` / reconcile.
2. **Casting then leave Wi‑Fi → no disconnect affordance** — mitigated by
   casting / connecting exception keeping the icon.
3. **Picker open on Wi‑Fi, then switch to cellular** — mitigated by auto-dismiss
   when `isButtonVisible` becomes false.
4. **Background NetworkCallback thread writing Compose Snapshot** — mitigated by
   `MutableStateFlow` (not `mutableStateOf`) for transport.

## Validation

- Unit tests: visibility matrix (wifi / cellular × idle / casting / connecting);
  picker dismiss when hidden.
- `./gradlew :app:assembleDebug` +
  `:app:testDebugUnitTest --tests '…CastButtonStateTest'` (and related).
