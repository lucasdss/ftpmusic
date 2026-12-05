import { interpolatePosition } from './progressInterpolate'
import type { SessionStore } from './sessionStore'
import {
  activeQueueEntry,
  isListenAlong,
  nextQueueTrackId,
  shouldCorrectDrift,
  streamUrl,
} from './listenAlongSync'

export type ListenAlongStatus = 'locked' | 'synced' | 'catching_up' | 'host_offline'

const SYNC_TICK_MS = 1000
const OFFLINE_GRACE_MS = 4000

export class ListenAlongPlayer {
  private audio = new Audio()
  private prefetch: HTMLAudioElement | null = null
  private unlocked = false
  private disposed = false
  private timer: number | null = null
  private unsub: (() => void) | null = null
  private loadedTrackId = ''
  private loadedEntryId = ''
  private latencyOffsetMs = 0
  private latencyCalibrated = false
  private offlineSince: number | null = null
  private status: ListenAlongStatus = 'locked'
  private onStatus: (s: ListenAlongStatus) => void
  private store: SessionStore | null = null
  private anchor = { pos: 0, at: performance.now(), playing: false, entryId: '', trackId: '' }

  constructor(onStatus: (s: ListenAlongStatus) => void) {
    this.onStatus = onStatus
    this.audio.preload = 'auto'
    this.setStatus('locked')
  }

  get isUnlocked() {
    return this.unlocked
  }

  setLocalVolume(v: number) {
    this.audio.volume = Math.min(1, Math.max(0, v))
  }

  async unlock(): Promise<void> {
    this.unlocked = true
    this.setStatus('catching_up')
    try {
      this.audio.muted = false
      await this.audio.play().catch(() => {
        /* may fail until src is set — ok */
      })
    } catch {
      /* ignore */
    }
    if (this.store) this.syncFromStore(this.store)
  }

  bind(store: SessionStore): () => void {
    this.unsub?.()
    this.store = store
    const sync = () => this.syncFromStore(store)
    this.unsub = store.subscribe(sync)
    sync()
    this.timer = window.setInterval(() => {
      if (document.hidden) return
      // Re-check host-offline grace on the clock — syncFromStore only runs on
      // store pushes, and a silent host sends nothing after the first offline snap.
      this.tickOfflineGrace()
      this.correctDrift(false)
    }, SYNC_TICK_MS)
    return () => this.unbind()
  }

  dispose() {
    this.disposed = true
    this.unbind()
    this.audio.pause()
    this.audio.removeAttribute('src')
    this.audio.load()
    if (this.prefetch) {
      this.prefetch.pause()
      this.prefetch.removeAttribute('src')
      this.prefetch = null
    }
  }

  private unbind() {
    this.unsub?.()
    this.unsub = null
    this.store = null
    if (this.timer != null) {
      window.clearInterval(this.timer)
      this.timer = null
    }
  }

  private setStatus(next: ListenAlongStatus) {
    if (this.status === next) return
    this.status = next
    this.onStatus(next)
  }

  private reseatAnchor(store: SessionStore) {
    const t = store.getState().session?.transport
    const pos = t?.positionMs ?? 0
    const playing = t?.state === 'playing'
    const entryId = t?.entryId ?? ''
    const trackId = t?.trackId ?? ''
    const prev = this.anchor
    if (
      entryId !== prev.entryId ||
      trackId !== prev.trackId ||
      playing !== prev.playing ||
      pos !== prev.pos
    ) {
      this.anchor = { pos, at: performance.now(), playing, entryId, trackId }
    }
  }

  private projectedMs(): number {
    const a = this.anchor
    return interpolatePosition(a.pos, a.at, performance.now(), a.playing)
  }

