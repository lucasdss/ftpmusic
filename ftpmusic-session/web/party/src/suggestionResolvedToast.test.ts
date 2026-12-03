import { describe, expect, it } from 'vitest'
import { suggestionResolvedToast } from './api'

describe('suggestionResolvedToast', () => {
  it('maps resolve actions to guest copy', () => {
    expect(
      suggestionResolvedToast({
        suggestionId: '1',
        status: 'accepted',
        action: 'play_now',
      }),
    ).toBe('Playing now')
    expect(
      suggestionResolvedToast({
        suggestionId: '1',
        status: 'accepted',
        action: 'play_next',
      }),
    ).toBe('Queued next')
    expect(
      suggestionResolvedToast({
        suggestionId: '1',
        status: 'accepted',
        action: 'add',
      }),
    ).toBe('Added to queue')
    expect(
      suggestionResolvedToast({
        suggestionId: '1',
        status: 'declined',
        action: 'decline',
      }),
    ).toBe('Declined')
  })
})
