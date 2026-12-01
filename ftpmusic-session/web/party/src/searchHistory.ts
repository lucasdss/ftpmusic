/** History key for Search artist/album drill-in (not primary tabs). */
export const SEARCH_HISTORY_KEY = 'partySearchDepth'

export type SearchDepthKind = 'artist' | 'album'

export type SearchHistoryState = {
  [SEARCH_HISTORY_KEY]: SearchDepthKind
}

export function isSearchDepthState(state: unknown): state is SearchHistoryState {
  if (!state || typeof state !== 'object') return false
  const kind = (state as SearchHistoryState)[SEARCH_HISTORY_KEY]
  return kind === 'artist' || kind === 'album'
}

function hist(): History | undefined {
  const h = (globalThis as { history?: History }).history
  return h
}

/** Push a Search depth entry so system Back can unwind artist/album. */
export function pushSearchDepth(kind: SearchDepthKind, url?: string): void {
  const h = hist()
  if (!h || typeof h.pushState !== 'function') return
  h.pushState({ [SEARCH_HISTORY_KEY]: kind } satisfies SearchHistoryState, '', url)
}

/** Reset depth marker when returning to results (new query / goBack to results). */
export function replaceSearchResults(url?: string): void {
  const h = hist()
  if (!h || typeof h.replaceState !== 'function') return
  const prev = h.state && typeof h.state === 'object' ? { ...(h.state as object) } : {}
  const next = { ...prev } as Record<string, unknown>
  delete next[SEARCH_HISTORY_KEY]
  h.replaceState(next, '', url)
}

/**
 * Whether popstate should run Search goBack().
 * Ignore when already at results so join URL Back is not trapped.
 */
export function shouldHandleSearchPopstate(
  state: unknown,
  viewKind: 'results' | 'artist' | 'album',
): boolean {
  if (viewKind === 'results') return false
  // Prefer explicit depth marker; also allow bare back from depth without marker
  // (e.g. user navigated with in-pane Back then system Back once).
  if (isSearchDepthState(state)) return true
  return viewKind === 'artist' || viewKind === 'album'
}
