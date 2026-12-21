import { copy, mapCloudMessage, mapLibraryMessage } from './copy'

export type CloudProvider = 'google' | 'onedrive'

export type CloudConnection = {
  provider: CloudProvider | string
  status: 'connected' | 'importing' | 'reconnectRequired' | string
  folderId?: string
  folderName?: string
  imported: number
  skipped: number
  failed: number
  lastError?: string
  updatedAt: string
}

export type CloudFolder = {
  id: string
  name: string
}

export type CloudList = {
  providers: CloudProvider[]
  connections: CloudConnection[]
}

export function cloudStartHref(provider: CloudProvider): string {
  return `/rest/ext/library/cloud/${provider}/start`
}

export type Result<T> =
  | { ok: true; value: T }
  | { ok: false; message: string; status: number }

export type LibrarySession = {
  id: string
  status: 'pending' | 'active' | string
  label: string
  createdAt: string
  lastSeen: string
  current: boolean
}

const jsonHeaders = { 'Content-Type': 'application/json' }
const sameOrigin: RequestInit = { credentials: 'same-origin' }

function parseError(text: string): string | undefined {
  try {
    const body = JSON.parse(text) as { error?: string }
    return body.error
  } catch {
    return undefined
  }
}

export async function redeemCode(
  code: string,
  fetchImpl: typeof fetch = fetch,
): Promise<Result<true>> {
  try {
    const res = await fetchImpl('/rest/ext/library/sessions/redeem', {
      method: 'POST',
      credentials: 'same-origin',
      headers: jsonHeaders,
      body: JSON.stringify({ code: code.trim() }),
    })
    if (res.status === 204) {
      return { ok: true, value: true }
    }
    if (res.status === 401) {
      return { ok: false, message: copy.badCode, status: 401 }
    }
    const text = await res.text()
    return { ok: false, message: mapLibraryMessage(res.status, parseError(text)), status: res.status }
  } catch {
    return { ok: false, message: copy.fallback, status: 0 }
  }
}

export async function listSessions(
  fetchImpl: typeof fetch = fetch,
): Promise<Result<LibrarySession[]>> {
  try {
    const res = await fetchImpl('/rest/ext/library/sessions', sameOrigin)
    const text = await res.text()
    if (res.status === 401) {
      return { ok: false, message: copy.sessionEnded, status: 401 }
    }
    if (res.status === 501) {
      return { ok: false, message: copy.disabled, status: 501 }
    }
    if (!res.ok) {
      return { ok: false, message: mapLibraryMessage(res.status, parseError(text)), status: res.status }
    }
    const rows = JSON.parse(text) as LibrarySession[]
    if (!Array.isArray(rows)) {
      return { ok: false, message: copy.fallback, status: res.status }
    }
    return { ok: true, value: rows }
  } catch {
    return { ok: false, message: copy.fallback, status: 0 }
  }
}

export async function listShares(fetchImpl: typeof fetch = fetch): Promise<Result<string[]>> {
  try {
    const res = await fetchImpl('/rest/ext/library/shares', sameOrigin)
    const text = await res.text()
    if (res.status === 501) {
      return { ok: false, message: copy.disabled, status: 501 }
    }
    if (!res.ok) {
      return { ok: false, message: mapLibraryMessage(res.status, parseError(text)), status: res.status }
    }
    const names = JSON.parse(text) as unknown
    if (!Array.isArray(names)) {
      return { ok: false, message: copy.fallback, status: res.status }
    }
    return { ok: true, value: names.filter((n): n is string => typeof n === 'string') }
  } catch {
    return { ok: false, message: copy.fallback, status: 0 }
  }
}

