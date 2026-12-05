import { afterEach, describe, expect, it, vi } from 'vitest'
import { ListenAlongPlayer, type ListenAlongStatus } from './listenAlongPlayer'
import { SessionStore } from './sessionStore'
import type { SessionDocument } from './types'

const doc = { hidden: false }

class FakeAudio {
  currentTime = 0
  readyState = 1
  paused = true
  volume = 1
  preload = ''
  src = ''
  muted = false
  dataset: { trackId?: string } = {}

  play(): Promise<void> {
    this.paused = false
    return Promise.resolve()
  }

  pause(): void {
    this.paused = true
  }

  load(): void {}

  removeAttribute(): void {}

  addEventListener(): void {}
}

const created: FakeAudio[] = []

function installBrowser() {
  created.length = 0
  vi.stubGlobal(
    'Audio',
    class extends FakeAudio {
      constructor() {
        super()
        created.push(this)
      }
    },
  )
  vi.stubGlobal('document', doc)
  vi.stubGlobal('window', {
    setInterval(fn: () => void, ms?: number) {
      return setInterval(fn, ms)
    },
    clearInterval(id: ReturnType<typeof setInterval>) {
      clearInterval(id)
    },
  })
}

function listenSession(positionMs: number): SessionDocument {
  return {
    id: 's1',
    joinCode: 'code',
    hostUser: 'host',
    revision: 1,
    listeningMode: 'listen_along',
    permissions: {
      guestsCanControlPlayback: false,
      guestsCanReorder: false,
      guestsCanSkip: false,
    },
    members: [],
    queue: [{ entryId: 'e1', trackId: 't1', queuedBy: 'h' }],
    transport: {
      state: 'paused',
      entryId: 'e1',
      trackId: 't1',
      positionMs,
      updatedAt: '2026-06-01T00:00:00.000Z',
    },
    playbackNode: { deviceId: 'phone', lastSeen: '2026-06-01T00:00:00.000Z' },
    pinRequired: false,
    createdAt: '2026-06-01T00:00:00.000Z',
    expiresAt: '2026-06-01T04:00:00.000Z',
    lastActivityAt: '2026-06-01T00:00:00.000Z',
  }
}

describe('ListenAlongPlayer', () => {
  let player: ListenAlongPlayer | undefined

  afterEach(() => {
    player?.dispose()
    player = undefined
    created.length = 0
    doc.hidden = false
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it('correctDrift_seeksPastDeadband', async () => {
    vi.useFakeTimers()
    doc.hidden = false
    installBrowser()
    const store = new SessionStore()
    store.applySession(listenSession(10_000), true)
    player = new ListenAlongPlayer(() => {})
    const el = created[0]
    if (!el) throw new Error('audio element was not created')
    player.bind(store)
    await player.unlock()
    expect(el.currentTime).toBe(10)

    // 500ms is inside the 750ms deadband.
    el.currentTime = 10.5
    store.applySession(listenSession(10_000), true)
    expect(el.currentTime).toBe(10.5)

    // Hidden tab: store sync and the 1s tick both leave a 1000ms drift alone.
    el.currentTime = 11
    doc.hidden = true
    store.applySession(listenSession(10_000), true)
    expect(el.currentTime).toBe(11)
    await vi.advanceTimersByTimeAsync(1000)
    expect(el.currentTime).toBe(11)

    doc.hidden = false
    await vi.advanceTimersByTimeAsync(1000)
    expect(el.currentTime).toBe(10)
  })

  it('host_offline_afterGrace', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-06-01T00:00:00.000Z'))
    doc.hidden = false
    installBrowser()
    const statuses: ListenAlongStatus[] = []
    const store = new SessionStore()
    store.applySession(listenSession(0), false)
    player = new ListenAlongPlayer((s) => statuses.push(s))
    const el = created[0]
    if (!el) throw new Error('audio element was not created')
    player.bind(store)
    expect(statuses).not.toContain('host_offline')

    vi.setSystemTime(new Date('2026-06-01T00:00:03.999Z'))
    store.applySession(listenSession(0), false)
    expect(statuses).not.toContain('host_offline')

    el.paused = false
    vi.setSystemTime(new Date('2026-06-01T00:00:04.000Z'))
    store.applySession(listenSession(0), false)
    expect(statuses.at(-1)).toBe('host_offline')
    expect(el.paused).toBe(true)
  })
})
