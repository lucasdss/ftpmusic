# Spec: Library upload (device → session → Navidrome)

See [ADR-0190](../docs/adr/0190-private-upload-hardlink-share.md),
[ADR-0186](../docs/adr/0186-library-upload-session-multilib.md),
[ADR-0180](../docs/adr/0180-local-device-audio-and-read-media.md).

**Status:** ADR-0190 accepted (2026-12-09). Public-scope upload from ADR-0186
is superseded. Android UI is a follow-up, not this slice.

## Problem

Authenticated users need a path from FTP Music into the server library.
Navidrome has no upload API. The file must land in that user’s private
Navidrome library. Publishing it to the standard library is a separate hard
link, not an admin upload scope.

## Goals

1. One authenticated Subsonic user uploads one audio file into
   `{MUSIC_UPLOAD_ROOT}/private/{username}/`.
2. That user can hard-link a private basename into
   `{MUSIC_UPLOAD_ROOT}/public/shared/{username}/`, list those names, and
   unlink one public name without deleting the private bytes.
3. A process-wide pipeline sniffs magic bytes before any operator script and
   publishes with `link(2)`.
4. Empty `MUSIC_UPLOAD_ROOT` leaves the feature off (`501` before the body
   is read). A missing private directory is a clear `503`. Health
   `capabilities` omit `library.upload` / `library.pair` when upload is off;
   see [session-capabilities-spec.md](session-capabilities-spec.md).

## Non-goals

- Admin upload into `public/`, a `scope` field, and an approval queue.
- `startScan`, Navidrome admin credentials, and auto-provision of libraries
  or `private/{username}/`.
- Per-user quota and a delete-private endpoint.
- Copy fallback when `link(2)` returns `EXDEV`.
- SQLite (or any other) index of shares.
- A bundled Opus converter or a catalog scanner. `script:to-opus` is
  operator-mounted. The script does the search.
- Party guest upload. Party `memberToken` is not upload auth.
- Honoring Subsonic `uploadRole`.
- Android changes, including a library switcher (see below).

## Sequencing

1. ADR-0186’s multi-library, watcher-only indexing, and refusal to hold
   Navidrome admin credentials remain.
2. This contract is the session implementation: private upload, pipeline,
   hard-link share.
3. Android UI, including any library switcher, is a later change. This slice
   does not change the app.

---

## Architecture

```text
FTP Music  ──POST multipart──►  ftpmusic-session
                                      │
                                      ▼
                               {root}/.spool/     (temp, not a library)
                                      │  validate, optional scripts, publish
                                      ▼
                               {root}/private/{username}/
                                      │  POST .../shares  (link)
                                      ▼
                               {root}/public/shared/{username}/
                                      │
                                      ▼
                         Navidrome FS watcher indexes both names
```

| Layer | Role |
|-------|------|
| Session | Subsonic AuthZ, pipeline, `link(2)` into the private library, share/unshare |
| Volume | One filesystem for `public/`, `private/`, and `.spool` |
| Navidrome | Multi-library ACL + watcher. No upload API. No session `startScan` |
| Android | Unchanged in this slice |

Package: `ftpmusic-session/internal/library`.

---

## Filesystem and libraries

```text
{MUSIC_UPLOAD_ROOT}/
  public/                         # standard / default ND library
    shared/{username}/            # hard links this user published
  private/{username}/             # one ND library; ACL = that user (+ admins)
  .spool/                         # temp; not a library
```

**Privacy.** A bare directory is not private. Privacy is the Navidrome
library ACL. Admins see all libraries. `public/shared/{username}/` is a
folder inside the standard library, not its own library.

**Who creates directories.**

- The session does not create a Navidrome library.
- The session does not mkdir `private/{username}/`. Missing → `503`
  `{"error":"privateLibraryNotProvisioned"}`.
- The session may mkdir `public/shared/{username}/` when `public/` already
  exists (first share).
- The session may mkdir `.spool/` as temp workspace. It removes the per-upload
  temp dir after success and after failure.
- Missing `public/` → `500`. The session does not create `public/`.

