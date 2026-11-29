import { memo, useEffect, useState } from 'react'
import { formatMs, type SessionStore } from './sessionStore'

/** Isolated progress subscriber — position ticks do not re-render the rest of App. */
export const ProgressBar = memo(function ProgressBar({
  store,
  durationSec,
}: {
  store: SessionStore
  durationSec?: number
}) {
  const [positionMs, setPositionMs] = useState(
    () => store.getState().session?.transport.positionMs ?? 0,
  )

  useEffect(() => {
    return store.subscribeSelector(
      (s) => s.session?.transport.positionMs ?? 0,
      setPositionMs,
    )
  }, [store])

  const pct =
    positionMs && durationSec ? Math.min(100, (positionMs / (durationSec * 1000)) * 100) : 0

  return (
    <div className="progress">
      <div className="bar">
        <div className="fill" style={{ width: `${pct}%` }} />
      </div>
      <div className="times">
        <span>{formatMs(positionMs)}</span>
        <span>{formatMs((durationSec || 0) * 1000)}</span>
      </div>
    </div>
  )
})
