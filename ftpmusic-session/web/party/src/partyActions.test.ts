import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest'
import { canControl, canSkip } from './sessionStore'
import type { SessionDocument } from './types'
import { transportControlsEnabled } from './partyControlBusy'

function session(perms: Partial<SessionDocument['permissions']> & { host?: boolean }): {
  doc: SessionDocument
  host: boolean
} {
  const host = perms.host === true
  const doc: SessionDocument = {
    id: 's1',
    joinCode: 'abcdefghij',
    hostUser: 'host',
    revision: 1,
    permissions: {
      guestsCanControlPlayback: perms.guestsCanControlPlayback ?? false,
      guestsCanReorder: perms.guestsCanReorder ?? false,
      guestsCanSkip: perms.guestsCanSkip ?? false,
    },
    members: host
      ? [{ memberId: 'h1', username: 'host', displayName: 'Host', role: 'host', joinedAt: '' }]
      : [{ memberId: 'g1', username: 'g', displayName: 'Guest', role: 'guest', joinedAt: '' }],
    queue: [],
    transport: { state: 'playing', positionMs: 0, updatedAt: '' },
    pinRequired: false,
    createdAt: '',
    expiresAt: '',
    lastActivityAt: '',
  }
  return { doc, host }
}

describe('party transport ACL mapping', () => {
  it('host can play and skip', () => {
    const { doc, host } = session({ host: true })
    expect(canControl(doc, host)).toBe(true)
    expect(canSkip(doc, host)).toBe(true)
  })

  it('guest with control can play and skip', () => {
    const { doc, host } = session({ guestsCanControlPlayback: true })
    expect(canControl(doc, host)).toBe(true)
    expect(canSkip(doc, host)).toBe(true)
  })

  it('guest with skip-only can nav but not play/volume', () => {
    const { doc, host } = session({ guestsCanSkip: true })
    expect(canControl(doc, host)).toBe(false)
    expect(canSkip(doc, host)).toBe(true)
  })

  it('guest with neither cannot control', () => {
    const { doc, host } = session({})
    expect(canControl(doc, host)).toBe(false)
    expect(canSkip(doc, host)).toBe(false)
  })
})

describe('transport busy does not freeze on volume-only path', () => {
  it('transport controls stay enabled when only queue is busy', () => {
    expect(transportControlsEnabled(false, false)).toBe(true)
    expect(transportControlsEnabled(true, false)).toBe(false)
    expect(transportControlsEnabled(false, true)).toBe(false)
  })
})

describe('transportOp / queueOp action payloads', () => {
  const fetchMock = vi.fn()

  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  async function loadApi() {
    return import('./api')
  }

  it('transportOp posts a single seek with positionMs', async () => {
    fetchMock.mockResolvedValue({
      ok: true,
      status: 200,
      json: async () => ({ id: 's1', revision: 2 }),
    })
    const { transportOp } = await loadApi()
    await transportOp('s1', {
      op: 'seek',
      positionMs: 1500,
      expectedRevision: 1,
      clientTag: 't',
    })
    expect(fetchMock).toHaveBeenCalledTimes(1)
    const init = fetchMock.mock.calls[0][1] as RequestInit
    expect(JSON.parse(String(init.body))).toEqual({
      op: 'seek',
      positionMs: 1500,
      expectedRevision: 1,
      clientTag: 't',
    })
  })

  it.each([
    ['play'],
    ['pause'],
    ['skip'],
    ['previous'],
    ['setVolume'],
  ] as const)('transportOp posts op=%s', async (op) => {
    fetchMock.mockResolvedValue({
      ok: true,
      status: 200,
      json: async () => ({ id: 's1', revision: 2 }),
    })
    const { transportOp } = await loadApi()
    const body =
      op === 'setVolume'
        ? { op, volume: 0.5, expectedRevision: 1, clientTag: 't' }
        : { op, expectedRevision: 1, clientTag: 't' }
    await transportOp('s1', body)
    expect(fetchMock).toHaveBeenCalled()
    const init = fetchMock.mock.calls[0][1] as RequestInit
    const parsed = JSON.parse(String(init.body))
    expect(parsed.op).toBe(op)
    expect(parsed.expectedRevision).toBe(1)
    if (op === 'setVolume') expect(parsed.volume).toBe(0.5)
  })

  it.each([
    ['add', { op: 'add' as const, trackId: 't1', band: 'CONTEXT' as const }],
    ['add-priority', { op: 'add' as const, trackId: 't1', band: 'PRIORITY' as const }],
    ['move', { op: 'move' as const, entryId: 'e1', toIndex: 2 }],
    ['remove', { op: 'remove' as const, entryId: 'e1' }],
  ])('queueOp posts %s', async (_label, partial) => {
    fetchMock.mockResolvedValue({
      ok: true,
      status: 200,
      json: async () => ({ id: 's1', revision: 2 }),
    })
    const { queueOp } = await loadApi()
    await queueOp('s1', { ...partial, expectedRevision: 1, clientTag: 't' })
    const init = fetchMock.mock.calls[0][1] as RequestInit
    const parsed = JSON.parse(String(init.body))
    expect(parsed.op).toBe(partial.op)
    expect(parsed.expectedRevision).toBe(1)
  })
})
