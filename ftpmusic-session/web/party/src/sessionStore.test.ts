import { describe, expect, it } from 'vitest'
import { formatMs, canControl, canSkip, isHost } from './sessionStore'
import type { SessionDocument } from './types'

function baseSession(overrides: Partial<SessionDocument> = {}): SessionDocument {
  return {
    id: 's',
    joinCode: 'abc',
    hostUser: 'host',
    revision: 1,
    permissions: {
      guestsCanControlPlayback: true,
      guestsCanReorder: true,
      guestsCanSkip: false,
    },
    members: [],
    queue: [],
    transport: { state: 'paused', updatedAt: new Date().toISOString() },
    pinRequired: false,
    createdAt: new Date().toISOString(),
    expiresAt: new Date().toISOString(),
    lastActivityAt: new Date().toISOString(),
    ...overrides,
  }
}

describe('formatMs', () => {
  it('formats seconds', () => {
    expect(formatMs(0)).toBe('0:00')
    expect(formatMs(65_000)).toBe('1:05')
  })
})

describe('permissions', () => {
  it('allows guest control when permitted', () => {
    const s = baseSession()
    expect(canControl(s, false)).toBe(true)
    expect(canSkip(s, false)).toBe(true) // folded into playback
  })

  it('blocks guest skip when both flags false', () => {
    const s = baseSession({
      permissions: {
        guestsCanControlPlayback: false,
        guestsCanReorder: false,
        guestsCanSkip: false,
      },
    })
    expect(canControl(s, false)).toBe(false)
    expect(canSkip(s, false)).toBe(false)
    expect(canSkip(s, true)).toBe(true)
  })
})

describe('isHost', () => {
  it('matches host by memberId', () => {
    const s = baseSession({
      members: [
        {
          memberId: 'h1',
          username: 'host',
          displayName: 'Host',
          role: 'host',
          joinedAt: new Date().toISOString(),
        },
      ],
    })
    expect(isHost(s, 'h1')).toBe(true)
    expect(isHost(s, 'guest')).toBe(false)
  })
})
