import { describe, expect, it } from 'vitest'
import { queueIdentityKey, shouldToastQueueChange } from './queueChangeToast'

describe('queueChangeToast', () => {
  it('builds identity key', () => {
    expect(queueIdentityKey([{ entryId: 'e1', trackId: 't1', queuedBy: 'h' }])).toBe('e1:t1')
    expect(queueIdentityKey([])).toBe('')
  })

  it('skips first observation then toasts on change', () => {
    const first = shouldToastQueueChange(null, 'e1:t1')
    expect(first.toast).toBe(false)
    expect(first.nextPrev).toBe('e1:t1')

    const same = shouldToastQueueChange(first.nextPrev, 'e1:t1')
    expect(same.toast).toBe(false)

    const changed = shouldToastQueueChange(same.nextPrev, 'e1:t1,e2:t2')
    expect(changed.toast).toBe(true)
    expect(changed.nextPrev).toBe('e1:t1,e2:t2')
  })

  it('suppresses toast while suggestion resolve window is open', () => {
    const suppressed = shouldToastQueueChange('a', 'b', 1000, 1500)
    expect(suppressed.toast).toBe(false)
    expect(suppressed.nextPrev).toBe('b')

    const after = shouldToastQueueChange('a', 'b', 1600, 1500)
    expect(after.toast).toBe(true)
  })
})
