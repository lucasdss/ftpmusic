import { describe, expect, it } from 'vitest'
import { busySetterForScope, transportControlsEnabled } from './partyControlBusy'

describe('transportControlsEnabled', () => {
  it('stays enabled while only queueBusy would be set (queue idle args)', () => {
    // queueBusy is intentionally not an input — transport ignores it.
    expect(transportControlsEnabled(false, false)).toBe(true)
  })

  it('disables when transport mutation is in flight', () => {
    expect(transportControlsEnabled(true, false)).toBe(false)
  })

  it('disables when playback node is offline', () => {
    expect(transportControlsEnabled(false, true)).toBe(false)
  })
})

describe('busySetterForScope', () => {
  it('maps queue vs transport scopes to distinct busy flags', () => {
    expect(busySetterForScope('queue')).toBe('queueBusy')
    expect(busySetterForScope('transport')).toBe('transportBusy')
  })
})
