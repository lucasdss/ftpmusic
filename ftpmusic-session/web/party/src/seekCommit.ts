/**
 * One range commit, in milliseconds. Null when the track changed mid-drag
 * or there is no duration to seek in.
 * A null entryAtDrag means the change was a key step, not a pointer drag.
 */
export function commitSeekMs(
  raw: number,
  durationMs: number,
  entryAtDrag: string | null,
  entryNow: string,
): number | null {
  if (entryAtDrag != null && entryAtDrag !== entryNow) return null
  if (!Number.isFinite(raw) || !Number.isFinite(durationMs) || durationMs <= 0) return null
  return Math.min(durationMs, Math.max(0, Math.round(raw)))
}
