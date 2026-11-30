/** Authority-resynced local playhead between phone projections. */
export function interpolatePosition(
  anchorPosMs: number,
  anchorAtMs: number,
  nowMs: number,
  playing: boolean,
  durationMs?: number,
): number {
  if (!playing) return anchorPosMs
  let next = anchorPosMs + Math.max(0, nowMs - anchorAtMs)
  if (durationMs != null && durationMs > 0) {
    next = Math.min(next, durationMs)
  }
  return next
}
