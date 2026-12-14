import { afterEach, describe, expect, it } from 'vitest'
import { copy, mapLibraryMessage } from './copy'
import {
  listSessions,
  redeemCode,
  resetUploadBusy,
  revokeSession,
  signOut,
  uploadFile,
  uploadThenMaybeShare,
} from './client'

afterEach(() => {
  resetUploadBusy()
})

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

describe('mapLibraryMessage', () => {
  it('maps each documented code', () => {
    expect(mapLibraryMessage(401)).toBe(copy.sessionEnded)
    expect(mapLibraryMessage(400, 'invalidFilename')).toBe(copy.badFile)
    expect(mapLibraryMessage(429, 'rateLimited')).toBe(copy.rateLimited)
    expect(mapLibraryMessage(501, 'uploadDisabled')).toBe(copy.disabled)
  })
})

describe('redeemCode', () => {
  it('treats 204 as signed in', async () => {
    const fetchImpl: typeof fetch = async (input, init) => {
      expect(String(input)).toBe('/rest/ext/library/sessions/redeem')
      expect(init?.method).toBe('POST')
      expect(init?.credentials).toBe('same-origin')
      expect(JSON.parse(String(init?.body))).toEqual({ code: 'AB7K-2P9Q' })
      return new Response(null, { status: 204 })
    }
    expect(await redeemCode('AB7K-2P9Q', fetchImpl)).toEqual({ ok: true, value: true })
  })

  it('maps 401 to the generic code sentence', async () => {
    const fetchImpl: typeof fetch = async () => new Response(JSON.stringify({ error: 'unauthorized' }), { status: 401 })
    expect(await redeemCode('nope', fetchImpl)).toEqual({ ok: false, message: copy.badCode, status: 401 })
  })
})

describe('listSessions', () => {
  it('returns rows and treats 401 as ended', async () => {
    const fetchImpl: typeof fetch = async (_input, init) => {
      expect(init?.credentials).toBe('same-origin')
      return jsonResponse(200, [{ id: '1', status: 'active', label: 'Chrome', createdAt: '', lastSeen: '', current: true }])
    }
    const got = await listSessions(fetchImpl)
    expect(got.ok).toBe(true)
    const ended = await listSessions(async () => new Response(null, { status: 401 }))
    expect(ended).toEqual({ ok: false, message: copy.sessionEnded, status: 401 })
  })
})

function fakeXhr(opts: { status: number; body: string; inspect?: (form: FormData) => void; hang?: boolean }): XMLHttpRequest {
  const xhr = {
    status: 0,
    responseText: '',
    withCredentials: false,
    upload: { onprogress: null as ((ev: ProgressEvent) => void) | null },
    onload: null as (() => void) | null,
    onerror: null as (() => void) | null,
    onabort: null as (() => void) | null,
    open() {},
    send(body: Document | XMLHttpRequestBodyInit | null) {
      if (opts.inspect && body instanceof FormData) {
        opts.inspect(body)
      }
      if (opts.hang) {
        return
      }
      this.status = opts.status
      this.responseText = opts.body
      this.onload?.()
    },
    abort() {},
  }
  return xhr as unknown as XMLHttpRequest
}

describe('uploadFile', () => {
  it('sends one file part without query auth', async () => {
    const file = new File([new Uint8Array([1])], 'song.mp3')
    let keys: string | null = null
    const got = await uploadFile(file, undefined, () =>
      fakeXhr({
        status: 202,
        body: JSON.stringify({ filename: 'song.mp3' }),
        inspect: (form) => {
          keys = [...form.keys()].join(',')
        },
      }),
    )
    expect(keys).toBe('file')
    expect(got).toEqual({ ok: true, value: { filename: 'song.mp3' } })
  })

  it('no-ops a second tap while in flight', async () => {
    const file = new File(['x'], 'song.mp3')
    const first = uploadFile(file, undefined, () => fakeXhr({ status: 202, body: '{}', hang: true }))
    const second = await uploadFile(file, undefined, () => fakeXhr({ status: 202, body: JSON.stringify({ filename: 'nope.mp3' }) }))
    expect(second).toEqual({ ok: false, message: copy.busy, status: 0 })
    void first
  })
})

describe('uploadThenMaybeShare', () => {
  it('shares after upload when asked', async () => {
    const file = new File(['x'], 'song.mp3')
    const fetchImpl: typeof fetch = async (_input, init) => {
      expect(init?.method).toBe('POST')
      return jsonResponse(202, { filename: 'song.mp3', shared: true })
    }
    const got = await uploadThenMaybeShare(
      file,
      true,
      undefined,
      () => fakeXhr({ status: 202, body: JSON.stringify({ filename: 'song.mp3' }) }),
      fetchImpl,
    )
    expect(got.ok).toBe(true)
  })
})

describe('revoke and signOut', () => {
  it('revokes another id', async () => {
    const fetchImpl: typeof fetch = async (input, init) => {
      expect(init?.method).toBe('DELETE')
      expect(String(input)).toContain('/rest/ext/library/sessions/abc')
      return new Response(null, { status: 204 })
    }
    expect(await revokeSession('abc', fetchImpl)).toEqual({ ok: true, value: true })
  })

  it('signOut DELETEs /sessions', async () => {
    let path = ''
    const got = await signOut(async (input, init) => {
      path = String(input)
      expect(init?.method).toBe('DELETE')
      return new Response(null, { status: 204 })
    })
    expect(path).toBe('/rest/ext/library/sessions')
    expect(got).toEqual({ ok: true, value: true })
  })

  it('signOut keeps session when DELETE fails', async () => {
    const got = await signOut(async () => new Response(JSON.stringify({ error: 'internal' }), { status: 500 }))
    expect(got.ok).toBe(false)
    if (got.ok) throw new Error('expected failure')
    expect(got.status).toBe(500)
  })
})
