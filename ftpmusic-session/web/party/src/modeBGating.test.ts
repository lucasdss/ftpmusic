import { describe, expect, it } from 'vitest'
import { isListenAlong } from './listenAlongSync'
import type { SessionDocument } from './types'

function session(mode?: 'host_speaker' | 'listen_along'): SessionDocument {
  return {
    id: 's',
    joinCode: 'c',
    hostUser: 'h',
    revision: 1,
    listeningMode: mode,
    permissions: {
      guestsCanControlPlayback: true,
      guestsCanReorder: true,
      guestsCanSkip: true,
    },
    members: [],
    queue: [],
    transport: { state: 'paused', updatedAt: '' },
    pinRequired: false,
    createdAt: '',
    expiresAt: '',
    lastActivityAt: '',
  }
}

describe('Mode B SPA gating', () => {
  it('enables suggest-only when listen_along', () => {
    expect(isListenAlong(session('listen_along'))).toBe(true)
    expect(isListenAlong(session('host_speaker'))).toBe(false)
  })
})
