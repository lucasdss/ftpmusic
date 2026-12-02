import { describe, expect, it, beforeEach } from 'vitest'
import {
  SEARCH_HISTORY_KEY,
  flattenSearchDepth,
  getSearchDepthCount,
  isFlatteningSearchDepth,
  isSearchDepthState,
  noteSearchDepthPop,
  pushSearchDepth,
  replaceSearchResults,
  resetSearchDepthTracking,
  shouldHandleSearchPopstate,
} from './searchHistory'

function installMockHistory() {
  const stack: unknown[] = [{}]
  let index = 0
  const hist = {
    get state() {
      return stack[index]
    },
    pushState(next: unknown) {
      stack.splice(index + 1)
      stack.push(next)
      index = stack.length - 1
    },
    replaceState(next: unknown) {
      stack[index] = next
    },
    go(delta: number) {
      index = Math.max(0, Math.min(stack.length - 1, index + delta))
    },
    back() {
      this.go(-1)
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
    resetSearchDepthTracking()
    installMockHistory()
  })

  it('isSearchDepthState detects artist/album markers', () => {
    expect(isSearchDepthState({ [SEARCH_HISTORY_KEY]: 'artist' })).toBe(true)
    expect(isSearchDepthState({ [SEARCH_HISTORY_KEY]: 'album' })).toBe(true)
    expect(isSearchDepthState({ [SEARCH_HISTORY_KEY]: 'results' })).toBe(false)
    expect(isSearchDepthState(null)).toBe(false)
    expect(isSearchDepthState({})).toBe(false)
  })

  it('pushSearchDepth writes history state and increments depth', () => {
    pushSearchDepth('artist')
    expect(isSearchDepthState(history.state)).toBe(true)
    expect((history.state as { partySearchDepth: string }).partySearchDepth).toBe('artist')
    expect(getSearchDepthCount()).toBe(1)
  })

  it('replaceSearchResults clears depth marker', () => {
    pushSearchDepth('album')
    replaceSearchResults()
    expect(isSearchDepthState(history.state)).toBe(false)
  })

  it('flattenSearchDepth pops orphaned artist→album entries on query reset', async () => {
    const base = history.state
    pushSearchDepth('artist')
    pushSearchDepth('album')
    expect(getSearchDepthCount()).toBe(2)
    flattenSearchDepth()
    expect(getSearchDepthCount()).toBe(0)
    expect(isFlatteningSearchDepth()).toBe(true)
    await Promise.resolve()
    expect(isFlatteningSearchDepth()).toBe(false)
    expect(history.state).toEqual(base)
    expect(isSearchDepthState(history.state)).toBe(false)
  })

  it('noteSearchDepthPop decrements without clearing marker', () => {
    pushSearchDepth('artist')
    noteSearchDepthPop()
    expect(getSearchDepthCount()).toBe(0)
  })

  it('shouldHandleSearchPopstate ignores results view and flatten', async () => {
    expect(shouldHandleSearchPopstate({ [SEARCH_HISTORY_KEY]: 'artist' }, 'results')).toBe(false)
    expect(shouldHandleSearchPopstate(null, 'results')).toBe(false)
    pushSearchDepth('artist')
    flattenSearchDepth()
    expect(isFlatteningSearchDepth()).toBe(true)
    expect(shouldHandleSearchPopstate({ [SEARCH_HISTORY_KEY]: 'artist' }, 'artist')).toBe(false)
    await Promise.resolve()
    expect(isFlatteningSearchDepth()).toBe(false)
  })

  it('shouldHandleSearchPopstate handles depth views', () => {
    expect(shouldHandleSearchPopstate({ [SEARCH_HISTORY_KEY]: 'album' }, 'album')).toBe(true)
    expect(shouldHandleSearchPopstate(null, 'artist')).toBe(true)
    expect(shouldHandleSearchPopstate({}, 'album')).toBe(true)
  })
})
