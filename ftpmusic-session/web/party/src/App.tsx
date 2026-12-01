import { memo, useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  clearLegacyMemberToken,
  clientTag,
  endSession,
  getAlbum,
  getJoinCodeFromPath,
  getSession,
  getStoredMemberId,
  join,
  queueOp,
  resolve,
  searchLibrary,
  setStoredMemberId,
  suggestTrack,
  transportOp,
} from './api'
import { CoverArt } from './CoverArt'
import { suggestedGuestDisplayName } from './guestDisplayName'
import { ListenAlongPlayer, type ListenAlongStatus } from './listenAlongPlayer'
import { isListenAlong } from './listenAlongSync'
import { transportControlsEnabled } from './partyControlBusy'
import { ProgressBar } from './ProgressBar'
import { queueIdentityKey, shouldToastQueueChange } from './queueChangeToast'
import {
  canControl,
  canReorder,
  canSkip,
  currentTrack,
  SessionStore,
  structuralKey,
  type SessionState,
} from './sessionStore'
import type {
  LibraryAlbum,
  LibraryArtist,
  LibrarySearchResult,
  LibrarySong,
  QueueEntry,
  Tab,
} from './types'
import { DESKTOP_MQ, paneVisible, useMediaQuery } from './useMediaQuery'
import './App.css'

const store = new SessionStore()