  /** Host-offline grace: runs on store push and on the 1s tick. */
  private tickOfflineGrace(): boolean {
    const store = this.store
    if (!store) return false
    const state = store.getState()
    if (!isListenAlong(state.session) || state.ended) return false
    if (!state.nodeOnline) {
      if (this.offlineSince == null) this.offlineSince = Date.now()
      if (Date.now() - this.offlineSince >= OFFLINE_GRACE_MS) {
        this.audio.pause()
        this.setStatus('host_offline')
        return true
      }
      return false
    }
    this.offlineSince = null
    return false
  }

  private syncFromStore(store: SessionStore) {
    if (this.disposed) return
    const state = store.getState()
    const session = state.session
    if (!isListenAlong(session)) {
      this.audio.pause()
      return
    }
    if (state.ended) {
      this.audio.pause()
      return
    }

    this.reseatAnchor(store)

    if (this.tickOfflineGrace()) return

    if (!this.unlocked) {
      this.setStatus('locked')
      return
    }

    const entry = activeQueueEntry(session)
    const trackId = entry?.trackId || session!.transport.trackId || ''
    const entryId = entry?.entryId || session!.transport.entryId || ''
    if (!trackId) {
      this.audio.pause()
      return
    }

    // Key on entryId so same-track next queue seat still reseats/reloads.
    const entryChanged =
      entryId !== this.loadedEntryId || trackId !== this.loadedTrackId
    if (entryChanged) {
      this.latencyCalibrated = false
      this.latencyOffsetMs = 0
      this.loadTrack(session!.id, trackId, entryId, this.projectedMs())
    }

    const playing = session!.transport.state === 'playing' && nodeOnline
    if (playing) {
      if (this.audio.paused) {
        void this.audio.play().catch(() => {
          this.setStatus('locked')
          this.unlocked = false
        })
      }
    } else if (!this.audio.paused) {
      this.audio.pause()
    }

    if (!document.hidden || entryChanged) {
      this.correctDrift(entryChanged)
    }

    this.prefetchNext(session!)
  }

  private loadTrack(sessionId: string, trackId: string, entryId: string, seatMs: number) {
    const url = streamUrl(sessionId, trackId)
    if (this.prefetch && this.prefetch.dataset.trackId === trackId) {
      this.audio.pause()
      this.audio = this.prefetch
      this.prefetch = null
    } else {
      this.audio.src = url
    }
    this.audio.dataset.trackId = trackId
    this.loadedTrackId = trackId
    this.loadedEntryId = entryId
    const applySeat = () => {
      try {
        this.audio.currentTime = Math.max(0, seatMs / 1000)
      } catch {
        /* not seekable yet */
      }
    }
    if (this.audio.readyState >= 1) {
      applySeat()
    } else {
      this.audio.addEventListener('canplay', applySeat, { once: true })
    }
    this.setStatus('catching_up')
  }

  private correctDrift(force = false) {
    if (!this.unlocked || this.disposed) return
    if (document.hidden && !force) return
    if (!this.loadedTrackId || this.audio.readyState < 1) return

    const projected = this.projectedMs() + this.latencyOffsetMs
    const local = this.audio.currentTime * 1000
    if (force || shouldCorrectDrift(local, projected)) {
      try {
        this.audio.currentTime = Math.max(0, projected / 1000)
        this.setStatus('catching_up')
      } catch {
        /* ignore */
      }
      return
    }

    if (!this.latencyCalibrated && this.anchor.playing) {
      const delta = local - this.projectedMs()
      if (Math.abs(delta) < 2000) {
        this.latencyOffsetMs = delta
        this.latencyCalibrated = true
      }
    }
    this.setStatus('synced')
  }

  private prefetchNext(session: NonNullable<ReturnType<SessionStore['getState']>['session']>) {
    if (!this.unlocked) return
    const nextId = nextQueueTrackId(session)
    if (!nextId || nextId === this.loadedTrackId) return
    if (this.prefetch?.dataset.trackId === nextId) return
    const el = new Audio()
    el.preload = 'auto'
    el.dataset.trackId = nextId
    el.src = streamUrl(session.id, nextId)
    this.prefetch?.pause()
    this.prefetch = el
  }
}
