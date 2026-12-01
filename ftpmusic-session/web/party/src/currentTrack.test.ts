import { describe, expect, it } from 'vitest'
import { currentTrack } from './sessionStore'
import type { SessionDocument } from './types'

function session(partial: Partial<SessionDocument>): SessionDocument {
  return {
    id: 's1',
    joinCode: 'code',
    hostUser: 'host',
    revision: 1,
    permissions: {
      guestsCanControlPlayback: true,
      guestsCanReorder: true,
      guestsCanSkip: true,
    },
    members: [],
    queue: [],
    transport: { state: 'playing', updatedAt: new Date().toISOString() },
    pinRequired: false,
    createdAt: '',
    expiresAt: '',
    lastActivityAt: '',
    ...partial,
  }
}

describe('currentTrack / queue highlight alignment (D1)', () => {
  it('matches entryId when set', () => {
    const s = session({
      queue: [
        { entryId: 'e1', trackId: 't1', queuedBy: 'h' },
        { entryId: 'e2', trackId: 't2', queuedBy: 'h' },
      ],
      transport: {
        state: 'playing',
        entryId: 'e2',
        trackId: 't2',
        updatedAt: new Date().toISOString(),
      },
    })
    expect(currentTrack(s)?.entryId).toBe('e2')
  })

  it('falls back to queue[0] when entryId missing so highlight can follow', () => {
    const s = session({
      queue: [
        { entryId: 'e1', trackId: 't1', queuedBy: 'h' },
        { entryId: 'e2', trackId: 't2', queuedBy: 'h' },
      ],
      transport: { state: 'playing', updatedAt: new Date().toISOString() },
    })
    const now = currentTrack(s)
    expect(now?.entryId).toBe('e1')
    // SPA QueueRow active = currentTrack(session)?.entryId === q.entryId
    expect(s.queue.map((q) => q.entryId === now?.entryId)).toEqual([true, false])
  })
})
