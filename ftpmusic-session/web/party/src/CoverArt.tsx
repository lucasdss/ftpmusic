import { memo, useEffect, useState } from 'react'
import { coverUrl } from './api'

export const CoverArt = memo(function CoverArt({
  sessionId,
  coverId,
  title,
  size = 280,
}: {
  sessionId: string
  coverId?: string
  title?: string
  size?: number
}) {
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    setFailed(false)
  }, [coverId])

  const letter = title?.[0] || '♪'
  if (!coverId || failed) {
    return <div className="art-fallback">{letter}</div>
  }
  return (
    <img
      className="art-img"
      src={coverUrl(sessionId, coverId, size)}
      alt=""
      loading="lazy"
      onError={() => setFailed(true)}
    />
  )
})
