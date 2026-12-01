import type {
  Member,
  Permissions,
  PlaybackNode,
  QueueEntry,
  SessionDocument,
  Transport,
} from './types'

export type SessionChange = {
  type: string
  data?: unknown
}

/** Apply compact SSE delta changes onto a session snapshot. Returns null if a change is unusable. */
export function applyChanges(
  session: SessionDocument,
  changes: SessionChange[],
  revision: number,
): SessionDocument | null {
  let next: SessionDocument = { ...session, revision }
  for (const ch of changes) {
    const applied = applyOne(next, ch)
    if (!applied) return null
    next = applied
  }
  return next
}

function applyOne(session: SessionDocument, ch: SessionChange): SessionDocument | null {
  switch (ch.type) {
    case 'queue_add': {
      const entry = ch.data as QueueEntry | undefined
      if (!entry?.entryId || !entry.trackId) return null
      if (session.queue.some((q) => q.entryId === entry.entryId)) {
        return { ...session, queue: session.queue.map((q) => (q.entryId === entry.entryId ? entry : q)) }
      }
      return { ...session, queue: [...session.queue, entry] }
    }
    case 'queue_remove': {
      const entryId = (ch.data as { entryId?: string } | undefined)?.entryId
      if (!entryId) return null
      return { ...session, queue: session.queue.filter((q) => q.entryId !== entryId) }
    }
    case 'queue_move': {
      const data = ch.data as { entryId?: string; toIndex?: number } | undefined
      if (!data?.entryId || data.toIndex == null || data.toIndex < 0) return null
      const from = session.queue.findIndex((q) => q.entryId === data.entryId)
      if (from < 0) return null
      const queue = [...session.queue]
      const [item] = queue.splice(from, 1)
      const to = Math.min(data.toIndex, queue.length)
      queue.splice(to, 0, item)
      return { ...session, queue }
    }
    case 'transport': {
      const transport = ch.data as Transport | undefined
      if (!transport?.state) return null
      return { ...session, transport }
    }
    case 'permissions': {
      const permissions = ch.data as Permissions | undefined
      if (!permissions) return null
      return { ...session, permissions }
    }
    case 'playback_node': {
      const playbackNode = ch.data as PlaybackNode | null | undefined
      return { ...session, playbackNode: playbackNode || undefined }
    }
    case 'member_joined': {
      const member = ch.data as Member | undefined
      if (!member?.memberId) return null
      if (session.members.some((m) => m.memberId === member.memberId)) {
        return {
          ...session,
          members: session.members.map((m) => (m.memberId === member.memberId ? member : m)),
        }
      }
      return { ...session, members: [...session.members, member] }
    }
    case 'member_kicked': {
      const memberId = (ch.data as { memberId?: string } | undefined)?.memberId
      if (!memberId) return null
      return { ...session, members: session.members.filter((m) => m.memberId !== memberId) }
    }
    default:
      return null
  }
}
