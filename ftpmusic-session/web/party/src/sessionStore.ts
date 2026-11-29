import type { SessionDocument, TransportState } from './types'
import { eventsUrl, getSession } from './api'

export type SessionListener = (state: SessionState) => void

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

export class SessionStore {
  private state: SessionState = {
    session: null,
    nodeOnline: false,
    ended: false,
    connected: false,
  }
  private listeners = new Set<SessionListener>()
  private source: EventSource | null = null

  subscribe(fn: SessionListener): () => void {
    this.listeners.add(fn)
    fn(this.state)
    return () => this.listeners.delete(fn)
  }

  getState() {
    return this.state
  }

  private set(partial: Partial<SessionState>) {
    this.state = { ...this.state, ...partial }
    for (const fn of this.listeners) fn(this.state)
  }

  applySession(session: SessionDocument, nodeOnline?: boolean) {
    this.set({
      session,
      nodeOnline: nodeOnline ?? this.state.nodeOnline,
      ended: false,
      error: undefined,
    })
  }

  /** Apply playback-node projection without changing CAS revision. */
  applyProjection(proj: ProjectionPayload) {
    const cur = this.state.session
    if (!cur) return
    const next: SessionDocument = {
      ...cur,
      transport: {
        ...cur.transport,
        positionMs: proj.positionMs ?? cur.transport.positionMs,
        state: proj.state ?? cur.transport.state,
        trackId: proj.trackId || cur.transport.trackId,
        entryId: proj.entryId || cur.transport.entryId,
      },
      playbackNode: cur.playbackNode
        ? {
            ...cur.playbackNode,
            lastSeen: proj.lastSeen || cur.playbackNode.lastSeen,
          }
        : cur.playbackNode,
    }
    const nodeOnline = next.playbackNode
      ? Date.now() - new Date(next.playbackNode.lastSeen).getTime() <= 45_000
      : this.state.nodeOnline
    this.set({ session: next, nodeOnline })
  }

  async connect(sessionId: string) {
    this.disconnect()
    try {
      const snap = await getSession(sessionId)
      this.applySession(snap)
    } catch (e) {
      this.set({ error: (e as Error).message })
    }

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
      const data = JSON.parse((ev as MessageEvent).data) as {
        revision: number
        session?: SessionDocument
      }
      if (data.session) {
        this.applySession(data.session)
      }
    })

    es.addEventListener('projection', (ev) => {
      const data = JSON.parse((ev as MessageEvent).data) as ProjectionPayload
      this.applyProjection(data)
      this.set({ connected: true })
    })

    es.addEventListener('heartbeat', () => {
      this.set({ connected: true })
    })

    es.addEventListener('ended', (ev) => {
      const data = JSON.parse((ev as MessageEvent).data) as { reason?: string }
      this.set({ ended: true, endedReason: data.reason || 'ended', connected: false })
      this.disconnect()
    })

    es.onerror = () => {
      this.set({ connected: false })
    }
  }

  disconnect() {
    if (this.source) {
      this.source.close()
      this.source = null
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
  // SPA guests are typically not host; host cookie may still work for end party if created on same browser.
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
