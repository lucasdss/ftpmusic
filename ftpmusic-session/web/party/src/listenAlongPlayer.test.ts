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

function listenSession(positionMs: number, lastSeen = new Date().toISOString()): SessionDocument {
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
      updatedAt: lastSeen,
    },
    playbackNode: { deviceId: 'phone', lastSeen },
    pinRequired: false,
    createdAt: lastSeen,
    expiresAt: lastSeen,
    lastActivityAt: lastSeen,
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

  it('host_offline_afterGrace', async () => {
    vi.useFakeTimers()
    const start = new Date('2026-06-01T00:00:00.000Z')
    vi.setSystemTime(start)
    doc.hidden = false
    installBrowser()
    const statuses: ListenAlongStatus[] = []
    const store = new SessionStore()
    const session = listenSession(0, start.toISOString())
    session.transport.state = 'playing'
    // Start online so unlock actually starts audio, then flip offline.
    store.applySession(session, true)
    player = new ListenAlongPlayer((s) => statuses.push(s))
    const el = created[0]
    if (!el) throw new Error('audio element was not created')
    player.bind(store)
    await player.unlock()
    expect(el.paused).toBe(false)

    store.applySession(session, false)
    expect(statuses).not.toContain('host_offline')
    expect(el.paused).toBe(false)

    // Grace keeps audio playing; only the 1s tick past 4s pauses.
    vi.advanceTimersByTime(3999)
    expect(statuses).not.toContain('host_offline')
    expect(el.paused).toBe(false)

    vi.advanceTimersByTime(1)
    expect(statuses.at(-1)).toBe('host_offline')
    expect(el.paused).toBe(true)
  })

  it('playAbortError_keepsUnlocked', async () => {
    doc.hidden = false
    installBrowser()
    const store = new SessionStore()
    const session = listenSession(0)
    session.transport.state = 'playing'
    store.applySession(session, true)
    player = new ListenAlongPlayer(() => {})
    const el = created[0]
    if (!el) throw new Error('audio element was not created')
    const rejectors: Array<(e: Error) => void> = []
    el.play = () =>
      new Promise<void>((_resolve, reject) => {
        rejectors.push(reject)
        el.paused = false
      })
    player.bind(store)
    await player.unlock()
    expect(player.isUnlocked).toBe(true)
    const abort = new Error('aborted')
    abort.name = 'AbortError'
    for (const reject of rejectors) reject(abort)
    await Promise.resolve()
    expect(player.isUnlocked).toBe(true)
  })

  it('prefetchAdvance_keepsUnlockedElementAndVolume', async () => {
    doc.hidden = false
    installBrowser()
    const store = new SessionStore()
    const session = listenSession(0)
    session.transport.state = 'playing'
    session.queue = [
      { entryId: 'e1', trackId: 't1', queuedBy: 'h', title: 'One' },
      { entryId: 'e2', trackId: 't2', queuedBy: 'h', title: 'Two' },
    ]
    store.applySession(session, true)
    player = new ListenAlongPlayer(() => {})
    const el = created[0]
    if (!el) throw new Error('audio element was not created')
    player.bind(store)
    await player.unlock()
    player.setLocalVolume(0.25)
    expect(el.volume).toBe(0.25)
    expect(el.dataset.trackId).toBe('t1')

    // Prefetch warms a second element; advance must not adopt it as this.audio.
    expect(created.length).toBeGreaterThan(1)
    store.applySession(
      {
        ...session,
        transport: {
          ...session.transport,
          state: 'playing',
          entryId: 'e2',
          trackId: 't2',
          positionMs: 0,
        },
      },
      true,
    )
    expect(el.volume).toBe(0.25)
    expect(el.dataset.trackId).toBe('t2')
    expect(el.src).toContain('t2')
    expect(player.isUnlocked).toBe(true)
    expect(el.paused).toBe(false)
  })

  it('silentHost_staleLease_startsGrace', async () => {
    vi.useFakeTimers()
    const start = new Date('2026-06-01T00:00:00.000Z')
    vi.setSystemTime(start)
    doc.hidden = false
    installBrowser()
    const statuses: ListenAlongStatus[] = []
    const store = new SessionStore()
    const session = listenSession(0, start.toISOString())
    session.transport.state = 'playing'
    // nodeOnline true but lastSeen will go stale with no projections.
    store.applySession(session, true)
    player = new ListenAlongPlayer((s) => statuses.push(s))
    const el = created[0]
    if (!el) throw new Error('audio element was not created')
    player.bind(store)
    await player.unlock()
    expect(el.paused).toBe(false)

    // Interval fires on 1s boundaries: lease expires on the 46s tick (>45s).
    vi.advanceTimersByTime(46_000)
    expect(statuses).not.toContain('host_offline')
    expect(el.paused).toBe(false)

    // Grace armed at 46s; expires on the 50s tick.
    vi.advanceTimersByTime(4_000)
    expect(statuses.at(-1)).toBe('host_offline')
    expect(el.paused).toBe(true)
  })
})
