import { memo, useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  clearLegacyMemberToken,
  clientTag,
  endSession,
  getAlbum,
  getArtist,
  getJoinCodeFromPath,
  getSession,
  getStoredMemberId,
  join,
  listSuggestions,
  queueOp,
  resolve,
  searchLibrary,
  setStoredMemberId,
  suggestAlbum,
  suggestionResolvedToast,
  suggestTrack,
  transportOp,
  type Suggestion,
} from './api'
import { CoverArt } from './CoverArt'
import { suggestedGuestDisplayName } from './guestDisplayName'
import { joinErrorRequiresPin } from './joinPinRequired'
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
  LibraryAlbumDetail,
  LibraryArtist,
  LibraryArtistDetail,
  LibrarySearchResult,
  LibrarySong,
  Member,
  QueueEntry,
  Tab,
} from './types'
import {
  isSearchDepthState,
  flattenSearchDepth,
  isFlatteningSearchDepth,
  noteSearchDepthPop,
  pushSearchDepth,
  replaceSearchResults,
  shouldHandleSearchPopstate,
} from './searchHistory'
import { DESKTOP_MQ, paneVisible, useMediaQuery } from './useMediaQuery'
import './App.css'

const store = new SessionStore()

export default function App() {
  const joinCode = useMemo(() => getJoinCodeFromPath(), [])
  const isDesktop = useMediaQuery(DESKTOP_MQ)
  const [state, setState] = useState<SessionState>(store.getState())
  const [joined, setJoined] = useState(false)
  const [memberId, setMemberId] = useState(() => getStoredMemberId())
  const [displayName, setDisplayName] = useState('')
  const [pin, setPin] = useState('')
  const [joining, setJoining] = useState(false)
  const [joinError, setJoinError] = useState('')
  const [resolvingParty, setResolvingParty] = useState(!!joinCode)
  const [pinRequired, setPinRequired] = useState(false)
  const [sessionId, setSessionId] = useState('')
  const [tab, setTab] = useState<Tab>('now')
  const [peopleOpen, setPeopleOpen] = useState(false)
  const [endConfirmOpen, setEndConfirmOpen] = useState(false)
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
  const queueToastSuppressUntil = useRef(0)
  const [mySuggestions, setMySuggestions] = useState<Suggestion[]>([])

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
      if (!joinCode) {
        setResolvingParty(false)
        return
      }
      setResolvingParty(true)
      try {
        const r = await resolve(joinCode)
        if (cancelled) return
        setSessionId(r.sessionId)
        setDisplayName(suggestedGuestDisplayName(joinCode))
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
      } finally {
        if (!cancelled) setResolvingParty(false)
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
    if (!listenAlong || !joined || state.ended) {
      listenPlayerRef.current?.dispose()
      listenPlayerRef.current = null
      setListenStatus('locked')
      return
    }
    const player = new ListenAlongPlayer(setListenStatus)
    player.setLocalVolume(listenMuted ? 0 : localListenVolume)
    listenPlayerRef.current = player
    const unbind = player.bind(store)
    return () => {
      unbind()
      player.dispose()
      if (listenPlayerRef.current === player) listenPlayerRef.current = null
    }
    // localListenVolume / mute applied via separate effect
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [listenAlong, joined, state.session?.id, state.ended])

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
      queueToastSuppressUntil.current = Date.now() + 1600
      showToast(suggestionResolvedToast(ev))
      setMySuggestions((prev) =>
        prev.map((s) =>
          s.id === ev.suggestionId
            ? {
                ...s,
                status: ev.status === 'declined' ? 'declined' : 'accepted',
              }
            : s,
        ),
      )
    })
  }, [showToast])

  useEffect(() => {
    return store.subscribe((next) => {
      if (!next.session) {
        queueKeyRef.current = null
        return
      }
      const key = queueIdentityKey(next.session.queue)
      const { toast, nextPrev } = shouldToastQueueChange(
        queueKeyRef.current,
        key,
        Date.now(),
        queueToastSuppressUntil.current,
      )
      queueKeyRef.current = nextPrev
      if (toast) showToast('Queue updated')
    })
  }, [showToast])

  useEffect(() => {
    if (!joined || !sessionId || !memberId) return
    let cancelled = false
    ;(async () => {
      try {
        const res = await listSuggestions(sessionId)
        if (cancelled) return
        const mine = (res.suggestions || []).filter((s) => s.suggestedByMemberId === memberId)
        setMySuggestions(mine)
      } catch {
        /* non-fatal — strip stays empty */
      }
    })()
    return () => {
      cancelled = true
    }
  }, [joined, sessionId, memberId])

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
      // Only invalid PIN should surface the PIN field. Party/server full and
      // invalid join code are also 403 and must keep the error text only.
      if (joinErrorRequiresPin(msg)) {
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

  if (!joinCode) {
    return (
      <div className="shell join">
        <h1>No party</h1>
        <p className="muted" role="status">
          This link does not open a party.
        </p>
      </div>
    )
  }

  if (state.ended) {
    return (
      <div className="shell ended">
        <h1>Party ended</h1>
        <p>{state.endedReason === 'idle_ttl' ? 'Timed out from inactivity.' : 'The host ended this party.'}</p>
      </div>
    )
  }

  if (!joined && !sessionId) {
    return (
      <div className="shell join">
        <h1>{resolvingParty ? 'Join party' : 'No party'}</h1>
        {resolvingParty ? (
          <p className="muted" role="status" data-testid="join-resolving">
            Looking up party…
          </p>
        ) : (
          <p className="error" role="alert">
            {joinError.trim() && !/not found/i.test(joinError)
              ? joinError.trim()
              : 'This party is not open.'}
          </p>
        )}
      </div>
    )
  }

  if (!joined) {
    return (
      <div className="shell join">
        <h1>Join party</h1>
        <p className="muted">Code · {joinCode}</p>
        {resolvingParty && !joinError && (
          <p className="muted" role="status" data-testid="join-resolving">
            Looking up party…
          </p>
        )}
        <form onSubmit={onJoin} className="join-form">
          <label>
            Display name
            <input
              autoFocus={!pinRequired && !resolvingParty}
              value={displayName}
              onChange={(e) => setDisplayName(e.target.value)}
              placeholder="Random name — edit if you like"
              maxLength={40}
              disabled={resolvingParty}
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
                disabled={resolvingParty}
              />
            </label>
          )}
          {joinError && <p className="error">{joinError}</p>}
          <button type="submit" disabled={joining || resolvingParty || !sessionId}>
            {resolvingParty ? 'Looking up…' : joining ? 'Joining…' : 'Join'}
          </button>
        </form>
      </div>
    )
  }

  const showNow = paneVisible('now', tab, isDesktop)
  const showQueue = paneVisible('queue', tab, isDesktop)
  const showSearch = paneVisible('search', tab, isDesktop)

  return (
    <div
      className={`shell live ${isDesktop ? 'desktop' : 'mobile'}${listenAlong ? ' mode-b' : ' mode-a'}`}
    >
      <header className="top">
        <div>
          <strong>Party</strong>
          <span className="muted mode-chip" data-testid="party-mode-chip">
            {' '}
            · {listenAlong ? 'Listen along' : 'Shared speaker'}
          </span>
          <button
            type="button"
            className="linkish muted people-trigger"
            aria-label="Show people in this party"
            onClick={() => setPeopleOpen(true)}
          >
            · {session?.members.length ?? 0} listening
          </button>
        </div>
        {isHostUser && session && (
          <button
            className="icon-btn"
            aria-label="End party"
            disabled={queueBusy || transportBusy}
            onClick={() => setEndConfirmOpen(true)}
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
            <ProgressBar
              store={store}
              durationSec={track?.duration}
              disabled={transportBusy}
              onSeek={
                !listenAlong &&
                canControl(session, isHostUser) &&
                !nodeOffline &&
                (track?.duration ?? 0) > 0
                  ? (positionMs) =>
                      withMutation(
                        () =>
                          transportOp(session.id, {
                            op: 'seek',
                            positionMs,
                            expectedRevision: session.revision,
                            clientTag: clientTag(),
                          }),
                        'transport',
                      )
                  : undefined
              }
            />
            {listenAlong && mySuggestions.length > 0 && (
              <GuestSuggestionsStrip suggestions={mySuggestions} />
            )}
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
                    queuedByLabel={memberLabel(session.members, q.queuedBy)}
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

        {session && (
          <SearchPane
            sessionId={session.id}
            busy={queueBusy}
            suggestOnly={listenAlong}
            active={showSearch}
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
                const created = await suggestTrack(session.id, trackId)
                setMySuggestions((prev) => {
                  const withoutSame = prev.filter(
                    (s) => !(s.status === 'pending' && s.suggestedByMemberId === created.suggestedByMemberId),
                  )
                  return [...withoutSame, created]
                })
                showToast('Suggested to host')
                return true
              } catch (err) {
                showToast((err as Error).message || 'Suggest failed')
                return false
              } finally {
                setQueueBusy(false)
              }
            }}
            onSuggestAlbum={async (albumId) => {
              setQueueBusy(true)
              try {
                const created = await suggestAlbum(session.id, albumId)
                setMySuggestions((prev) => {
                  const withoutSame = prev.filter(
                    (s) => !(s.status === 'pending' && s.suggestedByMemberId === created.suggestedByMemberId),
                  )
                  return [...withoutSame, created]
                })
                showToast('Album suggested to host')
                return true
              } catch (err) {
                showToast((err as Error).message || 'Suggest failed')
                return false
              } finally {
                setQueueBusy(false)
              }
            }}
            onAddAlbum={async (trackIds, band) => {
              if (!trackIds.length) return false
              setQueueBusy(true)
              try {
                for (const trackId of trackIds) {
                  const sess = store.getState().session
                  if (!sess) throw new Error('No session')
                  const next = await queueOp(sess.id, {
                    op: 'add',
                    trackId,
                    band,
                    expectedRevision: sess.revision,
                    clientTag: clientTag(),
                  })
                  if (next && 'id' in (next as object)) {
                    store.applySession(next as never)
                  }
                }
                showToast(band === 'PRIORITY' ? 'Album playing next' : 'Album queued')
                return true
              } catch (err) {
                const e = err as Error & { status?: number; session?: typeof session }
                if (e.status === 409 && e.session) {
                  store.applySession(e.session)
                  showToast('Updated — try again')
                } else {
                  showToast(e.message || 'Album queue failed')
                }
                return false
              } finally {
                setQueueBusy(false)
              }
            }}
          />
        )}
      </main>

      {!isDesktop && session && (
        <MiniPlayer
          sessionId={session.id}
          title={track?.title || 'Nothing playing'}
          artist={track?.artist || (listenAlong ? 'Open Now to listen' : 'Add songs from Search')}
          coverId={track?.coverId}
          durationSec={track?.duration}
          store={store}
          listenAlong={listenAlong}
          listenStatus={listenStatus}
          playing={session.transport.state === 'playing'}
          canPlay={canPlay}
          canNav={canNav}
          onFocusNow={() => setTab('now')}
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

      {!isDesktop && (
        <nav className="bottom-nav" aria-label="Primary" role="tablist">
          {([
            ['now', 'Now'],
            ['queue', 'Queue'],
            ['search', 'Search'],
          ] as const).map(([id, label]) => (
            <button
              key={id}
              type="button"
              role="tab"
              id={`party-tab-${id}`}
              aria-selected={tab === id}
              aria-controls={`party-panel-${id}`}
              className={tab === id ? 'active' : ''}
              onClick={() => setTab(id)}
            >
              {label}
            </button>
          ))}
        </nav>
      )}

      {peopleOpen && session && (
        <PeopleSheet members={session.members} onClose={() => setPeopleOpen(false)} />
      )}

      {endConfirmOpen && session && (
        <EndPartyConfirm
          busy={queueBusy || transportBusy}
          onCancel={() => setEndConfirmOpen(false)}
          onConfirm={() => {
            setEndConfirmOpen(false)
            void withMutation(async () => {
              await endSession(session.id)
              store.disconnect()
              return undefined
            }, 'transport')
          }}
        />
      )}

      {toast && (
        <div className="toast" role="status">
          {toast}
        </div>
      )}
    </div>
  )
}

