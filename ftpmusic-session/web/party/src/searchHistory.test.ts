import { describe, expect, it, beforeEach } from 'vitest'
import {
  SEARCH_HISTORY_KEY,
  isSearchDepthState,
  pushSearchDepth,
  replaceSearchResults,
  shouldHandleSearchPopstate,
} from './searchHistory'

function installMockHistory() {
  let state: unknown = {}
  const hist = {
    get state() {
      return state
    },
    pushState(next: unknown) {
      state = next
    },
    replaceState(next: unknown) {
      state = next
    },
  }
  Object.defineProperty(globalThis, 'history', {
    configurable: true,
    writable: true,
    value: hist,
  })
  return hist
}

describe('searchHistory', () => {
  beforeEach(() => {
    installMockHistory()
  })

  it('isSearchDepthState detects artist/album markers', () => {
    expect(isSearchDepthState({ [SEARCH_HISTORY_KEY]: 'artist' })).toBe(true)
    expect(isSearchDepthState({ [SEARCH_HISTORY_KEY]: 'album' })).toBe(true)
    expect(isSearchDepthState({ [SEARCH_HISTORY_KEY]: 'results' })).toBe(false)
    expect(isSearchDepthState(null)).toBe(false)
    expect(isSearchDepthState({})).toBe(false)
  })

  it('pushSearchDepth writes history state', () => {
    pushSearchDepth('artist')
    expect(isSearchDepthState(history.state)).toBe(true)
    expect((history.state as { partySearchDepth: string }).partySearchDepth).toBe('artist')
  })

  it('replaceSearchResults clears depth marker', () => {
    pushSearchDepth('album')
    replaceSearchResults()
    expect(isSearchDepthState(history.state)).toBe(false)
  })

  it('shouldHandleSearchPopstate ignores results view', () => {
    expect(shouldHandleSearchPopstate({ [SEARCH_HISTORY_KEY]: 'artist' }, 'results')).toBe(false)
    expect(shouldHandleSearchPopstate(null, 'results')).toBe(false)
  })

  it('shouldHandleSearchPopstate handles depth views', () => {
    expect(shouldHandleSearchPopstate({ [SEARCH_HISTORY_KEY]: 'album' }, 'album')).toBe(true)
    expect(shouldHandleSearchPopstate(null, 'artist')).toBe(true)
    expect(shouldHandleSearchPopstate({}, 'album')).toBe(true)
  })
})
