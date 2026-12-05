# Spec: Library upload (device → session → Navidrome)

See [ADR-0186](../docs/adr/0186-library-upload-session-multilib.md),
[ADR-0180](../docs/adr/0180-local-device-audio-and-read-media.md),
[local-device-audio-spec.md](local-device-audio-spec.md).

**Status:** Design accepted; implementation pending (after ADR-0180 play/browse).

## Problem

Users can (will) browse audio on the phone via ADR-0180, but cannot push a
chosen file into the Navidrome library from FTP Music. Navidrome has no upload
API. Shared vs personal collections need real privacy (multi-library ACLs), not
a folder name under one library.

## Goals

1. Authenticated host users upload **one** audio file at a time through
   `ftpmusic-session` into a shared volume Navidrome watches.
2. **Public** scope: admins only → `{MUSIC_UPLOAD_ROOT}/public/`.
3. **Private** scope: each user → `{MUSIC_UPLOAD_ROOT}/private/{username}/`
   backed by a Navidrome library ACL for that user.
4. Android entry: Library → **On this device** → Upload to server (ADR-0180).
5. Clear errors when private library was never provisioned; feature off when
   `MUSIC_UPLOAD_ROOT` is unset.

## Non-goals (v1)

- Capabilities / preflight GET endpoint.
- Folder pattern / artist-album path engine.
- Auto-provision of ND libraries via Native API.
- Session-held ND admin credentials or `startScan` after write.
- Scan-status polling UI.
- Open-with → upload (Open-with remains play-only).
- Multi-file batch upload.
- Party guest upload.
- Merging `local:` rows into Room as Subsonic entities before ND indexes them.
- Honoring Subsonic `uploadRole`.

## Sequencing

1. Implement ADR-0180 (permissions, `local:`, DEVICE tab, playLocal).
2. Implement session upload + Android sheet on device rows.
3. Do not expose upload UI if the server returns `501` (feature disabled).

---

## Architecture

```text
On this device (MediaStore / local:)
        │
        ▼
FTP Music  ──POST multipart──►  ftpmusic-session
                                      │
                                      ▼
                         {MUSIC_UPLOAD_ROOT}/public/
                         {MUSIC_UPLOAD_ROOT}/private/{user}/
                                      │
                                      ▼
                         Navidrome FS watcher → index
```

| Layer | Role |
|-------|------|
| Android | Pick `local:` URI, scope sheet, Subsonic auth on POST |
| Session | AuthZ, sanitize, size/MIME, atomic write |
| Volume | Shared music tree |
| Navidrome | Multi-library ACL + watcher (no upload API) |

---

## Filesystem and libraries

```text
{MUSIC_UPLOAD_ROOT}/
  public/                 # ND default / shared library path
  private/
    {username}/           # one ND library per user; ACL = that user (+ admins)
```

**Username path segment:** use the Subsonic authenticated username after
sanitizing to a safe directory name: allow `[A-Za-z0-9._-]+` only; reject empty
or other characters with `400`. Do not create parent dirs for private on the
fly — operator must have created `private/{username}/` already.

**Volumes (Compose intent):**

- Session: mount music volume **rw**; `MUSIC_UPLOAD_ROOT=/music` (or equivalent).
- Navidrome: same tree **`:ro`** is fine; watcher observes sibling writes.

---

## Session config

| Env | Default | Meaning |
|-----|---------|---------|
| `MUSIC_UPLOAD_ROOT` | empty | Empty → upload disabled (`501`) |
| `UPLOAD_MAX_BYTES` | `104857600` (100 MiB) | Hard cap on body / file |

---

## API contract

### `POST /rest/ext/library/upload`

Register on the gateway mux **before** `/rest/` pass-through (same pattern as
`/rest/ext/party/*`).

**Auth:** Subsonic query or form fields (`u`, `t`+`s` or `p`, `c`, `v`), validated
with existing `auth.Validate` (ND `getUser` / `ping` cache).

