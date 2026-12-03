# Follow-up: serialize host CAS apply with SSE apply

Status: **Shipped in 2.3.2**  
Date: 2026-12-03  
Parent: [`party-transport-mobile-and-reorder-spec.md`](party-transport-mobile-and-reorder-spec.md) C6b  
Prior baseline: host-immediate apply after CAS Ok (unlocked vs SSE)

## What shipped

[`PartyPlaybackNode.applyHostCasSession`](../compose/app/src/main/java/com/lucasdss/ftpmusic/app/party/PartyPlaybackNode.kt)
now acquires the same `applyMutex` as `applySession` on IO, hops to Main only
for Dual/player mutations, and re-checks
[`PartyApplyPolicy.shouldApplyHostCasSession`](../compose/app/src/main/java/com/lucasdss/ftpmusic/app/party/PartyApplyPolicy.kt)
after the wait (latest-wins).

[`PartyHostCommander.localTransportApplier`](../compose/app/src/main/java/com/lucasdss/ftpmusic/app/party/PartyHostCommander.kt)
is suspend and no longer forces a Main hop before the node apply.

## Acceptance

- [x] Host transport apply and SSE apply never interleave Dual/player mutations
- [x] No Main-thread wait on `applyMutex`
- [x] Stale host apply after wait is dropped (latest revision wins)
- [x] Unit test: concurrent same-rev host+SSE → single apply (`PartyApplyMutexPolicyTest`)
- [x] Unit test: host pause after newer skip → only skip applied

## Residual notes

NP ≤~300ms when mutex uncontended remains a field smoke item (Closed Testing).
Transport-lane jump during heavy queue rebuild is not required for this cut.
