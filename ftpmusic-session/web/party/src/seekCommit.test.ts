import { describe, expect, it } from 'vitest'
import { commitSeekMs } from './seekCommit'

describe('commitSeekMs', () => {
  it('keeps a short seek and clamps the ends', () => {
    expect(commitSeekMs(1500, 180_000, null, 'e1')).toBe(1500)
    expect(commitSeekMs(-20, 180_000, 'e1', 'e1')).toBe(0)
    expect(commitSeekMs(999_999, 5_000, 'e1', 'e1')).toBe(5_000)
  })

  it('drops the commit when the entry changed mid-drag', () => {
    expect(commitSeekMs(4_000, 180_000, 'e1', 'e2')).toBeNull()
    expect(commitSeekMs(4_000, 0, null, 'e1')).toBeNull()
  })
})
