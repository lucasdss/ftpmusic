import { beforeEach, describe, expect, it } from 'vitest'
import { randomGuestDisplayName, suggestedGuestDisplayName } from './guestDisplayName'

describe('randomGuestDisplayName', () => {
  it('returns Adjective Noun', () => {
    const name = randomGuestDisplayName()
    expect(name).toMatch(/^[A-Z][a-z]+ [A-Z][a-z]+$/)
  })

  it('produces non-empty variety over several draws', () => {
    const set = new Set(Array.from({ length: 40 }, () => randomGuestDisplayName()))
    expect(set.size).toBeGreaterThan(1)
  })
})

describe('suggestedGuestDisplayName', () => {
  beforeEach(() => {
    sessionStorage.clear()
  })

  it('is empty and stores nothing when there is no join code', () => {
    expect(suggestedGuestDisplayName('')).toBe('')
    expect(suggestedGuestDisplayName('   ')).toBe('')
    expect(sessionStorage.length).toBe(0)
  })

  it('is stable for the same join code', () => {
    const a = suggestedGuestDisplayName('aabbccddee')
    const b = suggestedGuestDisplayName('aabbccddee')
    expect(a).toBe(b)
    expect(a.length).toBeGreaterThan(0)
  })

  it('can differ across join codes', () => {
    // Force distinct draws until different or give up after many codes
    const names = new Set(
      Array.from({ length: 20 }, (_, i) => suggestedGuestDisplayName(`code${i}`)),
    )
    expect(names.size).toBeGreaterThan(1)
  })
})