export default function App() {
  const joinCode = useMemo(() => getJoinCodeFromPath(), [])
  const isDesktop = useMediaQuery(DESKTOP_MQ)
  const [state, setState] = useState<SessionState>(store.getState())
  const [joined, setJoined] = useState(false)
  const [memberId, setMemberId] = useState(() => getStoredMemberId())
  const [displayName, setDisplayName] = useState(() => suggestedGuestDisplayName(joinCode))
  const [pin, setPin] = useState('')
  const [joining, setJoining] = useState(false)
  const [joinError, setJoinError] = useState('')
  const [pinRequired, setPinRequired] = useState(false)
  const [sessionId, setSessionId] = useState('')
  const [tab, setTab] = useState<Tab>('now')
  const [queueBusy, setQueueBusy] = useState(false)
  const [transportBusy, setTransportBusy] = useState(false)
  const [toast, setToast] = useState('')
  const toastTimer = useRef<number | null>(null)
  const structRef = useRef(structuralKey(store.getState()))
  const [listenStatus, setListenStatus] = useState<ListenAlongStatus>('locked')
  const [localListenVolume, setLocalListenVolume] = useState(1)
  const [listenMuted, setListenMuted] = useState(false)
  const listenVolumeBeforeMute = useRef(1)
  const listenPlayerRef = useRef<ListenAlongPlayer | null>(null)
  const queueKeyRef = useRef<string | null>(null)

  // Structural subscribe: ignore pure positionMs projection ticks (ProgressBar owns those).
  useEffect(() => {
    return store.subscribe((next) => {
      const key = structuralKey(next)
      if (key === structRef.current) return
      structRef.current = key
      setState(next)
    })
  }, [])

  useEffect(() => {
    clearLegacyMemberToken()
    let cancelled = false
    ;(async () => {
      if (!joinCode) return
      try {
        const r = await resolve(joinCode)
        if (cancelled) return
        setSessionId(r.sessionId)
        if (r.pinRequired) setPinRequired(true)
        try {
          const snap = await getSession(r.sessionId)
          if (cancelled) return
          store.applySession(snap)
          setJoined(true)
          await store.connect(r.sessionId, { skipSnapshot: true })
        } catch {
          setJoined(false)
        }
      } catch (e) {
        if (!cancelled) setJoinError((e as Error).message || 'Party not found')
      }
    })()
    return () => {
      cancelled = true
      store.disconnect()
    }
  }, [joinCode])

  const pinReq = state.session?.pinRequired === true
  useEffect(() => {
    if (pinReq) setPinRequired(true)
  }, [pinReq])

  const listenAlong = isListenAlong(state.session)
  useEffect(() => {
    if (!listenAlong || !joined) {
      listenPlayerRef.current?.dispose()
      listenPlayerRef.current = null
      setListenStatus('locked')
      return
    }
    const player = new ListenAlongPlayer(setListenStatus)
    player.setLocalVolume(localListenVolume)
    listenPlayerRef.current = player
    const unbind = player.bind(store)
    return () => {
      unbind()
      player.dispose()
      if (listenPlayerRef.current === player) listenPlayerRef.current = null
    }
    // localListenVolume applied via separate effect
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [listenAlong, joined, state.session?.id])

  useEffect(() => {
    listenPlayerRef.current?.setLocalVolume(listenMuted ? 0 : localListenVolume)
  }, [localListenVolume, listenMuted])

  const showToast = useCallback((msg: string) => {
    setToast(msg)
    if (toastTimer.current) window.clearTimeout(toastTimer.current)
    toastTimer.current = window.setTimeout(() => setToast(''), 2200)
  }, [])

  useEffect(() => {
    return () => {
      if (toastTimer.current) window.clearTimeout(toastTimer.current)
    }
  }, [])

  useEffect(() => {
    return store.onSuggestionResolved((ev) => {
      if (ev.status === 'accepted') showToast('Suggestion accepted')
      else showToast('Suggestion declined')
    })
  }, [showToast])

  useEffect(() => {
    return store.subscribe((next) => {
      if (!next.session) {
        queueKeyRef.current = null
        return
      }
      const key = queueIdentityKey(next.session.queue)
      const { toast, nextPrev } = shouldToastQueueChange(queueKeyRef.current, key)
      queueKeyRef.current = nextPrev
      if (toast) showToast('Queue updated')
    })
  }, [showToast])

  const onJoin = async (e: React.FormEvent) => {
    e.preventDefault()
    if (!sessionId || !joinCode) return
    setJoining(true)
    setJoinError('')
    try {
      const name = displayName.trim() || suggestedGuestDisplayName(joinCode)
      const resp = await join(sessionId, {
        joinCode,
        pin: pin || undefined,
        displayName: name,
      })
      setStoredMemberId(resp.memberId)
      setMemberId(resp.memberId)
      store.applySession(resp.session)
      setJoined(true)
      await store.connect(sessionId, { skipSnapshot: true })
    } catch (err) {
      const msg = (err as Error).message || 'Join failed'
      setJoinError(msg)
      if (/invalid pin/i.test(msg) || (err as Error & { status?: number }).status === 403) {
        setPinRequired(true)
      }
    } finally {
      setJoining(false)
    }
  }

  const withMutation = async (
    fn: () => Promise<unknown>,
    scope: 'queue' | 'transport' = 'queue',
    successToast?: string,
  ) => {
    if (!state.session) return false
    const setBusy = scope === 'transport' ? setTransportBusy : setQueueBusy
    setBusy(true)
    try {
      const next = (await fn()) as { revision?: number } | undefined
      if (next && 'id' in (next as object)) {
        store.applySession(next as never)
      }
      if (successToast) showToast(successToast)
      return true
    } catch (err) {
      const e = err as Error & { status?: number; session?: typeof state.session }
      if (e.status === 409 && e.session) {
        store.applySession(e.session)
        showToast('Updated — try again')
      } else {
        showToast(e.message || 'Action failed')
      }
      return false
    } finally {
      setBusy(false)
    }
  }

  const session = state.session
  const isHostUser = !!session?.members.some((m) => m.memberId === memberId && m.role === 'host')
  const track = currentTrack(session)
  // Prefer store nodeOnline (updated by projection) so stale lastSeen in React state is OK.
  const nodeOffline = !session?.playbackNode || state.nodeOnline === false
  // Queue mutations must not freeze play/skip (hang-free SPA).
  const transportOk = transportControlsEnabled(transportBusy, nodeOffline)
  const canPlay = transportOk && canControl(session, isHostUser)
  const canNav = transportOk && canSkip(session, isHostUser)

  if (state.ended) {
    return (
      <div className="shell ended">
        <h1>Party ended</h1>
        <p>{state.endedReason === 'idle_ttl' ? 'Timed out from inactivity.' : 'The host ended this party.'}</p>
      </div>
    )
  }

  if (!joined) {
    return (
      <div className="shell join">
        <h1>Join party</h1>
        <p className="muted">Code · {joinCode || '—'}</p>
        <form onSubmit={onJoin} className="join-form">
          <label>
            Display name
            <input
              autoFocus={!pinRequired}
              value={displayName}
              onChange={(e) => setDisplayName(e.target.value)}
              placeholder="Random name — edit if you like"
              maxLength={40}
            />
          </label>
          {(pinRequired || pin) && (
            <label>
              PIN
              <input
                value={pin}
                onChange={(e) => setPin(e.target.value)}
                inputMode="numeric"
                placeholder="Optional PIN"
              />
            </label>
          )}
          {joinError && <p className="error">{joinError}</p>}
          <button type="submit" disabled={joining || !sessionId}>
            {joining ? 'Joining…' : 'Join'}
          </button>
        </form>
      </div>
    )
  }

  const showNow = paneVisible('now', tab, isDesktop)
  const showQueue = paneVisible('queue', tab, isDesktop)
  const showSearch = paneVisible('search', tab, isDesktop)

  return (
    <div className={`shell live ${isDesktop ? 'desktop' : 'mobile'}`}>
      <header className="top">
        <div>
          <strong>Party</strong>
          <span className="muted"> · {session?.members.length ?? 0} listening</span>
        </div>
        {isHostUser && session && (
          <button
            className="icon-btn"
            aria-label="End party"
            disabled={queueBusy || transportBusy}
            onClick={() =>
              withMutation(async () => {
                await endSession(session.id)
                store.disconnect()
                return undefined
              }, 'transport')
            }
          >
            ×
          </button>
        )}
      </header>

      {nodeOffline && (
        <div className="banner" role="status">
          Host offline — queue edits OK, transport paused
        </div>
      )}
      {!state.connected && !nodeOffline && (
        <div className="banner reconnect" role="status">
          Reconnecting…
        </div>
      )}

      <main className={`main tab-${tab}`}>
        {showNow && session && (
          <section className="now-pane">
            <div className="art" aria-hidden={!track}>
              <CoverArt sessionId={session.id} coverId={track?.coverId} title={track?.title} size={280} />
            </div>
            <h2 className="title">{track?.title || 'Nothing playing'}</h2>
            <p className="artist">{track?.artist || 'Add songs from Search'}</p>
            <ProgressBar store={store} durationSec={track?.duration} />
            {listenAlong && (
              <div className="listen-along" data-testid="listen-along">
                {listenStatus === 'locked' ? (
                  <button
                    type="button"
                    className="listen-unlock"
                    onClick={() => void listenPlayerRef.current?.unlock()}
                  >
                    Start listening
                  </button>
                ) : (
                  <p className="listen-status" role="status">
                    {listenStatus === 'host_offline'
                      ? 'Host offline — listening paused'
                      : listenStatus === 'catching_up'
                        ? 'Catching up…'
                        : 'Synced'}
                  </p>
                )}
                <div className="listen-volume-row">
                  <button
                    type="button"
                    className="listen-mute"
                    onClick={() => {
                      if (listenMuted) {
                        setListenMuted(false)
                        setLocalListenVolume(listenVolumeBeforeMute.current || 1)
                      } else {
                        listenVolumeBeforeMute.current = localListenVolume || 1
                        setListenMuted(true)
                      }
                    }}
                    aria-pressed={listenMuted}
                  >
                    {listenMuted ? 'Unmute' : 'Mute'}
                  </button>
                  <label className="volume compact">
                    <span className="volume-label">
                      Your volume {Math.round((listenMuted ? 0 : localListenVolume) * 100)}%
                    </span>
                    <input
                      type="range"
                      min={0}
                      max={1}
                      step={0.01}
                      value={listenMuted ? 0 : localListenVolume}
                      onChange={(e) => {
                        const v = Number(e.target.value)
                        setLocalListenVolume(v)
                        if (v > 0 && listenMuted) setListenMuted(false)
                      }}
                      aria-label="Local listen-along volume"
                    />
                  </label>
                </div>
              </div>
            )}
            {/* C5: host speaker volume — Mode A only. */}
            {!listenAlong && (
              <VolumeControl
                volume={session.transport.volume ?? 1}
                disabled={!canPlay}
                onChange={(volume) =>
                  void transportOp(session.id, {
                    op: 'setVolume',
                    volume,
                    expectedRevision: session.revision,
                    clientTag: clientTag(),
                  })
                    .then((next) => {
                      if (next && 'id' in next) store.applySession(next as never)
                    })
                    .catch((err: Error & { status?: number; session?: typeof session }) => {
                      if (err.status === 409 && err.session) {
                        store.applySession(err.session)
                        showToast('Updated — try again')
                      } else {
                        showToast(err.message || 'Volume failed')
                      }
                    })
                }
              />
            )}
            {isDesktop && !listenAlong && (
              <TransportBar
                playing={session.transport.state === 'playing'}
                canPlay={canPlay}
                canNav={canNav}
                onPrev={() =>
                  withMutation(
                    () =>
                      transportOp(session.id, {
                        op: 'previous',
                        expectedRevision: session.revision,
                        clientTag: clientTag(),
                      }),
                    'transport',
                    'Previous',
                  )
                }
                onToggle={() =>
                  withMutation(
                    () =>
                      transportOp(session.id, {
                        op: session.transport.state === 'playing' ? 'pause' : 'play',
                        expectedRevision: session.revision,
                        clientTag: clientTag(),
                      }),
                    'transport',
                  )
                }
                onNext={() =>
                  withMutation(
                    () =>
                      transportOp(session.id, {
                        op: 'skip',
                        expectedRevision: session.revision,
                        clientTag: clientTag(),
                      }),
                    'transport',
                    'Skipped',
                  )
                }
              />
            )}
          </section>
        )}

        {showQueue && session && (
          <section className="queue-pane">
            <div className="section-head">
              <h3>Queue ({session.queue.length})</h3>
            </div>
            {!session.queue.length ? (
              <p className="empty">
                Queue is empty.{' '}
                <button className="link" onClick={() => setTab('search')}>
                  Search the library
                </button>
              </p>
            ) : (
              <ul className="list">
                {session.queue.map((q, i) => {
                  const now = currentTrack(session)
                  const active =
                    now != null
                      ? q.entryId === now.entryId
                      : q.entryId === session.transport.entryId
                  return (
                  <QueueRow
                    key={q.entryId}
                    sessionId={session.id}
                    entry={q}
                    index={i}
                    active={active}
                    playing={active && session.transport.state === 'playing'}
                    canReorder={!listenAlong && canReorder(session, isHostUser)}
                    busy={queueBusy}
                    isLast={i === session.queue.length - 1}
                    onMove={(toIndex) =>
                      withMutation(
                        () =>
                          queueOp(session.id, {
                            op: 'move',
                            entryId: q.entryId,
                            toIndex,
                            expectedRevision: session.revision,
                            clientTag: clientTag(),
                          }),
                        'queue',
                        'Moved',
                      )
                    }
                    onRemove={() =>
                      withMutation(
                        () =>
                          queueOp(session.id, {
                            op: 'remove',
                            entryId: q.entryId,
                            expectedRevision: session.revision,
                            clientTag: clientTag(),
                          }),
                        'queue',
                        'Removed',
                      )
                    }
                  />
                  )
                })}
              </ul>
            )}
          </section>
        )}

        {showSearch && session && (
          <SearchPane
            sessionId={session.id}
            busy={queueBusy}
            suggestOnly={listenAlong}
            onAdd={async (trackId, band) => {
              const ok = await withMutation(
                () =>
                  queueOp(session.id, {
                    op: 'add',
                    trackId,
                    band,
                    expectedRevision: session.revision,
                    clientTag: clientTag(),
                  }),
                'queue',
                band === 'PRIORITY' ? 'Playing next' : 'Added to queue',
              )
              return !!ok
            }}
            onSuggest={async (trackId) => {
              setQueueBusy(true)
              try {
                await suggestTrack(session.id, trackId)
                showToast('Suggested to host')
                return true
              } catch (err) {
                showToast((err as Error).message || 'Suggest failed')
                return false
              } finally {
                setQueueBusy(false)
              }
            }}
          />
        )}
      </main>

      {!isDesktop && session && !listenAlong && (
        <div className="sticky-transport">
          <TransportBar
            playing={session.transport.state === 'playing'}
            canPlay={canPlay}
            canNav={canNav}
            onPrev={() =>
              withMutation(
                () =>
                  transportOp(session.id, {
                    op: 'previous',
                    expectedRevision: session.revision,
                    clientTag: clientTag(),
                  }),
                'transport',
                'Previous',
              )
            }
            onToggle={() =>
              withMutation(
                () =>
                  transportOp(session.id, {
                    op: session.transport.state === 'playing' ? 'pause' : 'play',
                    expectedRevision: session.revision,
                    clientTag: clientTag(),
                  }),
                'transport',
              )
            }
            onNext={() =>
              withMutation(
                () =>
                  transportOp(session.id, {
                    op: 'skip',
                    expectedRevision: session.revision,
                    clientTag: clientTag(),
                  }),
                'transport',
                'Skipped',
              )
            }
          />
        </div>
      )}

      {!isDesktop && (
        <nav className="bottom-nav" aria-label="Primary">
          {([
            ['now', 'Now'],
            ['queue', 'Queue'],
            ['search', 'Search'],
          ] as const).map(([id, label]) => (
            <button key={id} className={tab === id ? 'active' : ''} onClick={() => setTab(id)}>
              {label}
            </button>
          ))}
        </nav>
      )}

      {toast && (
        <div className="toast" role="status">
          {toast}
        </div>
      )}
    </div>
  )
}

const TransportBar = memo(function TransportBar({
  playing,
  canPlay,
  canNav,
  onPrev,
  onToggle,
  onNext,
}: {
  playing: boolean
  canPlay: boolean
  canNav: boolean
  onPrev: () => void
  onToggle: () => void
  onNext: () => void
}) {
  return (
    <div className="transport">
      <button aria-label="Previous track" title="Previous track" disabled={!canNav} onClick={onPrev}>
        ⏮
      </button>
      <button
        className="primary"
        aria-label={playing ? 'Pause' : 'Play'}
        title={playing ? 'Pause' : 'Play'}
        disabled={!canPlay}
        onClick={onToggle}
      >
        {playing ? '⏸' : '▶'}
      </button>
      <button aria-label="Next track" title="Next track" disabled={!canNav} onClick={onNext}>
        ⏭
      </button>
    </div>
  )
})

const VolumeControl = memo(function VolumeControl({
  volume,
  disabled,
  onChange,
  compact = false,
}: {
  volume: number
  disabled: boolean
  onChange: (volume: number) => void
  compact?: boolean
}) {
  const [local, setLocal] = useState(volume)
  const debounceRef = useRef<number | null>(null)
  useEffect(() => {
    setLocal(volume)
  }, [volume])
  useEffect(() => {
    return () => {
      if (debounceRef.current) window.clearTimeout(debounceRef.current)
    }
  }, [])
  const pct = Math.round(local * 100)
  return (
    <label className={`volume ${compact ? 'compact' : ''}`}>
      <span className="volume-label">Volume {pct}%</span>
      <input
        type="range"
        min={0}
        max={100}
        step={1}
        value={pct}
        disabled={disabled}
        aria-label="Host speaker volume"
        title="Adjust volume on the host phone / speaker"
        onChange={(e) => {
          const next = Number(e.target.value) / 100
          setLocal(next)
          if (debounceRef.current) window.clearTimeout(debounceRef.current)
          debounceRef.current = window.setTimeout(() => onChange(next), 160)
        }}
      />
    </label>
  )
})

const QueueRow = memo(function QueueRow({
  sessionId,
  entry,
  index,
  active,
  playing,
  canReorder: allowReorder,
  busy,
  isLast,
  onMove,
  onRemove,
}: {
  sessionId: string
  entry: QueueEntry
  index: number
  active: boolean
  playing: boolean
  canReorder: boolean
  busy: boolean
  isLast: boolean
  onMove: (toIndex: number) => void
  onRemove: () => void
}) {
  const rowRef = useRef<HTMLLIElement | null>(null)
  const bandLabel = entry.band === 'PRIORITY' ? 'Play next' : entry.band === 'LATE' ? 'Later' : ''

  useEffect(() => {
    if (!active || !rowRef.current) return
    rowRef.current.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
  }, [active, entry.entryId])

  return (
    <li
      ref={rowRef}
      className={active ? 'active now-playing' : ''}
      aria-current={active ? 'true' : undefined}
    >
      <span className="idx">{index + 1}</span>
      <div className="list-thumb" aria-hidden>
        <CoverArt
          sessionId={sessionId}
          coverId={entry.coverId}
          title={entry.title}
          size={56}
          className="list-thumb-art"
        />
      </div>
      <div className="meta">
        <div className="t">
          {entry.title || entry.trackId}
          {active && (
            <span className="now-chip" aria-hidden>
              {playing ? '▶' : '❚❚'} Now playing
            </span>
          )}
        </div>
        <div className="a">
          {entry.artist || 'Unknown'}
          {bandLabel ? ` · ${bandLabel}` : ''}
          {entry.queuedBy ? ` · ${entry.queuedBy.slice(0, 8)}` : ''}
        </div>
      </div>
      {allowReorder && (
        <div className="row-actions labeled">
          <button
            aria-label={`Move ${entry.title || 'track'} up`}
            title="Move earlier in the party queue"
            disabled={busy || index === 0}
            onClick={() => onMove(index - 1)}
          >
            Up
          </button>
          <button
            aria-label={`Move ${entry.title || 'track'} down`}
            title="Move later in the party queue"
            disabled={busy || isLast}
            onClick={() => onMove(index + 1)}
          >
            Down
          </button>
          <button
            className="danger-action"
            aria-label={`Remove ${entry.title || 'track'}`}
            title="Remove from the party queue"
            disabled={busy}
            onClick={onRemove}
          >
            Remove
          </button>
        </div>
      )}
    </li>
  )
})

const SearchPane = memo(function SearchPane({
  sessionId,
  onAdd,
  onSuggest,
  busy,
  suggestOnly = false,
}: {
  sessionId: string
  busy: boolean
  suggestOnly?: boolean
  onAdd: (trackId: string, band?: 'CONTEXT' | 'PRIORITY') => Promise<boolean>
  onSuggest?: (trackId: string) => Promise<boolean>
}) {
  const [q, setQ] = useState('')
  const [result, setResult] = useState<LibrarySearchResult | null>(null)
  const [album, setAlbum] = useState<{ album: LibraryAlbum; tracks: LibrarySong[] } | null>(null)
  const [loading, setLoading] = useState(false)
  const [err, setErr] = useState('')

  useEffect(() => {
    if (!q.trim()) {
      setResult(null)
      return
    }
    const t = window.setTimeout(async () => {
      setLoading(true)
      setErr('')
      try {
        const res = await searchLibrary(sessionId, q.trim())
        setResult(res)
        setAlbum(null)
      } catch (e) {
        setErr((e as Error).message)
      } finally {
        setLoading(false)
      }
    }, 300)
    return () => window.clearTimeout(t)
  }, [q, sessionId])

  return (
    <section className="search-pane">
      <label className="search-box">
        <span aria-hidden>🔍</span>
        <input
          value={q}
          onChange={(e) => setQ(e.target.value)}
          placeholder="Search library…"
          aria-label="Search library"
        />
      </label>
      <p className="action-legend muted">
        {suggestOnly ? (
          <>
            <strong>Suggest</strong> sends a play request to the host — they choose Play now, Play next,
            Add, or Decline.
          </>
        ) : (
          <>
            <strong>Queue</strong> appends at the end · <strong>Play next</strong> inserts after the
            current song (neither interrupts what’s playing).
          </>
        )}
      </p>
      {loading && <p className="muted">Searching…</p>}
      {err && <p className="error">{err}</p>}

      {album ? (
        <div>
          <button className="link" onClick={() => setAlbum(null)}>
            ← Back
          </button>
          <div className="album-head">
            <div className="list-thumb lg" aria-hidden>
              <CoverArt
                sessionId={sessionId}
                coverId={album.album.coverId}
                title={album.album.name}
                size={96}
                className="list-thumb-art"
              />
            </div>
            <h3>
              {album.album.name}
              <span className="a"> · {album.album.artist}</span>
            </h3>
          </div>
          <ul className="list">
            {album.tracks.map((s) => (
              <SongRow
                key={s.id}
                sessionId={sessionId}
                song={s}
                busy={busy}
                suggestOnly={suggestOnly}
                onAdd={onAdd}
                onSuggest={onSuggest}
              />
            ))}
          </ul>
        </div>
      ) : (
        result && (
          <div className="search-results">
            {!!result.artists?.length && (
              <>
                <h3>Artists</h3>
                <ul className="list">
                  {result.artists.map((a) => (
                    <ArtistRow
                      key={a.id}
                      sessionId={sessionId}
                      artist={a}
                      onPick={() => setQ(a.name)}
                    />
                  ))}
                </ul>
              </>
            )}
            {!!result.songs.length && (
              <>
                <h3>Songs</h3>
                <ul className="list">
                  {result.songs.map((s) => (
                    <SongRow
                      key={s.id}
                      sessionId={sessionId}
                      song={s}
                      busy={busy}
                      suggestOnly={suggestOnly}
                      onAdd={onAdd}
                      onSuggest={onSuggest}
                    />
                  ))}
                </ul>
              </>
            )}
            {!!result.albums.length && (
              <>
                <h3>Albums</h3>
                <ul className="list">
                  {result.albums.map((a) => (
                    <li key={a.id}>
                      <button
                        className="row-btn"
                        onClick={async () => {
                          try {
                            const detail = await getAlbum(sessionId, a.id)
                            setAlbum({ album: detail, tracks: detail.tracks })
                          } catch (e) {
                            setErr((e as Error).message)
                          }
                        }}
                      >
                        <div className="list-thumb" aria-hidden>
                          <CoverArt
                            sessionId={sessionId}
                            coverId={a.coverId}
                            title={a.name}
                            size={56}
                            className="list-thumb-art"
                          />
                        </div>
                        <div className="meta">
                          <div className="t">{a.name}</div>
                          <div className="a">{a.artist}</div>
                        </div>
                        <span>›</span>
                      </button>
                    </li>
                  ))}
                </ul>
              </>
            )}
            {!result.songs.length &&
              !result.albums.length &&
              !result.artists?.length && <p className="empty">No results</p>}
          </div>
        )
      )}
    </section>
  )
})

function ArtistRow({
  sessionId,
  artist,
  onPick,
}: {
  sessionId: string
  artist: LibraryArtist
  onPick: () => void
}) {
  return (
    <li>
      <button className="row-btn" onClick={onPick} title={`Search ${artist.name}`}>
        <div className="list-thumb artist" aria-hidden>
          <CoverArt
            sessionId={sessionId}
            coverId={artist.coverId}
            title={artist.name}
            size={56}
            className="list-thumb-art"
            round
          />
        </div>
        <div className="meta">
          <div className="t">{artist.name}</div>
          <div className="a">Artist</div>
        </div>
        <span>›</span>
      </button>
    </li>
  )
}

function SongRow({
  sessionId,
  song,
  busy,
  suggestOnly = false,
  onAdd,
  onSuggest,
}: {
  sessionId: string
  song: LibrarySong
  busy: boolean
  suggestOnly?: boolean
  onAdd: (trackId: string, band?: 'CONTEXT' | 'PRIORITY') => Promise<boolean>
  onSuggest?: (trackId: string) => Promise<boolean>
}) {
  const [feedback, setFeedback] = useState<'queue' | 'next' | 'suggest' | null>(null)
  const feedbackTimer = useRef<number | null>(null)

  useEffect(() => {
    return () => {
      if (feedbackTimer.current) window.clearTimeout(feedbackTimer.current)
    }
  }, [])

  const flash = (kind: 'queue' | 'next' | 'suggest') => {
    setFeedback(kind)
    if (feedbackTimer.current) window.clearTimeout(feedbackTimer.current)
    feedbackTimer.current = window.setTimeout(() => setFeedback(null), 1000)
  }

  return (
    <li>
      <div className="list-thumb" aria-hidden>
        <CoverArt
          sessionId={sessionId}
          coverId={song.coverId}
          title={song.title}
          size={56}
          className="list-thumb-art"
        />
      </div>
      <div className="meta">
        <div className="t">{song.title}</div>
        <div className="a">{song.artist}</div>
      </div>
      <div className="row-actions labeled">
        {suggestOnly ? (
          <button
            className="accent-action"
            aria-label={`Suggest ${song.title}`}
            title="Suggest this track to the host"
            disabled={busy || feedback !== null || !onSuggest}
            onClick={() => {
              void onSuggest?.(song.id).then((ok) => {
                if (ok) flash('suggest')
              })
            }}
          >
            {feedback === 'suggest' ? 'Sent' : 'Suggest'}
          </button>
        ) : (
          <>
            <button
              aria-label={`Queue ${song.title} at end`}
              title="Append to the end of the party queue — does not interrupt the current song"
              disabled={busy || feedback !== null}
              onClick={() => {
                void onAdd(song.id, 'CONTEXT').then((ok) => {
                  if (ok) flash('queue')
                })
              }}
            >
              {feedback === 'queue' ? 'Queued' : 'Queue'}
            </button>
            <button
              className="accent-action"
              aria-label={`Play ${song.title} next`}
              title="Insert after the current song — plays next without stopping now"
              disabled={busy || feedback !== null}
              onClick={() => {
                void onAdd(song.id, 'PRIORITY').then((ok) => {
                  if (ok) flash('next')
                })
              }}
            >
              {feedback === 'next' ? 'Next' : 'Play next'}
            </button>
          </>
        )}
      </div>
    </li>
  )
}