**Content-Type:** `multipart/form-data`

| Part / param | Required | Notes |
|--------------|----------|-------|
| `file` | yes | Single file part |
| `scope` | yes | `public` or `private` (query or form field) |

**Handler steps (normative):**

1. `MUSIC_UPLOAD_ROOT` empty → `501`
2. Extract + validate Subsonic creds → `401` on failure
3. Parse `scope`; invalid/missing → `400`
4. If `scope=public`: require `adminRole` from `getUser` → else `403`
5. Parse multipart; enforce `UPLOAD_MAX_BYTES` via `LimitReader` → `413`
6. Allowlist MIME (declared + sniff first 512 bytes) → `400` on reject
7. `sanitizeFilename` on client filename → `400` if empty/unsafe
8. Resolve dest dir:
   - public → `{root}/public/`
   - private → `{root}/private/{username}/`
9. `Stat` dest dir: missing private → `503` `{ "error": "privateLibraryNotProvisioned" }`;
   missing public → `500` (misconfiguration)
10. Write `{dest}/.tmp_{uuid}{ext}` then `Rename` to final name; on failure
    best-effort remove tmp
11. Respond **`202 Accepted`**

**Success body (JSON):**

```json
{
  "scope": "private",
  "filename": "song.mp3",
  "message": "queued for indexing"
}
```

No library IDs, no scan job id.

### AuthZ matrix

| scope | Caller | Dest exists | Result |
|-------|--------|-------------|--------|
| public | admin | yes | `202` write `public/` |
| public | non-admin | — | `403` |
| private | auth user | yes | `202` write `private/{user}/` |
| private | auth user | no | `503 privateLibraryNotProvisioned` |
| * | invalid/missing auth | — | `401` |
| * | feature off | — | `501` |
| * | party member token only | — | `401` (Subsonic required) |

### Filename sanitization

