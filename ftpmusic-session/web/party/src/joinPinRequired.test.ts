import { describe, expect, it } from 'vitest'
import { joinErrorRequiresPin } from './joinPinRequired'

describe('joinErrorRequiresPin', () => {
  it('requires PIN only for invalid pin', () => {
    expect(joinErrorRequiresPin('invalid pin')).toBe(true)
    expect(joinErrorRequiresPin('Invalid PIN')).toBe(true)
  })

  it('does not require PIN for other 403 bodies', () => {
    expect(joinErrorRequiresPin('party is full')).toBe(false)
    expect(joinErrorRequiresPin('server is full')).toBe(false)
    expect(joinErrorRequiresPin('invalid join code')).toBe(false)
    expect(joinErrorRequiresPin('forbidden')).toBe(false)
  })
})
