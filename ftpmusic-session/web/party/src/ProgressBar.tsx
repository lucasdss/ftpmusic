import { memo, useEffect, useRef, useState } from 'react'
import { interpolatePosition } from './progressInterpolate'
import { commitSeekMs } from './seekCommit'
import { formatMs, type SessionStore } from './sessionStore'

/** Isolated progress subscriber — position ticks do not re-render the rest of App. */
export const ProgressBar = memo(function ProgressBar({
  store,
  durationSec,
  compact = false,
  onSeek,
  disabled = false,
}: {
  store: SessionStore
  durationSec?: number
  /** Thin display-only line (mini player); hides time labels. */
  compact?: boolean
  /**
   * Shared-speaker Now. Called once per committed change (pointer release or
   * one key step), not per drag sample. Omit for the display-only bar.
   */
  onSeek?: (positionMs: number) => Promise<unknown> | void
  /** Another transport write is in flight. The range stays mounted. */
  disabled?: boolean
}) {
  const [positionMs, setPositionMs] = useState(
    () => store.getState().session?.transport.positionMs ?? 0,
  )
  const [holdMs, setHoldMs] = useState<number | null>(null)
  const [committing, setCommitting] = useState(false)
  const anchorRef = useRef({ pos: 0, at: performance.now(), playing: false, entryId: '' })
  const rafRef = useRef<number | null>(null)
  const dragEntryRef = useRef<string | null>(null)
  const onSeekRef = useRef(onSeek)
  const inputRef = useRef<HTMLInputElement>(null)
  onSeekRef.current = onSeek

  const seekable = !compact && !!onSeek && (durationSec ?? 0) > 0
  const durationMs = durationSec && durationSec > 0 ? Math.round(durationSec * 1000) : 0

  useEffect(() => {
    const reseat = () => {
      const s = store.getState()
      const t = s.session?.transport
      const pos = t?.positionMs ?? 0
      const playing = t?.state === 'playing'
      const entryId = t?.entryId ?? ''
      const prev = anchorRef.current
      if (entryId !== prev.entryId) {
        dragEntryRef.current = null
        setHoldMs(null)
      }
      anchorRef.current = {
        pos,
        at: performance.now(),
        playing,
        entryId,
      }
      setPositionMs(pos)
    }
    reseat()
    return store.subscribe(() => {
      const s = store.getState()
      const t = s.session?.transport
      const entryId = t?.entryId ?? ''
      const playing = t?.state === 'playing'
      const pos = t?.positionMs ?? 0
      const prev = anchorRef.current
      // Always reseat on entry change, pause/play flip, or authority projection.
      if (entryId !== prev.entryId || playing !== prev.playing || pos !== prev.pos) {
        if (entryId !== prev.entryId) {
          dragEntryRef.current = null
          setHoldMs(null)
        }
        anchorRef.current = { pos, at: performance.now(), playing, entryId }
        setPositionMs(pos)
      }
    })
  }, [store])

  useEffect(() => {
    const tick = () => {
      const a = anchorRef.current
      if (a.playing) {
        setPositionMs(
          interpolatePosition(
            a.pos,
            a.at,
            performance.now(),
            true,
            durationSec && durationSec > 0 ? durationSec * 1000 : undefined,
          ),
        )
      }
      rafRef.current = requestAnimationFrame(tick)
    }
    rafRef.current = requestAnimationFrame(tick)
    return () => {
      if (rafRef.current != null) cancelAnimationFrame(rafRef.current)
    }
  }, [durationSec])

  useEffect(() => {
    const el = inputRef.current
    if (!el || !seekable) return
    // React's onChange follows the input event (every drag sample). The native
    // change event fires once on release, or once per key step.
    const commit = () => {
      const ms = commitSeekMs(
        Number(el.value),
        durationMs,
        dragEntryRef.current,
        anchorRef.current.entryId,
      )
      dragEntryRef.current = null
      if (ms == null) {
        setHoldMs(null)
        return
      }
      const seek = onSeekRef.current
      if (!seek) return
      setHoldMs(ms)
      setCommitting(true)
      void Promise.resolve(seek(ms)).finally(() => {
        setCommitting(false)
        setHoldMs(null)
      })
    }
    el.addEventListener('change', commit)
    return () => el.removeEventListener('change', commit)
  }, [seekable, durationMs])

  const shown = holdMs ?? positionMs
  const pct =
    shown && durationSec ? Math.min(100, (shown / (durationSec * 1000)) * 100) : 0
  const clamped =
    durationMs > 0 ? Math.min(durationMs, Math.max(0, Math.round(shown / 1000) * 1000)) : 0

  if (seekable) {
    return (
      <div className="progress seekable">
        <label className="seek">
          <input
            ref={inputRef}
            type="range"
            min={0}
            max={durationMs}
            step={1000}
            value={clamped}
            disabled={disabled || committing}
            aria-label="Track position"
            aria-valuetext={`${formatMs(shown)} of ${formatMs(durationMs)}`}
            onPointerDown={() => {
              dragEntryRef.current = anchorRef.current.entryId
            }}
            onInput={(e) => setHoldMs(Number(e.currentTarget.value))}
            onPointerCancel={() => {
              dragEntryRef.current = null
              if (!committing) setHoldMs(null)
            }}
          />
          <span className="times">
            <span>{formatMs(shown)}</span>
            <span>{formatMs(durationMs)}</span>
          </span>
        </label>
      </div>
    )
  }

  return (
    <div className={`progress${compact ? ' compact' : ''}`} aria-hidden={compact || undefined}>
      <div className="bar">
        <div className="fill" style={{ width: `${pct}%` }} />
      </div>
      {!compact && (
        <div className="times">
          <span>{formatMs(positionMs)}</span>
          <span>{formatMs((durationSec || 0) * 1000)}</span>
        </div>
      )}
    </div>
  )
})
