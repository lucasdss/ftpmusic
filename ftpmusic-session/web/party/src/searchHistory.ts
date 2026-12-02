/** History key for Search artist/album drill-in (not primary tabs). */
export const SEARCH_HISTORY_KEY = 'partySearchDepth'

export type SearchDepthKind = 'artist' | 'album'

export type SearchHistoryState = {
  [SEARCH_HISTORY_KEY]: SearchDepthKind
}

let depthCount = 0
let flattening = false

/** Test/reset helper — not used by production UI. */
export function resetSearchDepthTracking(): void {
  depthCount = 0
  flattening = false
}

export function getSearchDepthCount(): number {
  return depthCount
}

export function isFlatteningSearchDepth(): boolean {
  return flattening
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
  depthCount += 1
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
 * Drop orphaned artist/album History entries after a query reset.
 * Uses history.go(-n) then clears the marker; popstate handlers must no-op while flattening.
 */
export function flattenSearchDepth(url?: string): void {
  const h = hist()
  if (!h) return
  const n = depthCount
  depthCount = 0
  if (n > 0 && typeof h.go === 'function') {
    flattening = true
    h.go(-n)
    Promise.resolve().then(() => {
      replaceSearchResults(url)
      flattening = false
    })
    return
  }
  replaceSearchResults(url)
}

/** Call when a single depth level was unwound via Back / in-pane ←. */
export function noteSearchDepthPop(): void {
  if (depthCount > 0) depthCount -= 1
}

/**
 * Whether popstate should run Search goBack().
 * Ignore when already at results so join URL Back is not trapped.
 * Ignore while flattenSearchDepth is draining the stack.
 */
export function shouldHandleSearchPopstate(
  state: unknown,
  viewKind: 'results' | 'artist' | 'album',
): boolean {
  if (flattening) return false
  if (viewKind === 'results') return false
  // Prefer explicit depth marker; also allow bare back from depth without marker
  // (e.g. user navigated with in-pane Back then system Back once).
  if (isSearchDepthState(state)) return true
  return viewKind === 'artist' || viewKind === 'album'
}
