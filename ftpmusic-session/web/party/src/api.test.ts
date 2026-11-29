import { describe, expect, it } from 'vitest'
import { eventsUrl } from './api'

describe('eventsUrl', () => {
  it('does not put the membership token in the query string', () => {
    const url = eventsUrl('sess-1', 'member')
    expect(url).toBe('/rest/ext/party/sessions/sess-1/events?role=member')
    expect(url).not.toMatch(/memberToken/)
  })
})