export async function shareFile(
  filename: string,
  fetchImpl: typeof fetch = fetch,
): Promise<Result<{ filename: string }>> {
  try {
    const res = await fetchImpl('/rest/ext/library/shares', {
      method: 'POST',
      credentials: 'same-origin',
      headers: jsonHeaders,
      body: JSON.stringify({ filename }),
    })
    const text = await res.text()
    if (res.status !== 202) {
      return { ok: false, message: mapLibraryMessage(res.status, parseError(text)), status: res.status }
    }
    const body = JSON.parse(text) as { filename?: string }
    return { ok: true, value: { filename: body.filename || filename } }
  } catch {
    return { ok: false, message: copy.fallback, status: 0 }
  }
}

export async function unshareFile(
  filename: string,
  fetchImpl: typeof fetch = fetch,
): Promise<Result<true>> {
  try {
    const res = await fetchImpl(`/rest/ext/library/shares/${encodeURIComponent(filename)}`, {
      method: 'DELETE',
      credentials: 'same-origin',
    })
    if (res.status !== 204) {
      const text = await res.text()
      return { ok: false, message: mapLibraryMessage(res.status, parseError(text)), status: res.status }
    }
    return { ok: true, value: true }
  } catch {
    return { ok: false, message: copy.fallback, status: 0 }
  }
}

export async function signOut(fetchImpl: typeof fetch = fetch): Promise<Result<true>> {
  try {
    const res = await fetchImpl('/rest/ext/library/sessions', {
      method: 'DELETE',
      credentials: 'same-origin',
    })
    if (res.status === 204 || res.status === 401) {
      // 401: cookie already gone; treat as signed out.
      return { ok: true, value: true }
    }
    const text = await res.text()
    return { ok: false, message: mapLibraryMessage(res.status, parseError(text)), status: res.status }
  } catch {
    return { ok: false, message: copy.signOutFailed, status: 0 }
  }
}

export async function revokeSession(
  id: string,
  fetchImpl: typeof fetch = fetch,
): Promise<Result<true>> {
  try {
    const res = await fetchImpl(`/rest/ext/library/sessions/${encodeURIComponent(id)}`, {
      method: 'DELETE',
      credentials: 'same-origin',
    })
    if (res.status === 204) {
      return { ok: true, value: true }
    }
    const text = await res.text()
    return { ok: false, message: mapLibraryMessage(res.status, parseError(text)), status: res.status }
  } catch {
    return { ok: false, message: copy.fallback, status: 0 }
  }
}

export type ProgressFn = (loaded: number, total: number) => void
export type XhrFactory = () => XMLHttpRequest

export const UPLOAD_QUEUE_CAP = 200

const AUDIO_EXT = /\.(mp3|m4a|flac|ogg|opus|wav|aac|wma|aiff?)$/i

export function isAudioFile(file: File): boolean {
  if (file.type.startsWith('audio/')) {
    return true
  }
  return AUDIO_EXT.test(file.name)
}

/** Keep audio files only, stop at the soft UX cap. */
export function filterAudioFiles(files: Iterable<File>, cap = UPLOAD_QUEUE_CAP): { files: File[]; trimmed: boolean } {
  const out: File[] = []
  let seen = 0
  for (const file of files) {
    if (!isAudioFile(file)) {
      continue
    }
    seen += 1
    if (out.length < cap) {
      out.push(file)
    }
  }
  return { files: out, trimmed: seen > cap }
}

export type QueueProgress = {
  index: number
  count: number
  loaded: number
  total: number
}

export type QueueItemResult = {
  name: string
  ok: boolean
  message: string
  status: number
  shared?: string
  shareFailed?: boolean
}

export type QueueResult = {
  items: QueueItemResult[]
  ended: boolean
  trimmed: boolean
}

let uploadBusy = false
let queueBusy = false

export function isUploadBusy(): boolean {
  return uploadBusy || queueBusy
}

export function resetUploadBusy(): void {
  uploadBusy = false
  queueBusy = false
}

