import type { SuggestionResolved } from './api'
import type { SessionDocument, TransportState } from './types'
import { eventsUrl, getSession, getStoredMemberId } from './api'
import { applyChanges, type SessionChange } from './applyChanges'

export type SessionListener = (state: SessionState) => void
export type SuggestionResolvedListener = (ev: SuggestionResolved) => void

export interface SessionState {
  session: SessionDocument | null
  nodeOnline: boolean
  ended: boolean
  endedReason?: string
  connected: boolean
  error?: string
}

export interface ProjectionPayload {
  positionMs?: number
  state?: TransportState
  trackId?: string
  entryId?: string
  lastSeen?: string
}

/** Structural fingerprint — progress ticks must not change this. */
export function structuralKey(state: SessionState): string {
  const s = state.session
  if (!s) return `none|${state.ended}|${state.connected}|${state.nodeOnline}`
  return [
    s.id,
    s.revision,
    s.queue.map((q) => `${q.entryId}:${q.trackId}`).join(','),
    s.transport.entryId || '',
    s.transport.state,
    s.listeningMode || 'host_speaker',
    s.members.length,
    s.permissions.guestsCanControlPlayback ? 1 : 0,
    s.permissions.guestsCanReorder ? 1 : 0,
    s.permissions.guestsCanSkip ? 1 : 0,
    state.ended ? 1 : 0,
    state.connected ? 1 : 0,
    state.nodeOnline ? 1 : 0,
    s.pinRequired ? 1 : 0,
  ].join('|')
}

export class SessionStore {
  private state: SessionState = {
    session: null,
    nodeOnline: false,
    ended: false,
    connected: false,
  }
  private listeners = new Set<SessionListener>()
  private suggestionResolvedListeners = new Set<SuggestionResolvedListener>()
  private source: EventSource | null = null
  private version = 0
  /** Bumped on connect/disconnect/ended so in-flight resync cannot revive a dead party. */
  private epoch = 0

  subscribe(fn: SessionListener): () => void {
    this.listeners.add(fn)
    fn(this.state)
    return () => this.listeners.delete(fn)
  }

  onSuggestionResolved(fn: SuggestionResolvedListener): () => void {
    this.suggestionResolvedListeners.add(fn)
    return () => this.suggestionResolvedListeners.delete(fn)
  }

  /** Subscribe with selector — only notifies when selected value changes (Object.is). */
  subscribeSelector<T>(select: (s: SessionState) => T, onChange: (v: T) => void): () => void {
    let prev = select(this.state)
    onChange(prev)
    return this.subscribe((state) => {
      const next = select(state)
      if (!Object.is(next, prev)) {
        prev = next
        onChange(next)
      }
    })
  }

  getState() {
    return this.state
  }

  getVersion() {
    return this.version
  }

  private set(partial: Partial<SessionState>, opts: { force?: boolean } = {}) {
    const next: SessionState = { ...this.state, ...partial }
    if (!opts.force) {
      const sameConnected = next.connected === this.state.connected
      const sameEnded = next.ended === this.state.ended && next.endedReason === this.state.endedReason
      const sameOnline = next.nodeOnline === this.state.nodeOnline
      const sameError = next.error === this.state.error
      const sameSession = next.session === this.state.session
      if (sameConnected && sameEnded && sameOnline && sameError && sameSession) {
        return
      }
    }
    this.state = next
    this.version++
    for (const fn of this.listeners) fn(this.state)
  }

  applySession(session: SessionDocument, nodeOnline?: boolean) {
    // Never revive a party after ended/disconnect — in-flight getSession can
    // resolve after the host tears the session down.
    if (this.state.ended) return
    // Explicit welcome/flag wins. Otherwise derive from playback-node lease so
    // getSession/join snapshots are not stuck at the default nodeOnline:false
    // (which falsely disables transport and starts listen-along offline grace).
    let online = nodeOnline
    if (online === undefined) {
      online = session.playbackNode
        ? Date.now() - new Date(session.playbackNode.lastSeen).getTime() <= 45_000
        : this.state.nodeOnline
    }
    this.set(
      {
        session,
        nodeOnline: online,
        ended: false,
        error: undefined,
      },
      { force: true },
    )
  }

  /** Apply playback-node projection without changing CAS revision. Single notify. */
  applyProjection(proj: ProjectionPayload) {
    const cur = this.state.session
    if (!cur) return
    const nextPos = proj.positionMs ?? cur.transport.positionMs
    const nextState = proj.state ?? cur.transport.state
    const nextTrack = proj.trackId || cur.transport.trackId
    const nextEntry = proj.entryId || cur.transport.entryId
    const nextLastSeen = proj.lastSeen || cur.playbackNode?.lastSeen
    const posSame = nextPos === cur.transport.positionMs
    const stateSame = nextState === cur.transport.state
    const trackSame = nextTrack === cur.transport.trackId
    const entrySame = nextEntry === cur.transport.entryId
    const seenSame = nextLastSeen === cur.playbackNode?.lastSeen
    if (posSame && stateSame && trackSame && entrySame && seenSame) {
      if (!this.state.connected) this.set({ connected: true })
      return
    }
    const next: SessionDocument = {
      ...cur,
      transport: {
        ...cur.transport,
        positionMs: nextPos,
        state: nextState,
        trackId: nextTrack,
        entryId: nextEntry,
      },
      playbackNode: cur.playbackNode
        ? {
            ...cur.playbackNode,
            lastSeen: nextLastSeen || cur.playbackNode.lastSeen,
          }
        : cur.playbackNode,
    }
    const nodeOnline = next.playbackNode
      ? Date.now() - new Date(next.playbackNode.lastSeen).getTime() <= 45_000
      : this.state.nodeOnline
    // One set(): projection + connected together (no double notify).
    this.set({ session: next, nodeOnline, connected: true }, { force: true })
  }