function memberLabel(members: Member[], queuedBy: string): string {
  if (!queuedBy) return ''
  const byId = members.find((m) => m.memberId === queuedBy)
  if (byId) return byId.displayName || byId.username || queuedBy.slice(0, 8)
  const byUser = members.find((m) => m.username === queuedBy)
  if (byUser) return byUser.displayName || byUser.username
  return queuedBy.slice(0, 8)
}

const PeopleSheet = memo(function PeopleSheet({
  members,
  onClose,
}: {
  members: Member[]
  onClose: () => void
}) {
  const dialogRef = useRef<HTMLDivElement>(null)
  const ordered = useMemo(
    () =>
      [...members].sort((a, b) => {
        if (a.role !== b.role) return a.role === 'host' ? -1 : 1
        return String(a.joinedAt).localeCompare(String(b.joinedAt))
      }),
    [members],
  )
  useEffect(() => {
    const prev = document.activeElement as HTMLElement | null
    dialogRef.current?.querySelector<HTMLElement>('button')?.focus()
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', onKey)
    return () => {
      window.removeEventListener('keydown', onKey)
      prev?.focus?.()
    }
  }, [onClose])
  return (
    <div className="sheet-backdrop" role="presentation" onClick={onClose}>
      <div
        ref={dialogRef}
        className="people-sheet"
        role="dialog"
        aria-modal="true"
        aria-label="People in this party"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="section-head">
          <h3>People ({members.length})</h3>
          <button type="button" className="icon-btn" aria-label="Close" onClick={onClose}>
            ×
          </button>
        </div>
        <ul className="people-list">
          {ordered.map((m) => (
            <li key={m.memberId}>
              <div className="people-name">{m.displayName || m.username || 'Guest'}</div>
              <div className="people-meta muted">
                {m.role === 'host' ? 'Host' : 'Guest'}
              </div>
            </li>
          ))}
        </ul>
      </div>
    </div>
  )
})

