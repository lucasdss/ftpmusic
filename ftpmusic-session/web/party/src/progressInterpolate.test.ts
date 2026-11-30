import { describe, expect, it } from 'vitest'
import { interpolatePosition } from './progressInterpolate'

describe('interpolatePosition', () => {
  it('advances while playing and freezes when paused', () => {
    expect(interpolatePosition(1000, 0, 500, true)).toBe(1500)
    expect(interpolatePosition(1000, 0, 500, false)).toBe(1000)
  })

  it('clamps to duration', () => {
    expect(interpolatePosition(9000, 0, 5000, true, 10_000)).toBe(10_000)
  })
})
