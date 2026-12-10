# ADR-0186: Session library upload + Navidrome multi-library

Date: 2026-12-05  
Status: Accepted; public-scope upload superseded by ADR-0190 (design; implementation in progress).  
Public-scope upload in this ADR is superseded by [ADR-0190](0190-private-upload-hardlink-share.md); multi-library, watcher-only indexing, and no ND admin credentials still stand.  
Related: [ADR-0180](0180-local-device-audio-and-read-media.md),
[ADR-0151](0151-server-radio-crud-admin.md),
[specs/library-upload-spec.md](../../specs/library-upload-spec.md),
[WEB_JAM_NAVIDROME_INTEGRATION.md](../WEB_JAM_NAVIDROME_INTEGRATION.md),
[NAVIDROME_SESSION_SIDECAR.md](../NAVIDROME_SESSION_SIDECAR.md)

## Background and Forces

Navidrome has no music-file upload API (classic Subsonic exposes `uploadRole`
but no upload method). The library is a filesystem tree that ND indexes.
Operators already place files via rsync/SFTP/Syncthing; that is opaque to FTP
Music.

ADR-0180 adds **On this device** (MediaStore + `READ_MEDIA_AUDIO`). Users will
want a deliberate path to push selected device tracks into the server library
without leaving the app. Privacy matters: some uploads should be visible to
everyone (shared/public library); others only to the uploading user.

Navidrome multi-library (v0.58+) provides separate FS roots and per-user library
ACLs. A subdirectory under a single shared library is **not** private after
scan. `ftpmusic-session` already fronts ND with Subsonic auth validation and
`/rest/ext/*` ownership; compose today mounts music **read-only on ND only** and
session has no music volume.

`startScan` is admin-only. Putting ND admin credentials in the session for
post-upload scans adds secrets and a second client surface. ND’s filesystem
watcher already indexes new files under watched library paths.

## Decision

1. **Owner:** `ftpmusic-session` exposes `POST /rest/ext/library/upload`
   (multipart). Stock Navidrome remains scan/stream SoT; session only writes
   bytes into the shared music volume.
2. **Privacy model:** Navidrome **multi-library**, not a path convention under
   one library:
   ```text
   {MUSIC_UPLOAD_ROOT}/public/              # shared / default library
   {MUSIC_UPLOAD_ROOT}/private/{username}/  # one ND library per user
   ```
3. **AuthZ:**
   - `scope=public` → authenticated user with `getUser.adminRole` (same gate as
     ADR-0151 radio CRUD).
   - `scope=private` → authenticated ND user; write only under
     `private/{username}/` for that user’s Subsonic username.
   - Party guest / member tokens never authorize upload.
4. **Ops-provisioned libraries:** Operator creates dirs + ND libraries + user
   ACLs. Session does **not** call ND Native API or store ND admin credentials.
   Missing private directory → `503` with code `privateLibraryNotProvisioned`.
5. **Indexing:** **Watcher-only.** Session returns `202 Accepted` and does not
   call `startScan` / poll `getScanStatus`.
6. **Feature flag:** `MUSIC_UPLOAD_ROOT` empty → upload returns `501` (off by
   default). Optional `UPLOAD_MAX_BYTES` (default 100 MiB).
7. **Android source:** ADR-0180 **On this device** rows only, after play/browse
   ships. Open-with stays play-only. Single-file v1. No capabilities preflight
   endpoint — clients use existing `adminRole` + POST as source of truth.
8. **Ignore** Subsonic `uploadRole`; session owns upload AuthZ.

### Rejected alternatives

| Alternative | Why rejected |
|-------------|--------------|
| Subdirectory under one shared library | Not private after ND scan |
| Capabilities GET | Duplicates `adminRole` / static limits; two enforcement points |
| Auto-provision via ND Native API | Requires ND admin secrets + non-Subsonic client + races |
| Session-triggered `startScan` | Admin-only; needs admin creds; watcher suffices |
| Folder pattern / batch / Open-with upload | YAGNI for v1 after design challenge |

## Consequences

- Operators must provision a private library per user who should upload
  privately; the app surfaces a clear error when that is missing.
- Public uploads are admin-only; non-admins never see the Public option.
- Tracks may take a short time to appear after upload (watcher/schedule).
- Compose must share the music volume **rw** with session; ND may stay `:ro`.
- ADR-0180’s former “no upload” non-goal is lifted for this deliberate path;
  device rows remain `local:` until ND indexes the file as a normal Subsonic
  track after sync.
- Implementation and UI details:
  [library-upload-spec.md](../../specs/library-upload-spec.md).

## Verification

When implementing (not this design round):

- Session tests: AuthZ matrix, path sanitize, size/MIME reject, missing destDir
  `503`, empty root `501`, atomic rename cleanup.
- Android: Public radio hidden without `adminRole`; private default; error
  copy for `privateLibraryNotProvisioned`.
- Ops checklist in WEB_JAM / sidecar docs remains accurate against compose.