const EndPartyConfirm = memo(function EndPartyConfirm({
  busy,
  onCancel,
  onConfirm,
}: {
  busy: boolean
  onCancel: () => void
  onConfirm: () => void
}) {
  const dialogRef = useRef<HTMLDivElement>(null)
  useEffect(() => {
    dialogRef.current?.querySelector<HTMLElement>('button')?.focus()
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onCancel()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onCancel])
  return (
    <div className="sheet-backdrop" role="presentation" onClick={onCancel}>
      <div
        ref={dialogRef}
        className="confirm-sheet"
        role="dialog"
        aria-modal="true"
        aria-labelledby="end-party-title"
        onClick={(e) => e.stopPropagation()}
      >
        <h3 id="end-party-title">End party?</h3>
        <p className="muted">Guests lose the party link and control. Local playback on the host continues.</p>
        <div className="confirm-actions">
          <button type="button" className="ghost" onClick={onCancel} disabled={busy}>
            Cancel
          </button>
          <button type="button" className="danger" onClick={onConfirm} disabled={busy}>
            End party
          </button>
        </div>
      </div>
    </div>
  )
})

const GuestSuggestionsStrip = memo(function GuestSuggestionsStrip({
  suggestions,
}: {
  suggestions: Suggestion[]
}) {
  const pending = suggestions.filter((s) => s.status === 'pending')
  const recent = suggestions
    .filter((s) => s.status !== 'pending')
    .slice(-3)
    .reverse()
  if (pending.length === 0 && recent.length === 0) return null
  return (
    <div className="guest-suggestions" data-testid="guest-suggestions">
      <h3>Your suggestions</h3>
      {pending.length > 0 && (
        <ul>
          {pending.map((s) => (
            <li key={s.id}>
              <span>{s.title || s.trackId || s.albumId || 'Suggestion'}</span>
              <span className="muted">Pending</span>
            </li>
          ))}
        </ul>
      )}
      {recent.length > 0 && (
        <ul>
          {recent.map((s) => (
            <li key={s.id}>
              <span>{s.title || s.trackId || s.albumId || 'Suggestion'}</span>
              <span className="muted">{s.status === 'declined' ? 'Declined' : 'Accepted'}</span>
            </li>
          ))}
        </ul>
      )}
    </div>
  )
})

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

