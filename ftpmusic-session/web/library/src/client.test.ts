import { afterEach, describe, expect, it } from 'vitest'
import { copy, mapCloudMessage, mapLibraryMessage } from './copy'
import {
  cloudStartHref,
  disconnectCloud,
  filterAudioFiles,
  isAudioFile,
  listCloud,
  listCloudFolders,
  listSessions,
  pickCloudFolder,
  redeemCode,
  resetUploadBusy,
  revokeSession,
  signOut,
  UPLOAD_QUEUE_CAP,
  uploadFile,
  uploadQueue,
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

describe('filterAudioFiles', () => {
  it('keeps audio MIME and common extensions, drops others', () => {
    const files = [
      new File(['a'], 'a.mp3', { type: 'audio/mpeg' }),
      new File(['b'], 'b.txt', { type: 'text/plain' }),
      new File(['c'], 'c.flac', { type: '' }),
      new File(['d'], 'd.bin', { type: '' }),
    ]
    const got = filterAudioFiles(files)
    expect(got.files.map((f) => f.name)).toEqual(['a.mp3', 'c.flac'])
    expect(got.trimmed).toBe(false)
  })

  it('trims at the soft cap', () => {
    const files = Array.from({ length: UPLOAD_QUEUE_CAP + 3 }, (_, i) => new File(['x'], `t${i}.mp3`, { type: 'audio/mpeg' }))
    const got = filterAudioFiles(files)
    expect(got.files).toHaveLength(UPLOAD_QUEUE_CAP)
    expect(got.trimmed).toBe(true)
  })

  it('isAudioFile accepts empty MIME with extension', () => {
    expect(isAudioFile(new File(['x'], 'song.opus', { type: '' }))).toBe(true)
    expect(isAudioFile(new File(['x'], 'readme.md', { type: '' }))).toBe(false)
  })
})

describe('uploadQueue', () => {
  it('uploads files serially and shares when asked', async () => {
    const a = new File(['a'], 'a.mp3')
    const b = new File(['b'], 'b.mp3')
    let uploads = 0
    let shares = 0
    const fetchImpl: typeof fetch = async () => {
      shares += 1
      return jsonResponse(202, { filename: shares === 1 ? 'a.mp3' : 'b.mp3' })
    }
    const got = await uploadQueue(
      [a, b],
      true,
      undefined,
      () => {
        uploads += 1
        const name = uploads === 1 ? 'a.mp3' : 'b.mp3'
        return fakeXhr({ status: 202, body: JSON.stringify({ filename: name }) })
      },
      fetchImpl,
    )
    expect(uploads).toBe(2)
    expect(shares).toBe(2)
    expect(got.ended).toBe(false)
    expect(got.items).toHaveLength(2)
    expect(got.items.every((item) => item.ok && item.shared)).toBe(true)
  })

  it('continues after a share failure', async () => {
    const a = new File(['a'], 'a.mp3')
    const b = new File(['b'], 'b.mp3')
    let uploads = 0
    let shareCalls = 0
    const fetchImpl: typeof fetch = async () => {
      shareCalls += 1
      if (shareCalls === 1) {
        return jsonResponse(500, { error: 'internal' })
      }
      return jsonResponse(202, { filename: 'b.mp3' })
    }
    const got = await uploadQueue(
      [a, b],
      true,
      undefined,
      () => {
        uploads += 1
        const name = uploads === 1 ? 'a.mp3' : 'b.mp3'
        return fakeXhr({ status: 202, body: JSON.stringify({ filename: name }) })
      },
      fetchImpl,
    )
    expect(uploads).toBe(2)
    expect(got.items[0].ok).toBe(true)
    expect(got.items[0].shareFailed).toBe(true)
    expect(got.items[1].ok).toBe(true)
    expect(got.items[1].shared).toBe('b.mp3')
  })

  it('stops the queue on upload 401', async () => {
    const a = new File(['a'], 'a.mp3')
    const b = new File(['b'], 'b.mp3')
    let uploads = 0
    const got = await uploadQueue([a, b], false, undefined, () => {
      uploads += 1
      return fakeXhr({ status: 401, body: JSON.stringify({ error: 'unauthorized' }) })
    })
    expect(uploads).toBe(1)
    expect(got.ended).toBe(true)
    expect(got.items).toHaveLength(1)
    expect(got.items[0].ok).toBe(false)
  })

  it('continues after a non-401 upload failure', async () => {
    const a = new File(['a'], 'a.mp3')
    const b = new File(['b'], 'b.mp3')
    let uploads = 0
    const got = await uploadQueue([a, b], false, undefined, () => {
      uploads += 1
      if (uploads === 1) {
        return fakeXhr({ status: 400, body: JSON.stringify({ error: 'unsupportedMediaType' }) })
      }
      return fakeXhr({ status: 202, body: JSON.stringify({ filename: 'b.mp3' }) })
    })
    expect(uploads).toBe(2)
    expect(got.items[0].ok).toBe(false)
    expect(got.items[1].ok).toBe(true)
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

describe('cloud helpers', () => {
  it('treats 501 list as cloud off and keeps start same-origin', async () => {
    expect(cloudStartHref('google')).toBe('/rest/ext/library/cloud/google/start')
    const off = await listCloud(async () => new Response(JSON.stringify({ error: 'cloudDisabled' }), { status: 501 }))
    expect(off).toEqual({ ok: false, message: copy.cloudOff, status: 501 })
    const ended = await listCloud(async () => new Response(JSON.stringify({ error: 'unauthorized' }), { status: 401 }))
    expect(ended).toEqual({ ok: false, message: copy.sessionEnded, status: 401 })
    const listed = await listCloud(async (_input, init) => {
      expect(init?.credentials).toBe('same-origin')
      return jsonResponse(200, {
        providers: ['google', 'dropbox'],
        connections: [
          {
            provider: 'google',
            status: 'connected',
            folderId: 'fold1',
            folderName: 'Music',
            imported: 1,
            skipped: 0,
            failed: 0,
            updatedAt: '2026-12-21T00:00:00Z',
          },
        ],
      })
    })
    expect(listed).toEqual({
      ok: true,
      value: {
        providers: ['google'],
        connections: [
          {
            provider: 'google',
            status: 'connected',
            folderId: 'fold1',
            folderName: 'Music',
            imported: 1,
            skipped: 0,
            failed: 0,
            updatedAt: '2026-12-21T00:00:00Z',
          },
        ],
      },
    })
  })

  it('lists folders and maps reconnect', async () => {
    const root: typeof fetch = async (input, init) => {
      expect(String(input)).toBe('/rest/ext/library/cloud/google/folders')
      expect(init?.credentials).toBe('same-origin')
      return jsonResponse(200, [{ id: 'fold1', name: 'Music' }])
    }
    expect(await listCloudFolders('google', '', root)).toEqual({ ok: true, value: [{ id: 'fold1', name: 'Music' }] })
    const fetchImpl: typeof fetch = async (input, init) => {
      expect(String(input)).toBe('/rest/ext/library/cloud/google/folders?parent=fold1')
      expect(init?.credentials).toBe('same-origin')
      return jsonResponse(200, [{ id: 'child', name: 'Albums' }])
    }
    const got = await listCloudFolders('google', 'fold1', fetchImpl)
    expect(got).toEqual({ ok: true, value: [{ id: 'child', name: 'Albums' }] })
    expect(mapCloudMessage(409, 'reconnectRequired')).toBe(copy.cloudReconnect)
    expect(mapCloudMessage(409, 'cloudNotConnected')).toBe(copy.cloudNotConnected)
    expect(mapCloudMessage(400, 'invalidCloudFolder')).toBe(copy.cloudBadFolder)
    expect(mapCloudMessage(409, 'crossDeviceLink')).toBe(copy.crossDevice)
  })

  it('picks a folder and disconnects', async () => {
    const pick: typeof fetch = async (input, init) => {
      expect(String(input)).toBe('/rest/ext/library/cloud/onedrive/folder')
      expect(init?.method).toBe('POST')
      expect(init?.credentials).toBe('same-origin')
      expect(JSON.parse(String(init?.body))).toEqual({ id: 'fold1', name: 'Music' })
      return new Response(null, { status: 202 })
    }
    expect(await pickCloudFolder('onedrive', 'fold1', 'Music', pick)).toEqual({ ok: true, value: true })
    const missing: typeof fetch = async () => jsonResponse(409, { error: 'cloudNotConnected' })
    expect(await pickCloudFolder('google', 'fold1', 'Music', missing)).toEqual({
      ok: false,
      message: copy.cloudNotConnected,
      status: 409,
    })
    const drop: typeof fetch = async (input, init) => {
      expect(String(input)).toBe('/rest/ext/library/cloud/google/disconnect')
      expect(init?.method).toBe('POST')
      expect(init?.credentials).toBe('same-origin')
      return new Response(null, { status: 204 })
    }
    expect(await disconnectCloud('google', drop)).toEqual({ ok: true, value: true })
  })

  it('rejects the old array list shape', async () => {
    const listed = await listCloud(async () => jsonResponse(200, [{ provider: 'google', status: 'connected' }]))
    expect(listed.ok).toBe(false)
  })
})
