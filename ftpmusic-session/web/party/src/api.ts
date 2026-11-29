import type {
  JoinResponse,
  LibraryAlbumDetail,
  LibrarySearchResult,
  ResolveResponse,
  SessionDocument,
} from './types'

const tokenKey = 'memberToken'

export function getJoinCodeFromPath(): string {
  const parts = window.location.pathname.split('/').filter(Boolean)
  // /party/{joinCode}
  const idx = parts.indexOf('party')
  if (idx >= 0 && parts[idx + 1] && parts[idx + 1] !== 'assets') {
    return parts[idx + 1]
  }
  return ''
}

export function getMemberToken(): string {
  return localStorage.getItem(tokenKey) || readCookie(tokenKey) || ''
}

export function setMemberToken(token: string) {
  localStorage.setItem(tokenKey, token)
}

function readCookie(name: string): string {
  const m = document.cookie.match(new RegExp(`(?:^|; )${name}=([^;]*)`))
  return m ? decodeURIComponent(m[1]) : ''
}

async function api<T>(
  path: string,
  init: RequestInit = {},
  opts: { auth?: boolean } = { auth: true },
): Promise<T> {
  const headers = new Headers(init.headers)
  if (!headers.has('Content-Type') && init.body) {
    headers.set('Content-Type', 'application/json')
  }
  if (opts.auth !== false) {
    const token = getMemberToken()
    if (token) headers.set('Authorization', `Bearer ${token}`)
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
    op: 'play' | 'pause' | 'skip' | 'previous' | 'seek'
    positionMs?: number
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

export function searchLibrary(sessionId: string, q: string) {
  return api<LibrarySearchResult>(
    `/rest/ext/party/sessions/${sessionId}/library/search?q=${encodeURIComponent(q)}`,
  )
}

export function getAlbum(sessionId: string, albumId: string) {
  return api<LibraryAlbumDetail>(`/rest/ext/party/sessions/${sessionId}/library/album/${albumId}`)
}

export function clientTag(): string {
  return crypto.randomUUID()
}

export function eventsUrl(sessionId: string, role: 'member' | 'playbackNode' = 'member'): string {
  const token = encodeURIComponent(getMemberToken())
  return `/rest/ext/party/sessions/${sessionId}/events?role=${role}&memberToken=${token}`
}