export function uploadFile(
  file: File,
  onProgress?: ProgressFn,
  xhrFactory: XhrFactory = () => new XMLHttpRequest(),
): Promise<Result<{ filename: string }>> {
  if (uploadBusy) {
    return Promise.resolve({ ok: false, message: copy.busy, status: 0 })
  }
  uploadBusy = true
  return new Promise((resolve) => {
    const xhr = xhrFactory()
    xhr.open('POST', '/rest/ext/library/upload')
    xhr.withCredentials = true
    xhr.upload.onprogress = (ev) => {
      if (onProgress && ev.lengthComputable) {
        onProgress(ev.loaded, ev.total)
      }
    }
    xhr.onload = () => {
      uploadBusy = false
      const text = xhr.responseText || ''
      if (xhr.status !== 202) {
        resolve({
          ok: false,
          message: mapLibraryMessage(xhr.status, parseError(text)),
          status: xhr.status,
        })
        return
      }
      try {
        const body = JSON.parse(text) as { filename?: string }
        resolve({ ok: true, value: { filename: body.filename || file.name } })
      } catch {
        resolve({ ok: false, message: copy.fallback, status: xhr.status })
      }
    }
    xhr.onerror = () => {
      uploadBusy = false
      resolve({ ok: false, message: copy.fallback, status: 0 })
    }
    xhr.onabort = () => {
      uploadBusy = false
      resolve({ ok: false, message: copy.fallback, status: 0 })
    }
    const body = new FormData()
    body.append('file', file, file.name)
    xhr.send(body)
  })
}

export async function uploadThenMaybeShare(
  file: File,
  alsoPublic: boolean,
  onProgress?: ProgressFn,
  xhrFactory: XhrFactory = () => new XMLHttpRequest(),
  fetchImpl: typeof fetch = fetch,
): Promise<Result<{ filename: string; shared?: string; queued: string }>> {
  const uploaded = await uploadFile(file, onProgress, xhrFactory)
  if (!uploaded.ok) {
    return uploaded
  }
  const queued = copy.uploadQueued(uploaded.value.filename)
  if (!alsoPublic) {
    return { ok: true, value: { filename: uploaded.value.filename, queued } }
  }
  const shared = await shareFile(uploaded.value.filename, fetchImpl)
  if (!shared.ok) {
    return { ok: false, message: `${queued} ${shared.message}`, status: shared.status }
  }
  return {
    ok: true,
    value: {
      filename: uploaded.value.filename,
      shared: shared.value.filename,
      queued,
    },
  }
}

/**
 * Upload files one POST each. Share failures after a successful upload are
 * recorded and the queue continues; 401 ends the queue.
 */
export async function uploadQueue(
  files: File[],
  alsoPublic: boolean,
  onProgress?: (p: QueueProgress) => void,
  xhrFactory: XhrFactory = () => new XMLHttpRequest(),
  fetchImpl: typeof fetch = fetch,
): Promise<QueueResult> {
  if (queueBusy || uploadBusy) {
    return { items: [], ended: false, trimmed: false }
  }
  queueBusy = true
  const items: QueueItemResult[] = []
  let ended = false
  try {
    for (let i = 0; i < files.length; i++) {
      const file = files[i]
      onProgress?.({ index: i, count: files.length, loaded: 0, total: 0 })
      const uploaded = await uploadFile(
        file,
        (loaded, total) => {
          onProgress?.({ index: i, count: files.length, loaded, total })
        },
        xhrFactory,
      )
      if (!uploaded.ok) {
        items.push({
          name: file.name,
          ok: false,
          message: uploaded.message,
          status: uploaded.status,
        })
        if (uploaded.status === 401) {
          ended = true
          break
        }
        continue
      }
      const filename = uploaded.value.filename
      if (!alsoPublic) {
        items.push({
          name: filename,
          ok: true,
          message: copy.uploadQueued(filename),
          status: 202,
        })
        continue
      }
      const shared = await shareFile(filename, fetchImpl)
      if (!shared.ok) {
        items.push({
          name: filename,
          ok: true,
          message: copy.sharePartial(filename, shared.message),
          status: shared.status,
          shareFailed: true,
        })
        if (shared.status === 401) {
          ended = true
          break
        }
        continue
      }
      items.push({
        name: filename,
        ok: true,
        message: `${copy.uploadQueued(filename)} ${copy.published(shared.value.filename)}`,
        status: 202,
        shared: shared.value.filename,
      })
    }
  } finally {
    queueBusy = false
  }
  return { items, ended, trimmed: false }
}

