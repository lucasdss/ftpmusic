import { memo, useEffect, useState } from 'react'
import { coverUrl } from './api'

export const CoverArt = memo(function CoverArt({
  sessionId,
  coverId,
  title,
  size = 280,
  className,
  round,
}: {
  sessionId: string
  coverId?: string
  title?: string
  size?: number
  className?: string
  /** Circular crop (artist avatars). */
  round?: boolean
}) {
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    setFailed(false)
  }, [coverId])

  const letter = title?.[0] || '♪'
  const classes = [className, round ? 'round' : ''].filter(Boolean).join(' ')
  if (!coverId || failed) {
    return <div className={`art-fallback ${classes}`.trim()}>{letter}</div>
  }
  return (
    <img
      className={`art-img ${classes}`.trim()}
      src={coverUrl(sessionId, coverId, size)}
      alt=""
      loading="lazy"
      onError={() => setFailed(true)}
    />
  )
})