**Username path segment.** The authenticated Subsonic username must match
`[A-Za-z0-9._-]+`, and `.` and `..` are rejected. Otherwise `400`
`invalidUsername`. Do not slug or rewrite the username.

**Same filesystem.** `public/`, `private/`, and `.spool` support `link(2)`
between them. No copy fallback. `EXDEV` → `409`
`{"error":"crossDeviceLink"}`.

**Two names, one inode.** Navidrome indexes the private library path and the
shared path. Listeners of both libraries see two catalog rows. Disk blocks
are not duplicated.

---

## Session config

| Env | Default | Meaning |
|-----|---------|---------|
| `MUSIC_UPLOAD_ROOT` | empty | Empty → every library route returns `501` `uploadDisabled` before the body is read. Process still boots. |
| `UPLOAD_MAX_BYTES` | `104857600` | Max upload size (100 MiB) |
| `UPLOAD_PIPELINE` | `validate,publish` | Process-wide step list. Not per user. |
| `UPLOAD_SCRIPTS_DIR` | empty | Required when any step is `script:<basename>` |
| `UPLOAD_SCRIPT_TIMEOUT` | `2m` | Per script step. `10m` and `30s` are valid overrides. |

Unset `UPLOAD_PIPELINE` means `validate,publish`. A set but empty value is
invalid.

**Startup refuses to boot** when any of these hold:

- The pipeline is empty, or a step is not `validate`, `publish`, or
  `script:<basename>` with basename `[A-Za-z0-9._-]+`.
- `publish` is missing or is not the last step.
- `validate` is missing, or any `script:` step appears before `validate`.
- A `script:` step is present and `UPLOAD_SCRIPTS_DIR` is unset, or
  `UPLOAD_SCRIPTS_DIR/basename` is missing or not executable.
- `UPLOAD_SCRIPT_TIMEOUT` is set and does not parse as a duration.

The timeout applies to each script step on its own. It is not a hidden
shorter cap. `validate` and `publish` are not under that timer.

A stock process with upload env unset uses the default pipeline (no scripts)
and boots. Library routes then return `501` until `MUSIC_UPLOAD_ROOT` is set.

---

## Pipeline

`UPLOAD_PIPELINE` is one process-wide list.

1. **`validate` (builtin).** Magic-byte sniff of the artifact. Reject
   non-audio with `400` `{"error":"unsupportedMediaType"}`. Do not trust
   `Content-Type`. This step runs before every script.
2. **`script:<basename>`.** `exec` `UPLOAD_SCRIPTS_DIR/basename` directly.
   No shell. Basename `[A-Za-z0-9._-]+` only.
3. **`publish` (builtin, last).** `link(2)` the current artifact into
   `private/{username}/` under its basename. Do not overwrite a different
   inode already at that name (`500`, existing bytes kept). On success the
   temp dir is removed; the private name holds the inode.

`script:to-opus` is an operator-mounted example. This phase does not ship
that script or a scanner.

### Script contract

- `argv[1]` is the artifact path inside the temp dir.
- The child environment is only:
  - `PATH`
  - `FTPMUSIC_UPLOAD_USER` — Subsonic username
  - `FTPMUSIC_UPLOAD_FILENAME` — sanitized client basename
  - `FTPMUSIC_UPLOAD_MIME` — sniffed type, not the client `Content-Type`
  - `FTPMUSIC_UPLOAD_DIR` — this upload’s temp dir
  - `FTPMUSIC_PUBLIC_ROOT` — `{MUSIC_UPLOAD_ROOT}/public`
- No Subsonic password, token, salt, or other parent environment.

The script may:

- replace the artifact in place, or
- print one line `artifact:<basename>` naming a regular file that stays in
  the temp dir, or
- print one line `source:<relative path under the public root>`.

`source` must not contain `..`, must not be absolute, and must be a regular
file. Do not follow symlinks. The session hard-links that public file into
the private library and discards the temp bytes. The script performs any
search. Any other stdout, a non-zero exit, or a `source` / `artifact` line
that fails those rules fails the step.

**Failure.** A failed script step returns

```json
{"error":"pipelineFailed","step":"script:to-opus"}
```

`step` is the pipeline token. The temp dir is removed. Nothing new is left
in the private library.

