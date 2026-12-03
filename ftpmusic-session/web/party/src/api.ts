import type {
  JoinResponse,
  LibraryAlbumDetail,
  LibraryArtistDetail,
  LibrarySearchResult,
  ResolveResponse,
  SessionDocument,
} from './types'

const memberIdKey = 'memberId'
const legacyTokenKey = 'memberToken'

export function getJoinCodeFromPath(): string {
  const parts = window.location.pathname.split('/').filter(Boolean)
  const idx = parts.indexOf('party')
  if (idx >= 0 && parts[idx + 1] && parts[idx + 1] !== 'assets') {
    return parts[idx + 1]
  }
  return ''
}

export function clearLegacyMemberToken() {
  try {
    localStorage.removeItem(legacyTokenKey)
  } catch {
    /* ignore quota / private mode */
  }
}

export function getStoredMemberId(): string {
  try {
    return sessionStorage.getItem(memberIdKey) || ''
  } catch {
    return ''
  }
}

export function setStoredMemberId(id: string) {
  try {
    if (id) sessionStorage.setItem(memberIdKey, id)
    else sessionStorage.removeItem(memberIdKey)
  } catch {
    /* ignore */
  }
}

async function api<T>(
  path: string,
  init: RequestInit = {},
  _opts: { auth?: boolean } = { auth: true },
): Promise<T> {
  const headers = new Headers(init.headers)
  if (!headers.has('Content-Type') && init.body) {
    headers.set('Content-Type', 'application/json')
  }
  const res = await fetch(path, { ...init, headers, credentials: 'include' })
  if (res.status === 204) {
    return undefined as T
  }
  if (res.status === 409) {
    const session = (await res.json()) as SessionDocument
    const err = new Error('conflict') as Error & { session: SessionDocument; status: number }
    err.session = session
    err.status = 409
    throw err
  }
  if (!res.ok) {
    const text = await res.text()
    const err = new Error(text || res.statusText) as Error & { status: number }
    err.status = res.status
    throw err
  }
  return (await res.json()) as T
}

export function resolve(code: string) {
  return api<ResolveResponse>(`/rest/ext/party/resolve?code=${encodeURIComponent(code)}`, {}, { auth: false })
}

export function join(sessionId: string, body: { joinCode: string; pin?: string; displayName?: string }) {
  return api<JoinResponse>(
    `/rest/ext/party/sessions/${sessionId}/join`,
    { method: 'POST', body: JSON.stringify(body) },
    { auth: false },
  )
}

export function getSession(sessionId: string) {
  return api<SessionDocument>(`/rest/ext/party/sessions/${sessionId}`)
}

export function queueOp(
  sessionId: string,
  body: {
    op: 'add' | 'remove' | 'move'
    trackId?: string
    entryId?: string
    band?: string
    toIndex?: number
    expectedRevision: number
    clientTag?: string
  },
) {
  return api<SessionDocument>(`/rest/ext/party/sessions/${sessionId}/queue`, {
    method: 'POST',
    body: JSON.stringify(body),
  })
}

export function transportOp(
  sessionId: string,
  body: {
    op: 'play' | 'pause' | 'skip' | 'previous' | 'seek' | 'playEntry' | 'setVolume'
    positionMs?: number
    entryId?: string
    volume?: number
    expectedRevision: number
    clientTag?: string
  },
) {
  return api<SessionDocument>(`/rest/ext/party/sessions/${sessionId}/transport`, {
    method: 'POST',
    body: JSON.stringify(body),
  })
}

export function endSession(sessionId: string) {
  return api<void>(`/rest/ext/party/sessions/${sessionId}`, { method: 'DELETE' })
}

export interface Suggestion {
  id: string
  kind?: 'track' | 'album'
  trackId: string
  albumId?: string
  trackCount?: number
  title?: string
  artist?: string
  coverId?: string
  duration?: number
  suggestedByMemberId: string
  suggestedByName?: string
  status: 'pending' | 'accepted' | 'declined'
  createdAt: string
}

export interface SuggestionResolved {
  suggestionId: string
  status: 'accepted' | 'declined'
  action: 'play_now' | 'play_next' | 'add' | 'decline'
  trackId?: string
}

export function suggestTrack(sessionId: string, trackId: string) {
  return api<Suggestion>(`/rest/ext/party/sessions/${sessionId}/suggestions`, {
    method: 'POST',
    body: JSON.stringify({ trackId }),
  })
}

export function suggestAlbum(sessionId: string, albumId: string) {
  return api<Suggestion>(`/rest/ext/party/sessions/${sessionId}/suggestions`, {
    method: 'POST',
    body: JSON.stringify({ albumId }),
  })
}

export function listSuggestions(sessionId: string) {
  return api<{ suggestions: Suggestion[] }>(
    `/rest/ext/party/sessions/${sessionId}/suggestions`,
  )
}

/** Guest-facing toast copy for host resolve actions. */
export function suggestionResolvedToast(ev: SuggestionResolved): string {
  if (ev.status === 'declined' || ev.action === 'decline') return 'Declined'
  switch (ev.action) {
    case 'play_now':
      return 'Playing now'
    case 'play_next':
      return 'Queued next'
    case 'add':
      return 'Added to queue'
    default:
      return 'Suggestion accepted'
  }
}

export function searchLibrary(sessionId: string, q: string) {
  return api<LibrarySearchResult>(
    `/rest/ext/party/sessions/${sessionId}/library/search?q=${encodeURIComponent(q)}`,
  )
}

export function getArtist(sessionId: string, artistId: string) {
  return api<LibraryArtistDetail>(
    `/rest/ext/party/sessions/${sessionId}/library/artist/${encodeURIComponent(artistId)}`,
  )
}

export function getAlbum(sessionId: string, albumId: string) {
  return api<LibraryAlbumDetail>(`/rest/ext/party/sessions/${sessionId}/library/album/${albumId}`)
}

/** Cookie-authenticated cover proxy URL for <img src>. */
export function coverUrl(sessionId: string, coverId: string, size = 300): string {
  return `/rest/ext/party/sessions/${sessionId}/library/cover/${encodeURIComponent(coverId)}?size=${size}`
}

export function clientTag(): string {
  return crypto.randomUUID()
}

export function eventsUrl(sessionId: string, role: 'member' | 'playbackNode' = 'member'): string {
  return `/rest/ext/party/sessions/${sessionId}/events?role=${role}`
}