export async function listCloud(fetchImpl: typeof fetch = fetch): Promise<Result<CloudList>> {
  try {
    const res = await fetchImpl('/rest/ext/library/cloud', sameOrigin)
    const text = await res.text()
    if (res.status === 501) {
      return { ok: false, message: copy.cloudOff, status: 501 }
    }
    if (res.status === 401) {
      return { ok: false, message: copy.sessionEnded, status: 401 }
    }
    if (!res.ok) {
      return { ok: false, message: mapCloudMessage(res.status, parseError(text)), status: res.status }
    }
    const body = JSON.parse(text) as CloudList
    if (!body || !Array.isArray(body.providers) || !Array.isArray(body.connections)) {
      return { ok: false, message: copy.fallback, status: res.status }
    }
    const providers = body.providers.filter((provider): provider is CloudProvider => provider === 'google' || provider === 'onedrive')
    return { ok: true, value: { providers, connections: body.connections } }
  } catch {
    return { ok: false, message: copy.fallback, status: 0 }
  }
}

export async function listCloudFolders(
  provider: CloudProvider,
  parent: string,
  fetchImpl: typeof fetch = fetch,
): Promise<Result<CloudFolder[]>> {
  try {
    const q = parent ? `?parent=${encodeURIComponent(parent)}` : ''
    const res = await fetchImpl(`/rest/ext/library/cloud/${provider}/folders${q}`, sameOrigin)
    const text = await res.text()
    if (res.status === 401) {
      return { ok: false, message: copy.sessionEnded, status: 401 }
    }
    if (!res.ok) {
      return { ok: false, message: mapCloudMessage(res.status, parseError(text)), status: res.status }
    }
    const rows = JSON.parse(text) as CloudFolder[]
    if (!Array.isArray(rows)) {
      return { ok: false, message: copy.fallback, status: res.status }
    }
    return { ok: true, value: rows.filter((row) => row && typeof row.id === 'string' && typeof row.name === 'string') }
  } catch {
    return { ok: false, message: copy.fallback, status: 0 }
  }
}

export async function pickCloudFolder(
  provider: CloudProvider,
  id: string,
  name: string,
  fetchImpl: typeof fetch = fetch,
): Promise<Result<true>> {
  try {
    const res = await fetchImpl(`/rest/ext/library/cloud/${provider}/folder`, {
      method: 'POST',
      credentials: 'same-origin',
      headers: jsonHeaders,
      body: JSON.stringify({ id, name }),
    })
    if (res.status === 202) {
      return { ok: true, value: true }
    }
    const text = await res.text()
    return { ok: false, message: mapCloudMessage(res.status, parseError(text)), status: res.status }
  } catch {
    return { ok: false, message: copy.fallback, status: 0 }
  }
}

export async function disconnectCloud(
  provider: CloudProvider,
  fetchImpl: typeof fetch = fetch,
): Promise<Result<true>> {
  try {
    const res = await fetchImpl(`/rest/ext/library/cloud/${provider}/disconnect`, {
      method: 'POST',
      credentials: 'same-origin',
    })
    if (res.status === 204) {
      return { ok: true, value: true }
    }
    const text = await res.text()
    return { ok: false, message: mapCloudMessage(res.status, parseError(text)), status: res.status }
  } catch {
    return { ok: false, message: copy.fallback, status: 0 }
  }
}
