import {
  useCallback,
  useEffect,
  useId,
  useRef,
  useState,
  type DragEvent,
  type FormEvent,
} from 'react'
import {
  filterAudioFiles,
  listSessions,
  listShares,
  type LibrarySession,
  redeemCode,
  revokeSession,
  signOut,
  unshareFile,
  uploadQueue,
} from './client'
import { copy } from './copy'

export default function App() {
  const [bootstrapping, setBootstrapping] = useState(true)
  const [signedIn, setSignedIn] = useState(false)
  const [code, setCode] = useState('')
  const [shares, setShares] = useState<string[]>([])
  const [sessions, setSessions] = useState<LibrarySession[]>([])
  const [files, setFiles] = useState<File[]>([])
  const [alsoPublic, setAlsoPublic] = useState(false)
  const [busy, setBusy] = useState(false)
  const [progress, setProgress] = useState<number | null>(null)
  const [queueLabel, setQueueLabel] = useState('')
  const [status, setStatus] = useState('')
  const [dragging, setDragging] = useState(false)
  const formId = useId()
  const codeHintId = `${formId}-code-hint`
  const fileInputRef = useRef<HTMLInputElement>(null)
  const signedRef = useRef(false)
  signedRef.current = signedIn

  const onEnded = useCallback(() => {
    setSignedIn(false)
    setShares([])
    setSessions([])
    setFiles([])
    setProgress(null)
    setQueueLabel('')
    if (fileInputRef.current) {
      fileInputRef.current.value = ''
    }
  }, [])

  const refresh = useCallback(async () => {
    const listed = await listSessions()
    if (!listed.ok) {
      if (listed.status === 401) {
        const announce = signedRef.current
        onEnded()
        if (announce) {
          setStatus(listed.message)
        }
        return
      }
      if (listed.status === 501) {
        setSessions([])
        setStatus(listed.message)
        return
      }
      setStatus(listed.message)
      return
    }
    setSignedIn(true)
    setSessions(listed.value)
    const pub = await listShares()
    if (pub.ok) {
      setShares(pub.value)
    } else if (pub.status === 401) {
      onEnded()
      setStatus(pub.message)
    } else if (pub.status === 501) {
      setStatus(pub.message)
    }
  }, [onEnded])

  useEffect(() => {
    void (async () => {
      await refresh()
      setBootstrapping(false)
    })()
  }, [refresh])

  function takeFiles(list: FileList | File[] | null) {
    if (!list) {
      setFiles([])
      return
    }
    const { files: audio, trimmed } = filterAudioFiles(list)
    setFiles(audio)
    if (audio.length === 0) {
      setStatus(copy.noAudio)
      return
    }
    setStatus(trimmed ? copy.queueTrimmed : '')
  }

  async function onRedeem(e: FormEvent) {
    e.preventDefault()
    setBusy(true)
    setStatus('')
    const got = await redeemCode(code)
    setBusy(false)
    if (!got.ok) {
      setStatus(got.message)
      return
    }
    setCode('')
    setSignedIn(true)
    await refresh()
  }

  async function onSignOut() {
    if (busy) {
      return
    }
    setBusy(true)
    const got = await signOut()
    setBusy(false)
    if (!got.ok) {
      setStatus(got.message)
      return
    }
    onEnded()
    setStatus('')
  }

  async function onRevoke(id: string, current: boolean) {
    if (busy) {
      return
    }
    setBusy(true)
    const got = await revokeSession(id)
    setBusy(false)
    if (!got.ok) {
      if (got.status === 401) {
        onEnded()
      }
      setStatus(got.message)
      return
    }
    if (current) {
      onEnded()
      return
    }
    await refresh()
  }

  async function onUpload(e: FormEvent) {
    e.preventDefault()
    if (files.length === 0 || busy) {
      return
    }
    setBusy(true)
    setStatus('')
    setProgress(0)
    const { files: queued, trimmed } = filterAudioFiles(files)
    const result = await uploadQueue(queued, alsoPublic, (p) => {
      setQueueLabel(copy.uploadingOf(p.index + 1, p.count))
      if (p.total > 0) {
        setProgress(Math.round((p.loaded / p.total) * 100))
      } else {
        setProgress(0)
      }
    })
    setBusy(false)
    setProgress(null)
    setQueueLabel('')
    if (fileInputRef.current) {
      fileInputRef.current.value = ''
    }
    setFiles([])

    if (result.ended) {
      onEnded()
      const last = result.items[result.items.length - 1]
      setStatus(last?.message || copy.sessionEnded)
      return
    }

    const ok = result.items.filter((item) => item.ok).length
    const failed = result.items.filter((item) => !item.ok).length
    const bits: string[] = []
    if (trimmed) {
      bits.push(copy.queueTrimmed)
    }
    if (result.items.length === 1) {
      bits.push(result.items[0].message)
    } else {
      bits.push(copy.queueSummary(ok, failed))
      const detail =
        result.items.find((item) => !item.ok) ?? result.items.find((item) => item.shareFailed)
      if (detail) {
        bits.push(detail.message)
      }
    }
    setStatus(bits.join(' '))
    await refresh()
  }

  async function onUnshare(name: string) {
    if (busy) {
      return
    }
    setBusy(true)
    const result = await unshareFile(name)
    setBusy(false)
    if (!result.ok) {
      if (result.status === 401) {
        onEnded()
      }
      setStatus(result.message)
      return
    }
    setStatus(copy.unshared)
    await refresh()
  }

  function onDragOver(e: DragEvent) {
    e.preventDefault()
    e.stopPropagation()
    setDragging(true)
  }

  function onDragLeave(e: DragEvent) {
    e.preventDefault()
    e.stopPropagation()
    setDragging(false)
  }

  function onDrop(e: DragEvent) {
    e.preventDefault()
    e.stopPropagation()
    setDragging(false)
    if (busy) {
      return
    }
    takeFiles(e.dataTransfer.files)
  }

  if (bootstrapping) {
    return (
      <main className="page">
        <h1>Your library</h1>
        <p className="lede" role="status" aria-live="polite">
          Checking session…
        </p>
      </main>
    )
  }

  if (!signedIn) {
    return (
      <main className="page">
        <h1>Your library</h1>
        <p className="lede">Start a session in the FTP Music app, then type the code here.</p>
        <form className="stack" onSubmit={onRedeem}>
          <label htmlFor={`${formId}-code`}>Code</label>
          <input
            id={`${formId}-code`}
            type="text"
            name="code"
            autoComplete="one-time-code"
            inputMode="text"
            spellCheck={false}
            placeholder={copy.codeHint}
            aria-describedby={codeHintId}
            maxLength={16}
            value={code}
            onChange={(e) => setCode(e.target.value)}
            required
          />
          <p id={codeHintId} className="hint">
            Format {copy.codeHint}; hyphen optional.
          </p>
          <button type="submit" disabled={busy || code.trim() === ''}>
            {busy ? 'Checking…' : 'Continue'}
          </button>
        </form>
        <p className="live" role="status" aria-live="polite">
          {status}
        </p>
      </main>
    )
  }

  return (
    <main className="page">
      <header className="top">
        <h1>Your library</h1>
        <button type="button" className="quiet" disabled={busy} onClick={() => void onSignOut()}>
          Sign out
        </button>
      </header>
      <p className="lede">Files land in your private library. Publish is optional.</p>
      <form className="stack" onSubmit={(e) => void onUpload(e)}>
        <label
          htmlFor={`${formId}-file`}
          className={dragging ? 'dropzone dropzone-active' : 'dropzone'}
          onDragOver={onDragOver}
          onDragEnter={onDragOver}
          onDragLeave={onDragLeave}
          onDrop={onDrop}
        >
          <span className="dropzone-title">{copy.pickFiles}</span>
          {files.length > 0 ? <span className="dropzone-meta">{copy.selectedCount(files.length)}</span> : null}
          <input
            ref={fileInputRef}
            id={`${formId}-file`}
            name="file"
            type="file"
            accept="audio/*"
            multiple
            disabled={busy}
            onChange={(e) => takeFiles(e.target.files)}
          />
        </label>
        <label className="check">
          <input
            type="checkbox"
            checked={alsoPublic}
            disabled={busy}
            onChange={(e) => setAlsoPublic(e.target.checked)}
          />
          Also add to the public library
        </label>
        <button type="submit" disabled={busy || files.length === 0}>
          Upload
        </button>
        {progress !== null ? (
          <div
            className="progress"
            role="progressbar"
            aria-valuemin={0}
            aria-valuemax={100}
            aria-valuenow={progress}
            aria-label={queueLabel || 'Upload progress'}
          >
            {queueLabel ? `${queueLabel} · ${progress}%` : `${progress}%`}
          </div>
        ) : null}
      </form>
      <p className="live" role="status" aria-live="polite">
        {status}
      </p>
      <section className="published" aria-labelledby={`${formId}-sess`}>
        <h2 id={`${formId}-sess`}>Sessions</h2>
        {sessions.length === 0 ? (
          <p className="empty">{copy.emptySessions}</p>
        ) : (
          <ul>
            {sessions.map((row) => {
              const label = row.label || row.status
              return (
                <li key={row.id}>
                  <span>
                    {label}
                    {row.current ? ' (this browser)' : ''}
                    {row.status === 'pending' ? ' · waiting' : ''}
                  </span>
                  <button
                    type="button"
                    className="quiet"
                    disabled={busy}
                    aria-label={`Revoke ${label}`}
                    onClick={() => void onRevoke(row.id, row.current)}
                  >
                    Revoke
                  </button>
                </li>
              )
            })}
          </ul>
        )}
      </section>
      <section className="published" aria-labelledby={`${formId}-pub`}>
        <h2 id={`${formId}-pub`}>Published</h2>
        {shares.length === 0 ? (
          <p className="empty">{copy.emptyShares}</p>
        ) : (
          <ul>
            {shares.map((name) => (
              <li key={name}>
                <span>{name}</span>
                <button
                  type="button"
                  className="quiet"
                  disabled={busy}
                  aria-label={`Unshare ${name}`}
                  onClick={() => void onUnshare(name)}
                >
                  Unshare
                </button>
              </li>
            ))}
          </ul>
        )}
      </section>
    </main>
  )
}
