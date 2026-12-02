import { describe, expect, it } from 'vitest'
import { applyChanges } from './applyChanges'
import type { SessionDocument } from './types'

function base(): SessionDocument {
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
    members: [{ memberId: 'h', username: 'host', displayName: 'Host', role: 'host', joinedAt: '' }],
    queue: [{ entryId: 'e1', trackId: 't1', queuedBy: 'host' }],
    transport: { state: 'playing', entryId: 'e1', trackId: 't1', positionMs: 0, updatedAt: '' },
    pinRequired: false,
    createdAt: '',
    expiresAt: '',
    lastActivityAt: '',
  }
}

describe('applyChanges', () => {
  it('applies queue_add + transport and bumps revision', () => {
    const next = applyChanges(
      base(),
      [
        { type: 'queue_add', data: { entryId: 'e2', trackId: 't2', queuedBy: 'g1', index: 1 } },
        {
          type: 'transport',
          data: { state: 'paused', entryId: 'e1', trackId: 't1', positionMs: 9, updatedAt: 'x' },
        },
      ],
      2,
    )
    expect(next?.revision).toBe(2)
    expect(next?.queue.map((q) => q.entryId)).toEqual(['e1', 'e2'])
    expect(next?.transport.state).toBe('paused')
    expect(next?.transport.positionMs).toBe(9)
  })

  it('inserts queue_add at mid index (PRIORITY)', () => {
    const s = base()
    s.queue = [
      { entryId: 'e0', trackId: 'cur', queuedBy: 'h' },
      { entryId: 'eC', trackId: 'later', queuedBy: 'h' },
    ]
    const next = applyChanges(
      s,
      [{ type: 'queue_add', data: { entryId: 'eP', trackId: 'p1', queuedBy: 'g1', band: 'PRIORITY', index: 1 } }],
      2,
    )
    expect(next?.queue.map((q) => q.entryId)).toEqual(['e0', 'eP', 'eC'])
  })

  it('returns null when queue_add omits index', () => {
    expect(
      applyChanges(base(), [{ type: 'queue_add', data: { entryId: 'e2', trackId: 't2', queuedBy: 'g1' } }], 2),
    ).toBeNull()
  })

  it('applies queue_remove and queue_move', () => {
    const s = base()
    s.queue = [
      { entryId: 'e1', trackId: 't1', queuedBy: 'h' },
      { entryId: 'e2', trackId: 't2', queuedBy: 'h' },
      { entryId: 'e3', trackId: 't3', queuedBy: 'h' },
    ]
    const moved = applyChanges(s, [{ type: 'queue_move', data: { entryId: 'e3', toIndex: 0 } }], 2)
    expect(moved?.queue.map((q) => q.entryId)).toEqual(['e3', 'e1', 'e2'])
    const removed = applyChanges(moved!, [{ type: 'queue_remove', data: { entryId: 'e1' } }], 3)
    expect(removed?.queue.map((q) => q.entryId)).toEqual(['e3', 'e2'])
  })

  it('applies member_joined and member_kicked', () => {
    const joined = applyChanges(
      base(),
      [
        {
          type: 'member_joined',
          data: { memberId: 'g1', username: 'guest', displayName: 'Ada', role: 'guest', joinedAt: '' },
        },
      ],
      2,
    )
    expect(joined?.members.map((m) => m.memberId)).toEqual(['h', 'g1'])
    const kicked = applyChanges(joined!, [{ type: 'member_kicked', data: { memberId: 'g1' } }], 3)
    expect(kicked?.members.map((m) => m.memberId)).toEqual(['h'])
  })

  it('returns null on unknown change type', () => {
    expect(applyChanges(base(), [{ type: 'nope' }], 2)).toBeNull()
  })
})
