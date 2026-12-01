# Plan: Party SPA mobile nav fluidity (Option 2)

Status: Active  
Date: 2026-12-01  
Spec: [`party-spa-mobile-nav-fluidity-spec.md`](party-spa-mobile-nav-fluidity-spec.md)

## Steps

1. Add ADR-0176 documenting mini-player chrome + Search History scope.
2. Extract `searchHistory.ts` helpers (`pushSearchDepth`, `replaceSearchResults`,
   `isSearchDepthState`) with unit tests.
3. Replace `.sticky-transport` + bare `TransportBar` with `MiniPlayer`:
   art/meta + Mode A transport / Mode B status; thin display-only progress line.
4. Keep `SearchPane` mounted while joined; hide on mobile when `tab !== 'search'`.
5. Wire Search drill-in to History API; `popstate` → `goBack()`.
6. CSS: `--mini-player-h` / `--bottom-nav-h`; shell + toast offsets; Mode B class.
7. Unit tests + `npm test` in `ftpmusic-session/web/party`.

## Plan challenge

| Failure | Mitigation |
|---------|------------|
| History pollution / Back trap on join URL | Push only on artist/album enter; replaceState on results reset; ignore popstate when already `results` |
| Mini height eats Now art | Cap mini content ~56–64px; Mode B compact (no transport buttons); CSS vars for padding |
| Search keep-alive re-fetches on every paint | Mount-with-hide; search effect keyed on `q`/`sessionId` only |
| Mode B guests expect skip on mini | Never render prev/next in Mode B; status copy + tap → Now for unlock |

## Files

- `ftpmusic-session/web/party/src/App.tsx`
- `ftpmusic-session/web/party/src/App.css`
- `ftpmusic-session/web/party/src/searchHistory.ts` (+ tests)
- `ftpmusic-session/web/party/src/ProgressBar.tsx` (compact/mini line)
- `docs/adr/0176-party-spa-mini-player-chrome.md`
