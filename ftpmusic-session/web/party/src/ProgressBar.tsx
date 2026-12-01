import { memo, useEffect, useRef, useState } from 'react'
import { interpolatePosition } from './progressInterpolate'
import { formatMs, type SessionStore } from './sessionStore'

/** Isolated progress subscriber — position ticks do not re-render the rest of App. */
export const ProgressBar = memo(function ProgressBar({
  store,
  durationSec,
  compact = false,
}: {
  store: SessionStore
  durationSec?: number
  /** Thin display-only line (mini player); hides time labels. */
  compact?: boolean
}) {
  const [positionMs, setPositionMs] = useState(
    () => store.getState().session?.transport.positionMs ?? 0,
  )
  const anchorRef = useRef({ pos: 0, at: performance.now(), playing: false, entryId: '' })
  const rafRef = useRef<number | null>(null)

  useEffect(() => {
    const reseat = () => {
      const s = store.getState()
      const t = s.session?.transport
      const pos = t?.positionMs ?? 0
      const playing = t?.state === 'playing'
      const entryId = t?.entryId ?? ''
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

  const pct =
    positionMs && durationSec ? Math.min(100, (positionMs / (durationSec * 1000)) * 100) : 0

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
