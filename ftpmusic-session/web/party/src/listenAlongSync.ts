import type { QueueEntry, SessionDocument } from './types'

export const LISTEN_ALONG_DEADBAND_MS = 750

/** Cookie-auth stream URL for Mode B queue tracks. */
export function streamUrl(sessionId: string, trackId: string): string {
  return `/rest/ext/party/sessions/${sessionId}/library/stream/${encodeURIComponent(trackId)}`
}

export function isListenAlong(session: SessionDocument | null | undefined): boolean {
  return session?.listeningMode === 'listen_along'
}

export function shouldCorrectDrift(
  localMs: number,
  projectedMs: number,
  deadbandMs = LISTEN_ALONG_DEADBAND_MS,
): boolean {
  return Math.abs(localMs - projectedMs) > deadbandMs
}

/** Next queue track after the active entry (for prefetch). */
export function nextQueueTrackId(session: SessionDocument | null | undefined): string | undefined {
  if (!session?.queue.length) return undefined
  const entryId = session.transport.entryId
  const idx = entryId
    ? session.queue.findIndex((q) => q.entryId === entryId)
    : 0
  if (idx < 0 || idx >= session.queue.length - 1) return undefined
  return session.queue[idx + 1]?.trackId
}

export function activeQueueEntry(session: SessionDocument | null | undefined): QueueEntry | undefined {
  if (!session) return undefined
  const entryId = session.transport.entryId
  if (entryId) {
    return session.queue.find((q) => q.entryId === entryId)
  }
  return session.queue[0]
}