- Reject empty name.
- Strip path separators (`/`, `\`), NUL, and `..` components.
- Reject leading `.` (no hidden / tmp collision with `.tmp_`).
- Preserve a simple extension if present (e.g. `.mp3`, `.flac`, `.m4a`, `.opus`,
  `.ogg`, `.wav`, `.aac`).
- If the sanitized final path already exists, append a short suffix before the
  extension (e.g. `song-2.mp3`) rather than overwrite.

### MIME allowlist (v1)

Accept when declared type **or** sniffed type is in:

- `audio/mpeg`, `audio/mp4`, `audio/m4a`, `audio/aac`
- `audio/flac`, `audio/x-flac`
- `audio/ogg`, `audio/opus`, `application/ogg`
- `audio/wav`, `audio/x-wav`, `audio/wave`

Reject `application/octet-stream` unless sniff clearly matches an allowlisted
audio type. Reject images, video, archives, executables.

### Error responses

| HTTP | `error` code (JSON when body present) | Meaning |
|------|----------------------------------------|---------|
| 400 | `invalidScope` / `invalidFilename` / `unsupportedMediaType` | Bad input |
| 401 | `unauthorized` | Auth failed |
| 403 | `adminRequired` | Public without admin |
| 413 | `fileTooLarge` | Over `UPLOAD_MAX_BYTES` |
| 501 | `uploadDisabled` | Empty `MUSIC_UPLOAD_ROOT` |
| 503 | `privateLibraryNotProvisioned` | Private dir missing |
| 500 | — | Public dir missing or I/O failure |

---

## UI/UX design

### Hero and one job

**Surface:** Library → **On this device**  
**Job:** Upload one device track to the server library (choose public vs private
when allowed).

No secondary chrome: no folder browser, batch bar, scan timeline, or capability
chips.

### Prerequisite (ADR-0180)

- `LibraryTab.DEVICE` / `library?tab=device`
- Runtime `READ_MEDIA_AUDIO` (or legacy storage ≤32)
- Rows with `mediaId = local:…` and resolvable content URI
- Existing `getUser` → `isAdmin` / `adminRole` (radio CRUD pattern)

### Entry (single)

| Allowed | Not in v1 |
|---------|-----------|
| Device track overflow menu or long-press → **Upload to server** | Open-with / share intent |
| | Subsonic / cached server rows |
| | Party guest UI |
| | Multi-select batch |

If upload is disabled (`501`) or server unreachable for a probe at first open,
hide or disable the action with a short reason (optional: only discover on tap).

### Sheet wireframe

```text
┌─────────────────────────────────────┐
│ Upload to server                    │
│                                     │
│  ( ) My private library             │  ← default selected
│  ( ) Public library                 │  ← only if adminRole
│                                     │
│         [ Cancel ]    [ Upload ]    │
└─────────────────────────────────────┘
```

Non-admin: omit Public row entirely (do not show disabled).

### States

| State | UI |
|-------|-----|
| Idle | Sheet with radios + Cancel / Upload |
| Uploading | Indeterminate progress; buttons disabled; Announce “Uploading” |
| Success | Dismiss sheet; snackbar/toast: **Uploaded. May take a moment to appear.** |
| Error 403 | Keep sheet or snackbar: **You need admin access to upload to the public library.** |
| Error 413 | **File too large (max 100 MB).** |
| Error 400 MIME | **Only audio files can be uploaded.** |
| Error 503 provision | **Your private library hasn't been set up yet. Contact your server admin.** |
| Error 501 | **Uploading isn't enabled on this server.** |
| Network | **Upload failed. Check your connection.** |

No `getScanStatus` spinner. Success copy sets watcher expectation.

### Accessibility

- Modal bottom sheet: focus moves into sheet; Escape / system back = Cancel.
- Radios: clear labels; Public omitted from a11y tree when hidden.
- Progress: `progressBar` semantics or live region “Uploading”.
- Errors: snackbar or inline text associated with the sheet (TalkBack readable).
- Touch targets ≥ 48 dp for Cancel / Upload / radios.

### Copy rules

- Prefer short sentences; no “seamless indexing” marketing.
- Do not promise instantaneous library appearance.
- Do not mention Navidrome multi-library jargon in UI; “private library” /
  “public library” is enough.

---

## Ops (summary)

Full checklist lives in
[WEB_JAM_NAVIDROME_INTEGRATION.md](../docs/WEB_JAM_NAVIDROME_INTEGRATION.md)
and [NAVIDROME_SESSION_SIDECAR.md](../docs/NAVIDROME_SESSION_SIDECAR.md).

1. Share music volume with session (rw) and ND (ro or rw).
2. Ensure `/music/public` exists and is the ND default library path.
3. Per user: mkdir `private/{username}` → ND create library → assign ACL →
   verify `getMusicFolders`.
4. Set `MUSIC_UPLOAD_ROOT`; leave unset to keep upload off.
5. Rely on ND watcher; do not configure session admin scan credentials.

---

## Acceptance (design gate — 2026-12-05)

- [x] AuthZ matrix matches ADR-0186 (admin public / user private).
- [x] Watcher-only; no startScan client.
- [x] `privateLibraryNotProvisioned` documented and mapped in UI.
- [x] ADR-0180 sequencing respected.
- [x] UI sheet + toast + errors cover the table above.
- [x] Ops provisioning steps copy-pasteable in runbooks.
- [x] v1 non-goals list includes challenge cuts (capabilities, auto-provision,
      batch, Open-with upload, folder patterns, scan poll).

## Implementation foreshadow (out of scope for this doc round)

- Go: `internal/upload`, route in `httpserver`, config fields, OpenAPI,
  compose volume env.
- Android: `LibraryUploadRepository`, sheet on DEVICE rows, reuse `isAdmin`.
- Tests: sanitize, AuthZ, MIME/size, destDir missing, Android error mapping.
