import type { QueueEntry } from './types'

/** Stable queue identity for toast gating (entryId:trackId list). */
export function queueIdentityKey(queue: QueueEntry[] | null | undefined): string {
  if (!queue || queue.length === 0) return ''
  return queue.map((q) => `${q.entryId}:${q.trackId}`).join(',')
}

/**
 * True when we should toast "Queue updated".
 * Skips first observation (join/snapshot) via prevKey === null sentinel.
 * Optional suppressUntilMs skips toast while a suggestion-resolve toast is fresh.
 */
export function shouldToastQueueChange(
  prevKey: string | null,
  nextKey: string,
  nowMs: number = Date.now(),
  suppressUntilMs: number = 0,
): { toast: boolean; nextPrev: string } {
  if (prevKey === null) {
    return { toast: false, nextPrev: nextKey }
  }
  if (prevKey === nextKey) {
    return { toast: false, nextPrev: prevKey }
  }
  if (nowMs < suppressUntilMs) {
    return { toast: false, nextPrev: nextKey }
  }
  return { toast: true, nextPrev: nextKey }
}