`publish` does not use `pipelineFailed` for link errors: missing private dir
is `503` (checked before the pipeline), `EXDEV` is `409`, other I/O is
`500`. Those paths also remove the temp dir and leave the private library
unchanged.

---

## API contract

Register the routes on the gateway mux **before** `/rest/` pass-through
(same pattern as `/rest/ext/party/*`).

**Auth (all four methods):** Subsonic query `u` plus `t`+`s` or `p` (and
`v`, `c`), via existing `auth.Validate`. Party `memberToken` alone → `401`
`{"error":"unauthorized"}`.

**Off:** `MUSIC_UPLOAD_ROOT` empty or unset → `501`
`{"error":"uploadDisabled"}` before the body is read.

**Filename rules** (`400` `{"error":"invalidFilename"}`): empty, `.`, `..`,
any `/` or `\`, or NUL, or a leading dot. Basename only. The same rule
applies to the share JSON field and the unshare path segment. A username
that fails its own charset is `400` `invalidUsername`, not
`invalidFilename`.

### `POST /rest/ext/library/upload`

`multipart/form-data`, exactly one file part (`file`). No `scope` field. A
`scope` part does not select a destination.

1. Empty root → `501` (body not read).
2. Auth → `401`.
3. Username segment → `400` `invalidUsername`.
4. `private/{username}/` missing → `503` `privateLibraryNotProvisioned`
   (body not read; directory not created).
5. Read the one file part, capped at `UPLOAD_MAX_BYTES` → `413`
   `{"error":"fileTooLarge"}`.
6. Sanitize the client filename → `400` `invalidFilename`.
7. Write the bytes under `.spool/` and run the pipeline.
8. `202 Accepted`:

```json
{"filename":"song.mp3","message":"queued for indexing"}
```

`filename` is the basename linked into `private/{username}/`. No library id
and no scan job id. Indexing is the Navidrome watcher.

### `POST /rest/ext/library/shares`

JSON body `{"filename":"song.mp3"}`. Hard-link that private basename into
`public/shared/{username}/`.

1. Empty root → `501` before the body is read.
2. Auth → `401`. Username → `400` `invalidUsername`.
3. Bad `filename` → `400` `invalidFilename`.
4. `private/{username}/` missing → `503`.
5. Private file missing → `404` `{"error":"notFound"}`.
6. `public/` missing → `500`.
7. mkdir `public/shared/{username}/` if needed.
8. If any name in that share folder is already the same inode, do not add
   another link. `202` with that existing public basename.
9. If the destination basename exists as a different inode, do not replace
   it → `500`.
10. `link(2)`. `EXDEV` → `409` `crossDeviceLink`. Other I/O → `500`.
11. `202`:

```json
{"filename":"song.mp3","shared":true}
```

`filename` is the public basename. `shared` is true.

### `DELETE /rest/ext/library/shares/{filename}`

Unlink only `public/shared/{username}/{filename}`. Private bytes stay.
There is no delete-private endpoint.

1. Empty root → `501`.
2. Auth → `401`. Username illegal → `400` `invalidUsername`. Filename illegal → `400` `invalidFilename`.
3. `public/` missing → `500`.
4. That public name is absent → `404` `notFound`.
5. `204` with no body.

### `GET /rest/ext/library/shares`

List basenames directly inside `public/shared/{username}/`. No recursion.
No SQLite. Skip `.` and `..`.

1. Empty root → `501`.
2. Auth → `401`. Username illegal → `400` `invalidUsername`.
3. `public/` missing → `500`.
4. Share folder absent → `200` `[]`.
5. Otherwise `200` with a JSON array:

```json
["song.mp3"]
```

### AuthZ matrix

| Caller | Route | Condition | Result |
|--------|-------|-----------|--------|
| Subsonic user | `POST …/upload` | private dir exists, pipeline ok | `202` into `private/{username}/` |
| Subsonic user | `POST …/shares` | private file exists | `202` hard link, or existing public name |
| Subsonic user | `DELETE …/shares/{filename}` | public name exists | `204`; private bytes stay |
| Subsonic user | `GET …/shares` | `public/` exists | `200` array of basenames |
| Subsonic user | upload or share | private dir missing | `503 privateLibraryNotProvisioned` |
| Any | any | `memberToken` only, or bad Subsonic auth | `401` |
| Any | any | empty `MUSIC_UPLOAD_ROOT` | `501 uploadDisabled` |
| Admin | any | — | Same as that user. No public-scope write. |

There is no `403` admin gate on these routes.

### Error responses

| HTTP | `error` | When |
|------|---------|------|
| 400 | `invalidFilename` | Basename rejected |
| 400 | `invalidUsername` | Username segment rejected, including `.` and `..` |
| 400 | `unsupportedMediaType` | `validate` sniff is not audio. No `step` field |
| 401 | `unauthorized` | Subsonic auth failed; `memberToken` alone |
| 404 | `notFound` | Share of a missing private file, or unshare of a missing public name |
| 409 | `crossDeviceLink` | `link(2)` returned `EXDEV`. No copy |
| 413 | `fileTooLarge` | Over `UPLOAD_MAX_BYTES` |
| 422 | `pipelineFailed` | Script step failed. Body includes `step`. Temp dir removed. Private library unchanged |
| 500 | — | `public/` missing, destination name is a different inode, or other I/O |
| 501 | `uploadDisabled` | Empty `MUSIC_UPLOAD_ROOT`, before the body is read |
| 503 | `privateLibraryNotProvisioned` | `private/{username}/` missing. Not created |

---

## Web upload page

Browser ingest is [ADR-0193](../docs/adr/0193-library-upload-pairing.md)
and [library-upload-web-spec.md](library-upload-web-spec.md): `/library`
redeems a phone pairing code, then posts to these routes with a cookie.
The app does not upload files.

## Android (follow-up, not this slice)

This slice does not change the Android app.

The app calls `getArtists` and `getAlbumList2` with no `musicFolderId` and
has no library column. After the watcher indexes a private upload, those
tracks mix into the existing Artists and Albums lists. Listeners who can
see both the standard library and the private library also see two catalog
rows when a file has been shared (two names, one inode).

A library switcher is a later app change. `getArtist` does not honor
`musicFolderId` (navidrome issue 5539), so a future switcher cannot use that
parameter to filter an artist.

Device browse and play stay on ADR-0180. No upload sheet ships with this
contract.

---

## Ops (summary)

Full checklist:
[WEB_JAM_NAVIDROME_INTEGRATION.md](../docs/WEB_JAM_NAVIDROME_INTEGRATION.md)
§3.6 and
[NAVIDROME_SESSION_SIDECAR.md](../docs/NAVIDROME_SESSION_SIDECAR.md) §10.1.

1. One music volume, mounted rw on the session. Navidrome may stay `:ro`.
   `public/`, `private/`, and `.spool` must be the same filesystem.
2. `public/` is the default Navidrome library path. Do not point a library
   at the volume root, at `public/shared`, or at `.spool`.
3. Per user: mkdir `private/{username}`, create the Navidrome library, assign
   the ACL, verify `getMusicFolders`. Admins see all libraries.
4. Leave `MUSIC_UPLOAD_ROOT` unset to keep routes at `501`. Set the pipeline
   env only when enabling. Default pipeline is `validate,publish`.
5. Watcher only. No session admin credentials and no `startScan`.

---

## Doc history

- 2026-12-05: ADR-0186 design gate (admin `scope=public` and private scope).
- 2026-12-09: ADR-0190. This spec is the private-upload and hard-link-share
  contract. The public-scope API, AuthZ, and Android sheet from the 2026-12-05
  text are withdrawn. Android remains a follow-up.
- 2026-12-13: ADR-0192. Upload UI is the `/library` SPA. Android stays read-only.
- 2026-12-13: ADR-0193. Page auth is a phone pairing code plus idle cookie.

## Implementation

- Go: `internal/library` (not `internal/upload`), gateway routes, config,
  OpenAPI. No Navidrome admin client.
- Deploy: commented examples in `deploy/docker-compose.yml` and
  `.env.example` until an operator enables the feature.
- Android: not this slice.
