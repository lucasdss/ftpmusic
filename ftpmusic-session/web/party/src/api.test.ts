import { describe, expect, it } from 'vitest'
import { coverUrl, eventsUrl } from './api'

describe('eventsUrl', () => {
  it('does not put the membership token in the query string', () => {
    const url = eventsUrl('sess-1', 'member')
    expect(url).toBe('/rest/ext/party/sessions/sess-1/events?role=member')
    expect(url).not.toMatch(/memberToken/)
  })
})

describe('coverUrl', () => {
  it('builds party cover proxy path', () => {
    expect(coverUrl('sess-1', 'al-99', 300)).toBe(
      '/rest/ext/party/sessions/sess-1/library/cover/al-99?size=300',
    )
  })
})