  async connect(sessionId: string, opts: { skipSnapshot?: boolean } = { skipSnapshot: true }) {
    this.disconnect()
    this.epoch++
    const connectEpoch = this.epoch
    // New connection may follow a prior ended party on the same SPA instance.
    this.set({ ended: false, endedReason: undefined, error: undefined }, { force: true })
    // Prefer SSE welcome as the first snapshot (protocolVersion 2). Optional GET is legacy only.
    if (opts.skipSnapshot === false) {
      try {
        const snap = await getSession(sessionId)
        if (connectEpoch !== this.epoch || this.state.ended) return
        this.applySession(snap)
      } catch (e) {
        if (connectEpoch !== this.epoch || this.state.ended) return
        this.set({ error: (e as Error).message })
      }
    }

    if (connectEpoch !== this.epoch || this.state.ended) return
    const url = eventsUrl(sessionId, 'member')
    const es = new EventSource(url, { withCredentials: true })
    this.source = es

    es.addEventListener('welcome', (ev) => {
      const data = JSON.parse((ev as MessageEvent).data) as {
        session: SessionDocument
        nodeOnline?: boolean
        revision: number
      }
      this.applySession(data.session, data.nodeOnline)
      this.set({ connected: true })
    })

    es.addEventListener('delta', (ev) => {
      void this.handleDelta(sessionId, (ev as MessageEvent).data as string)
    })

    es.addEventListener('projection', (ev) => {
      const data = JSON.parse((ev as MessageEvent).data) as ProjectionPayload
      this.applyProjection(data)
    })

    es.addEventListener('suggestion_resolved', (ev) => {
      const data = JSON.parse((ev as MessageEvent).data) as SuggestionResolved
      for (const fn of this.suggestionResolvedListeners) fn(data)
    })

    es.addEventListener('heartbeat', () => {
      if (!this.state.connected) this.set({ connected: true })
    })

    es.addEventListener('ended', (ev) => {
      const data = JSON.parse((ev as MessageEvent).data) as { reason?: string }
      this.epoch++
      this.set({ ended: true, endedReason: data.reason || 'ended', connected: false }, { force: true })
      this.disconnect()
    })

    es.onerror = () => {
      if (this.state.connected) this.set({ connected: false })
    }
  }

  disconnect() {
    this.epoch++
    if (this.source) {
      this.source.close()
      this.source = null
    }
  }

  private async handleDelta(sessionId: string, raw: string) {
    if (this.state.ended) return
    const data = JSON.parse(raw) as {
      revision: number
      session?: SessionDocument
      changes?: SessionChange[]
    }
    if (data.session) {
      if (this.endedIfSelfKicked(data.session)) return
      this.applySession(data.session)
      return
    }
    const cur = this.state.session
    // Mutator HTTP already applied this revision — ignore SSE echo (no GET storm).
    if (cur && data.revision <= cur.revision) return
    if (!cur || data.revision !== cur.revision + 1 || !data.changes?.length) {
      await this.resyncSession(sessionId)
      return
    }
    const next = applyChanges(cur, data.changes, data.revision)
    if (!next) {
      await this.resyncSession(sessionId)
      return
    }
    if (this.endedIfSelfKicked(next)) return
    this.applySession(next)
  }

  /** When Kick removes this browser's member, drop SSE and mark the party ended. */
  private endedIfSelfKicked(session: SessionDocument): boolean {
    const mid = getStoredMemberId()
    if (!mid) return false
    if (session.members.some((m) => m.memberId === mid)) return false
    this.epoch++
    this.set(
      { session, ended: true, endedReason: 'kicked', connected: false },
      { force: true },
    )
    this.disconnect()
    return true
  }

  private async resyncSession(sessionId: string) {
    const epoch = this.epoch
    try {
      const snap = await getSession(sessionId)
      if (epoch !== this.epoch || this.state.ended) return
      this.applySession(snap)
    } catch (e) {
      if (epoch !== this.epoch || this.state.ended) return
      this.set({ error: (e as Error).message })
    }
  }
}

export function formatMs(ms?: number): string {
  if (ms == null || Number.isNaN(ms)) return '0:00'
  const total = Math.max(0, Math.floor(ms / 1000))
  const m = Math.floor(total / 60)
  const s = total % 60
  return `${m}:${s.toString().padStart(2, '0')}`
}

export function currentTrack(session: SessionDocument | null) {
  if (!session) return null
  const entryId = session.transport.entryId
  if (entryId) {
    return session.queue.find((q) => q.entryId === entryId) || null
  }
  return session.queue[0] || null
}

export function isHost(session: SessionDocument | null, memberIdHint?: string): boolean {
  if (!session) return false
  if (memberIdHint) {
    return session.members.some((m) => m.memberId === memberIdHint && m.role === 'host')
  }
  return false
}

export function canControl(session: SessionDocument | null, host: boolean): boolean {
  if (!session) return false
  if (host) return true
  return session.permissions.guestsCanControlPlayback
}

export function canSkip(session: SessionDocument | null, host: boolean): boolean {
  if (!session) return false
  if (host) return true
  return session.permissions.guestsCanSkip || session.permissions.guestsCanControlPlayback
}

export function canReorder(session: SessionDocument | null, host: boolean): boolean {
  if (!session) return false
  if (host) return true
  return session.permissions.guestsCanReorder
}
