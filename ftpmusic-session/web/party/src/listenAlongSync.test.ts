import { describe, expect, it } from 'vitest'
import {
  activeQueueEntry,
  isListenAlong,
  nextQueueTrackId,
  shouldCorrectDrift,
  streamUrl,
} from './listenAlongSync'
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

describe('listenAlongSync', () => {
  it('gates Mode B', () => {
    expect(isListenAlong(session({}))).toBe(false)
    expect(isListenAlong(session({ listeningMode: 'host_speaker' }))).toBe(false)
    expect(isListenAlong(session({ listeningMode: 'listen_along' }))).toBe(true)
  })

  it('builds stream URL', () => {
    expect(streamUrl('sid', 't/1')).toBe(
      '/rest/ext/party/sessions/sid/library/stream/t%2F1',
    )
  })

  it('deadband only corrects beyond threshold', () => {
    expect(shouldCorrectDrift(1000, 1500)).toBe(false)
    expect(shouldCorrectDrift(1000, 2000)).toBe(true)
  })

  it('prefers next queue track after active entry', () => {
    const s = session({
      listeningMode: 'listen_along',
      queue: [
        { entryId: 'e1', trackId: 't1', queuedBy: 'h' },
        { entryId: 'e2', trackId: 't2', queuedBy: 'h' },
      ],
      transport: {
        state: 'playing',
        entryId: 'e1',
        trackId: 't1',
        updatedAt: new Date().toISOString(),
      },
    })
    expect(nextQueueTrackId(s)).toBe('t2')
    expect(nextQueueTrackId(session({ queue: [{ entryId: 'e1', trackId: 't1', queuedBy: 'h' }] }))).toBeUndefined()
  })

  it('activeQueueEntry keys on entryId even when trackId repeats (E2)', () => {
    const s = session({
      listeningMode: 'listen_along',
      queue: [
        { entryId: 'e1', trackId: 't1', queuedBy: 'h' },
        { entryId: 'e2', trackId: 't1', queuedBy: 'h' },
      ],
      transport: {
        state: 'playing',
        entryId: 'e2',
        trackId: 't1',
        updatedAt: new Date().toISOString(),
      },
    })
    expect(activeQueueEntry(s)?.entryId).toBe('e2')
  })
})
