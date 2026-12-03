# Spec: Party Mode UI/UX polish (app + SPA)

## Goal

Improve host and guest Party Mode UX under time pressure: always-on mini chrome,
unified host hub, scannable suggestions, quieter/clearer guest feedback.

## App (host)

1. Mini player shows live mode chip + pending suggestion badge while party active.
2. Live host sheets unified in `PartyHubSheet` tabs: Invite | People | Suggestions | History.
3. Suggestion inbox reopenable with pending=0; cards use cover + Play now + overflow.
4. Resolve CAS failure toasts; busy disables actions.
5. Live banner invite hit target separate from End (destructive); queue sheet mirrors invite/badge.
6. Queue rows show `Added by {name}` when party `queuedBy` present.
7. Mode picker uses `selectableGroup` + polite live region for selected hint.

## SPA (guest)

1. Join shell shows “Looking up party…” until resolve completes.
2. Suggestion resolve toasts use action copy (Playing now / Queued next / Added / Declined).
3. Host End requires confirm dialog.
4. Guest “Your suggestions” strip on Now (Listen along) after list/resync.
5. Queue-updated toast suppressed briefly after suggestion resolve toast.
6. Search idle empty prompt; album fetch errors surfaced.
7. Bottom nav `role=tablist`; People/End dialogs `aria-modal` + Escape.

## Out of scope

Kick/permissions, BLE invite, App.tsx split, protocol/CAS changes.
