import { useCallback, useEffect, useId, useRef, useState, type FormEvent } from 'react'
import {
  listSessions,
  listShares,
  type LibrarySession,
  redeemCode,
  revokeSession,
  signOut,
  unshareFile,
  uploadThenMaybeShare,
} from './client'
import { copy } from './copy'

export default function App() {
  const [signedIn, setSignedIn] = useState(false)
  const [code, setCode] = useState('')
  const [shares, setShares] = useState<string[]>([])
  const [sessions, setSessions] = useState<LibrarySession[]>([])
  const [file, setFile] = useState<File | null>(null)
  const [alsoPublic, setAlsoPublic] = useState(false)
  const [busy, setBusy] = useState(false)
  const [progress, setProgress] = useState<number | null>(null)
  const [status, setStatus] = useState('')
  const formId = useId()
  const signedRef = useRef(false)
  signedRef.current = signedIn

  const onEnded = useCallback(() => {
    setSignedIn(false)
    setShares([])
    setSessions([])
    setFile(null)
    setProgress(null)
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
    void refresh()
  }, [refresh])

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
    if (!file || busy) {
      return
    }
    setBusy(true)
    setStatus('')
    setProgress(0)
    const result = await uploadThenMaybeShare(file, alsoPublic, (loaded, total) => {
      if (total > 0) {
        setProgress(Math.round((loaded / total) * 100))
      }
    })
    setBusy(false)
    setProgress(null)
    if (!result.ok) {
      if (result.status === 401) {
        onEnded()
      }
      setStatus(result.message)
      return
    }
    const bits = [result.value.queued]
    if (result.value.shared) {
      bits.push(copy.published(result.value.shared))
    }
    setStatus(bits.join(' '))
    setFile(null)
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
            value={code}
            onChange={(e) => setCode(e.target.value)}
            required
          />
          <button type="submit" disabled={busy || code.trim() === ''}>
            Continue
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
        <button type="button" className="quiet" onClick={() => void onSignOut()}>
          Sign out
        </button>
      </header>
      <p className="lede">Files land in your private library. Publish is optional.</p>
      <form className="stack" onSubmit={onUpload}>
        <label htmlFor={`${formId}-file`}>Audio file</label>
        <input
          id={`${formId}-file`}
          name="file"
          type="file"
          accept="audio/*"
          onChange={(e) => setFile(e.target.files?.[0] ?? null)}
        />
        <label className="check">
          <input type="checkbox" checked={alsoPublic} onChange={(e) => setAlsoPublic(e.target.checked)} />
          Also add to the public library
        </label>
        <button type="submit" disabled={busy || !file}>
          Upload
        </button>
        {progress !== null ? (
          <div
            className="progress"
            role="progressbar"
            aria-valuemin={0}
            aria-valuemax={100}
            aria-valuenow={progress}
            aria-label="Upload progress"
          >
            {progress}%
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
            {sessions.map((row) => (
              <li key={row.id}>
                <span>
                  {row.label || row.status}
                  {row.current ? ' (this browser)' : ''}
                  {row.status === 'pending' ? ' · waiting' : ''}
                </span>
                <button
                  type="button"
                  className="quiet"
                  disabled={busy}
                  onClick={() => void onRevoke(row.id, row.current)}
                >
                  Revoke
                </button>
              </li>
            ))}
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
                <button type="button" className="quiet" disabled={busy} onClick={() => void onUnshare(name)}>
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