function listenStatusLabel(status: ListenAlongStatus): string {
  if (status === 'locked') return 'Start listening'
  if (status === 'host_offline') return 'Host offline'
  if (status === 'catching_up') return 'Catching up…'
  return 'Listening'
}

const MiniPlayer = memo(function MiniPlayer({
  sessionId,
  title,
  artist,
  coverId,
  durationSec,
  store,
  listenAlong,
  listenStatus,
  playing,
  canPlay,
  canNav,
  onFocusNow,
  onPrev,
  onToggle,
  onNext,
}: {
  sessionId: string
  title: string
  artist: string
  coverId?: string
  durationSec?: number
  store: SessionStore
  listenAlong: boolean
  listenStatus: ListenAlongStatus
  playing: boolean
  canPlay: boolean
  canNav: boolean
  onFocusNow: () => void
  onPrev: () => void
  onToggle: () => void
  onNext: () => void
}) {
  const status = listenStatusLabel(listenStatus)
  return (
    <div
      className={`mini-player${listenAlong ? ' mini-player--listen-along' : ''}`}
      data-testid="mini-player"
    >
      <ProgressBar store={store} durationSec={durationSec} compact />
      <div className="mini-player-row">
        <button
          type="button"
          className="mini-identity"
          onClick={onFocusNow}
          aria-label={listenAlong ? `${title}. ${status}. Open Now` : `${title}. Open Now`}
        >
          <span className="mini-art" aria-hidden>
            <CoverArt
              sessionId={sessionId}
              coverId={coverId}
              title={title}
              size={56}
              className="mini-art-img"
            />
          </span>
          <span className="mini-meta">
            <span className="mini-title">{title}</span>
            <span className="mini-artist">
              {listenAlong ? `${artist} · ${status}` : artist}
            </span>
          </span>
        </button>
        {listenAlong ? (
          <button
            type="button"
            className="mini-listen-cue"
            onClick={onFocusNow}
            aria-label={listenStatus === 'locked' ? 'Start listening — open Now' : 'Listening — open Now'}
          >
            {listenStatus === 'locked' ? 'Listen' : '♪'}
          </button>
        ) : (
          <TransportBar
            playing={playing}
            canPlay={canPlay}
            canNav={canNav}
            onPrev={onPrev}
            onToggle={onToggle}
            onNext={onNext}
          />
        )}
      </div>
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
  queuedByLabel,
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
  queuedByLabel: string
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
          {queuedByLabel ? ` · ${queuedByLabel}` : ''}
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

type SearchView =
  | { kind: 'results' }
  | { kind: 'artist'; detail: LibraryArtistDetail }
  | { kind: 'album'; detail: LibraryAlbumDetail; back: 'results' | 'artist' }

const SearchPane = memo(function SearchPane({
  sessionId,
  onAdd,
  onSuggest,
  onSuggestAlbum,
  onAddAlbum,
  busy,
  suggestOnly = false,
  active = true,
}: {
  sessionId: string
  busy: boolean
  suggestOnly?: boolean
  /** When false, pane stays mounted (state preserved) but is visually/ARIA hidden. */
  active?: boolean
  onAdd: (trackId: string, band?: 'CONTEXT' | 'PRIORITY') => Promise<boolean>
  onSuggest?: (trackId: string) => Promise<boolean>
  onSuggestAlbum?: (albumId: string) => Promise<boolean>
  onAddAlbum?: (trackIds: string[], band: 'CONTEXT' | 'PRIORITY') => Promise<boolean>
}) {
  const [q, setQ] = useState('')
  const [result, setResult] = useState<LibrarySearchResult | null>(null)
  const [view, setView] = useState<SearchView>({ kind: 'results' })
  const [artistCache, setArtistCache] = useState<LibraryArtistDetail | null>(null)
  const [loading, setLoading] = useState(false)
  const [err, setErr] = useState('')
  const [albumActionFeedback, setAlbumActionFeedback] = useState<'suggest' | 'queue' | 'next' | null>(
    null,
  )
  const albumFeedbackTimer = useRef<number | null>(null)
  const viewRef = useRef(view)
  const artistCacheRef = useRef(artistCache)

  useEffect(() => {
    viewRef.current = view
  }, [view])
  useEffect(() => {
    artistCacheRef.current = artistCache
  }, [artistCache])

  useEffect(() => {
    return () => {
      if (albumFeedbackTimer.current) window.clearTimeout(albumFeedbackTimer.current)
    }
  }, [])

  const goBackFromDepth = useCallback(() => {
    const current = viewRef.current
    if (current.kind === 'album') {
      noteSearchDepthPop()
      if (current.back === 'artist' && artistCacheRef.current) {
        setView({ kind: 'artist', detail: artistCacheRef.current })
      } else {
        setView({ kind: 'results' })
        replaceSearchResults()
      }
      return
    }
    if (current.kind === 'artist') {
      noteSearchDepthPop()
      setView({ kind: 'results' })
      replaceSearchResults()
    }
  }, [])

  useEffect(() => {
    const onPop = (ev: PopStateEvent) => {
      if (isFlatteningSearchDepth()) return
      const kind = viewRef.current.kind
      if (!shouldHandleSearchPopstate(ev.state, kind)) return
      goBackFromDepth()
    }
    window.addEventListener('popstate', onPop)
    return () => window.removeEventListener('popstate', onPop)
  }, [goBackFromDepth])

  useEffect(() => {
    if (!q.trim()) {
      setResult(null)
      setView({ kind: 'results' })
      setArtistCache(null)
      flattenSearchDepth()
      return
    }
    let cancelled = false
    const t = window.setTimeout(async () => {
      setLoading(true)
      setErr('')
      const query = q.trim()
      try {
        const res = await searchLibrary(sessionId, query)
        if (cancelled) return
        setResult(res)
        setView({ kind: 'results' })
        setArtistCache(null)
        flattenSearchDepth()
      } catch (e) {
        if (cancelled) return
        setErr((e as Error).message)
      } finally {
        if (!cancelled) setLoading(false)
      }
    }, 300)
    return () => {
      cancelled = true
      window.clearTimeout(t)
    }
  }, [q, sessionId])

  const openAlbum = async (albumId: string, back: 'results' | 'artist') => {
    setLoading(true)
    setErr('')
    try {
      const detail = await getAlbum(sessionId, albumId)
      setView({ kind: 'album', detail, back })
      pushSearchDepth('album')
    } catch (e) {
      setErr((e as Error).message)
    } finally {
      setLoading(false)
    }
  }

  const openArtist = async (artistId: string) => {
    setLoading(true)
    setErr('')
    try {
      const detail = await getArtist(sessionId, artistId)
      setArtistCache(detail)
      setView({ kind: 'artist', detail })
      pushSearchDepth('artist')
    } catch (e) {
      setErr((e as Error).message)
    } finally {
      setLoading(false)
    }
  }

  const flashAlbum = (kind: 'suggest' | 'queue' | 'next') => {
    setAlbumActionFeedback(kind)
    if (albumFeedbackTimer.current) window.clearTimeout(albumFeedbackTimer.current)
    albumFeedbackTimer.current = window.setTimeout(() => setAlbumActionFeedback(null), 1000)
  }

  const goBack = () => {
    if (view.kind !== 'album' && view.kind !== 'artist') return
    // Prefer History so system Back and ← Back stay in sync; fall back if no depth marker.
    if (typeof history !== 'undefined' && isSearchDepthState(history.state)) {
      history.back()
      return
    }
    goBackFromDepth()
  }

  return (
    <section
      className={`search-pane${active ? '' : ' pane-hidden'}`}
      hidden={!active}
      aria-hidden={!active}
    >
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
            Add, or Decline. Suggest album sends the whole album.
          </>
        ) : (
          <>
            <strong>Queue</strong> appends at the end · <strong>Play next</strong> inserts after the
            current song (neither interrupts what’s playing).
          </>
        )}
      </p>
      {loading && <p className="muted">{view.kind === 'results' ? 'Searching…' : 'Loading…'}</p>}
      {err && <p className="error">{err}</p>}
      {!loading && !err && view.kind === 'results' && !result && !q.trim() && (
        <p className="empty" data-testid="search-idle">
          Search artists, albums, or songs
        </p>
      )}

      {view.kind === 'album' ? (
        <div>
          <button className="link" onClick={goBack}>
            ← Back
          </button>
          <div className="album-head">
            <div className="list-thumb lg" aria-hidden>
              <CoverArt
                sessionId={sessionId}
                coverId={view.detail.coverId}
                title={view.detail.name}
                size={96}
                className="list-thumb-art"
              />
            </div>
            <h3>
              {view.detail.name}
              <span className="a"> · {view.detail.artist}</span>
            </h3>
          </div>
          <div className="row-actions labeled album-actions">
            {suggestOnly ? (
              <button
                className="accent-action"
                disabled={busy || albumActionFeedback !== null || !onSuggestAlbum}
                onClick={() => {
                  void onSuggestAlbum?.(view.detail.id).then((ok) => {
                    if (ok) flashAlbum('suggest')
                  })
                }}
              >
                {albumActionFeedback === 'suggest' ? 'Sent' : 'Suggest album'}
              </button>
            ) : (
              <>
                <button
                  disabled={busy || albumActionFeedback !== null || !onAddAlbum}
                  onClick={() => {
                    const ids = view.detail.tracks.map((t) => t.id)
                    void onAddAlbum?.(ids, 'CONTEXT').then((ok) => {
                      if (ok) flashAlbum('queue')
                    })
                  }}
                >
                  {albumActionFeedback === 'queue' ? 'Queued' : 'Queue album'}
                </button>
                <button
                  className="accent-action"
                  disabled={busy || albumActionFeedback !== null || !onAddAlbum}
                  onClick={() => {
                    const ids = view.detail.tracks.map((t) => t.id)
                    void onAddAlbum?.(ids, 'PRIORITY').then((ok) => {
                      if (ok) flashAlbum('next')
                    })
                  }}
                >
                  {albumActionFeedback === 'next' ? 'Next' : 'Play next album'}
                </button>
              </>
            )}
          </div>
          <ul className="list">
            {view.detail.tracks.map((s) => (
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
      ) : view.kind === 'artist' ? (
        <div>
          <button className="link" onClick={goBack}>
            ← Back
          </button>
          <div className="album-head">
            <div className="list-thumb lg artist" aria-hidden>
              <CoverArt
                sessionId={sessionId}
                coverId={view.detail.artist.coverId}
                title={view.detail.artist.name}
                size={96}
                className="list-thumb-art"
                round
              />
            </div>
            <h3>{view.detail.artist.name}</h3>
          </div>
          <h3>Albums</h3>
          {view.detail.albums.length === 0 ? (
            <p className="empty">No albums</p>
          ) : (
            <ul className="list">
              {view.detail.albums.map((a) => (
                <AlbumRow
                  key={a.id}
                  sessionId={sessionId}
                  album={a}
                  busy={busy}
                  suggestOnly={suggestOnly}
                  onOpen={() => void openAlbum(a.id, 'artist')}
                  onSuggestAlbum={onSuggestAlbum}
                  onAddAlbum={onAddAlbum}
                  onError={setErr}
                />
              ))}
            </ul>
          )}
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
                      onPick={() => void openArtist(a.id)}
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
                    <AlbumRow
                      key={a.id}
                      sessionId={sessionId}
                      album={a}
                      busy={busy}
                      suggestOnly={suggestOnly}
                      onOpen={() => void openAlbum(a.id, 'results')}
                      onSuggestAlbum={onSuggestAlbum}
                      onAddAlbum={onAddAlbum}
                      onError={setErr}
                    />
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
      <button className="row-btn" onClick={onPick} title={`Open ${artist.name} albums`}>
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

function AlbumRow({
  sessionId,
  album,
  busy,
  suggestOnly,
  onOpen,
  onSuggestAlbum,
  onAddAlbum,
  onError,
}: {
  sessionId: string
  album: LibraryAlbum
  busy: boolean
  suggestOnly: boolean
  onOpen: () => void
  onSuggestAlbum?: (albumId: string) => Promise<boolean>
  onAddAlbum?: (trackIds: string[], band: 'CONTEXT' | 'PRIORITY') => Promise<boolean>
  onError?: (message: string) => void
}) {
  const [feedback, setFeedback] = useState<'suggest' | 'queue' | 'next' | null>(null)
  const timer = useRef<number | null>(null)
  useEffect(() => {
    return () => {
      if (timer.current) window.clearTimeout(timer.current)
    }
  }, [])
  const flash = (kind: 'suggest' | 'queue' | 'next') => {
    setFeedback(kind)
    if (timer.current) window.clearTimeout(timer.current)
    timer.current = window.setTimeout(() => setFeedback(null), 1000)
  }

  const queueWholeAlbum = async (band: 'CONTEXT' | 'PRIORITY') => {
    if (!onAddAlbum) return
    try {
      const detail = await getAlbum(sessionId, album.id)
      const ok = await onAddAlbum(
        detail.tracks.map((t) => t.id),
        band,
      )
      if (ok) flash(band === 'PRIORITY' ? 'next' : 'queue')
    } catch (e) {
      onError?.((e as Error).message || 'Couldn’t load album')
    }
  }

  return (
    <li>
      <button className="row-btn" onClick={onOpen} title={`Open ${album.name}`}>
        <div className="list-thumb" aria-hidden>
          <CoverArt
            sessionId={sessionId}
            coverId={album.coverId}
            title={album.name}
            size={56}
            className="list-thumb-art"
          />
        </div>
        <div className="meta">
          <div className="t">{album.name}</div>
          <div className="a">{album.artist}</div>
        </div>
        <span>›</span>
      </button>
      <div className="row-actions labeled">
        {suggestOnly ? (
          <button
            className="accent-action"
            disabled={busy || feedback !== null || !onSuggestAlbum}
            title="Suggest this album to the host"
            onClick={() => {
              void onSuggestAlbum?.(album.id).then((ok) => {
                if (ok) flash('suggest')
              })
            }}
          >
            {feedback === 'suggest' ? 'Sent' : 'Suggest'}
          </button>
        ) : (
          <>
            <button
              disabled={busy || feedback !== null || !onAddAlbum}
              title="Queue all album tracks"
              onClick={() => void queueWholeAlbum('CONTEXT')}
            >
              {feedback === 'queue' ? 'Queued' : 'Queue'}
            </button>
            <button
              className="accent-action"
              disabled={busy || feedback !== null || !onAddAlbum}
              title="Play album next"
              onClick={() => void queueWholeAlbum('PRIORITY')}
            >
              {feedback === 'next' ? 'Next' : 'Play next'}
            </button>
          </>
        )}
      </div>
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

