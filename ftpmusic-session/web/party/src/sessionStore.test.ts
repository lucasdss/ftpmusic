import { describe, expect, it } from 'vitest'
import { formatMs, canControl, canSkip, isHost, SessionStore } from './sessionStore'
import { paneVisible } from './useMediaQuery'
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

describe('paneVisible', () => {
  it('shows only active tab on mobile', () => {
    expect(paneVisible('now', 'now', false)).toBe(true)
    expect(paneVisible('search', 'now', false)).toBe(false)
    expect(paneVisible('search', 'search', false)).toBe(true)
  })

  it('shows all panes on desktop', () => {
    expect(paneVisible('now', 'now', true)).toBe(true)
    expect(paneVisible('queue', 'now', true)).toBe(true)
    expect(paneVisible('search', 'now', true)).toBe(true)
  })
})

describe('applyProjection', () => {
  it('updates position without changing revision', () => {
    const store = new SessionStore()
    store.applySession(
      baseSession({
        revision: 7,
        playbackNode: { deviceId: 'd1', lastSeen: new Date().toISOString() },
        transport: { state: 'playing', entryId: 'e1', trackId: 't1', positionMs: 100, updatedAt: new Date().toISOString() },
      }),
      true,
    )
    store.applyProjection({
      positionMs: 5500,
      state: 'playing',
      lastSeen: new Date().toISOString(),
    })
    const s = store.getState().session!
    expect(s.revision).toBe(7)
    expect(s.transport.positionMs).toBe(5500)
    expect(store.getState().nodeOnline).toBe(true)
  })
})
