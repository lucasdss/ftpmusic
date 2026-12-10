# ADR-0190: Private upload and hard-link share

Date: 2026-12-09  
Status: Accepted  
Related: [ADR-0186](0186-library-upload-session-multilib.md),
[specs/library-upload-spec.md](../../specs/library-upload-spec.md),
[WEB_JAM_NAVIDROME_INTEGRATION.md](../WEB_JAM_NAVIDROME_INTEGRATION.md),
[NAVIDROME_SESSION_SIDECAR.md](../NAVIDROME_SESSION_SIDECAR.md)

## Background and Forces

ADR-0186 put library upload on `ftpmusic-session`: multipart write into a
shared music volume, Navidrome multi-library for privacy, watcher-only
indexing, and no Navidrome admin credentials. Its public scope let an admin
write straight into the standard library.

That public scope is the wrong default. A track should land in the uploading
user’s private library. Publishing it is a separate act: a hard link into a
folder of the standard library, so Navidrome indexes a second name for the
same inode and disk blocks are not copied.

A directory name does not make a tree private. Privacy is the Navidrome
library ACL. Admins see all libraries. The Android app still calls
`getArtists` and `getAlbumList2` with no `musicFolderId` and has no library
column, so private tracks mix into Artists and Albums until a later app
change. `getArtist` does not honor `musicFolderId` (navidrome issue 5539).

## Decision

This ADR supersedes **only** ADR-0186’s public-scope upload. Multi-library,
watcher-only indexing, and no Navidrome admin credentials still stand.

1. **Filesystem** under `MUSIC_UPLOAD_ROOT` (one filesystem; `link(2)` only;
   no copy fallback; `EXDEV` → `409` `crossDeviceLink`):

   ```text
   {MUSIC_UPLOAD_ROOT}/public/                      # standard library
   {MUSIC_UPLOAD_ROOT}/public/shared/{username}/    # hard links the user published
   {MUSIC_UPLOAD_ROOT}/private/{username}/          # ops-provisioned ND library
   {MUSIC_UPLOAD_ROOT}/.spool/                      # temp; not a library
   ```

   The session does not create a Navidrome library and does not mkdir
   `private/{username}/`. A missing private directory is HTTP `503`
   `privateLibraryNotProvisioned`. `public/shared/{username}/` is only a
   folder inside the existing standard library. The session may mkdir that
   share folder when `public/` already exists. A missing `public/` is HTTP
   `500`. `.spool` is temp workspace, not a library.

2. **AuthZ.** Subsonic `u` with `t`+`s` or `p`. A party `memberToken` alone
   is `401`. The username path segment must match `[A-Za-z0-9._-]+`, else
   `400`. There is no `scope` field and no admin public upload. The
   destination is always that user’s `private/{username}/`.

3. **HTTP** (empty `MUSIC_UPLOAD_ROOT` → `501` `{"error":"uploadDisabled"}`
   before the body is read):
   - `POST /rest/ext/library/upload` — multipart, one file part, no `scope`.
     `202` `{"filename","message":"queued for indexing"}`.
   - `POST /rest/ext/library/shares` — JSON `{"filename":"song.mp3"}`.
     `202` `{"filename","shared":true}`. The same inode already linked
     returns the existing public name.
   - `DELETE /rest/ext/library/shares/{filename}` — unlink only that name
     under `public/shared/{username}/`. Private bytes stay. `204`.
   - `GET /rest/ext/library/shares` — JSON array of basenames. No SQLite.

   Other codes: `400` `invalidFilename` / `unsupportedMediaType`, `413`
   `fileTooLarge`, `404` not found on share or unshare of a missing file,
   `422` `{"error":"pipelineFailed","step":"<name>"}`, `500` when `public/`
   is missing or on other I/O. `UPLOAD_MAX_BYTES` default `104857600`.

4. **Pipeline.** Process-wide `UPLOAD_PIPELINE`, default `validate,publish`.
   - `validate` (builtin) runs before every script: magic-byte sniff, reject
     non-audio. Do not trust `Content-Type`. Rejection is `400`
     `unsupportedMediaType`.
   - `script:<basename>` execs `UPLOAD_SCRIPTS_DIR/basename` directly, no
     shell. Basename `[A-Za-z0-9._-]+` only.
   - `publish` (builtin) is last: `link(2)` the current artifact into
     `private/{username}/`.

   Startup refuses to boot when the pipeline is invalid, `publish` is not
   last, `validate` is missing or after a script, a script file is missing
   or not executable, a script step is named without `UPLOAD_SCRIPTS_DIR`,
   or `UPLOAD_SCRIPT_TIMEOUT` is unparseable. Default timeout `2m`,
   overridable (`10m`, `30s`), per script step. `validate` and `publish`
   are not under that timer. There is no shorter hidden cap.

5. **Script contract.** `argv[1]` is the artifact path. Clean environment
   only: `PATH`, `FTPMUSIC_UPLOAD_USER`, `FTPMUSIC_UPLOAD_FILENAME`,
   `FTPMUSIC_UPLOAD_MIME` (sniffed type), `FTPMUSIC_UPLOAD_DIR`,
   `FTPMUSIC_PUBLIC_ROOT`. No Subsonic credentials. The script may replace
   the file, or print one line `artifact:<basename>` (must stay in the temp
   dir) or `source:<relative path under the public root>`. `source` hard-links
   an existing public file into the private library and discards the temp
   bytes. `source` must not contain `..` and must be a regular file (no
   symlink follow). The script does the search. This phase ships no scanner.
   Opus is an operator-mounted `script:to-opus`, not shipped here. Script
   failure removes the temp dir, leaves the private library unchanged, and
   returns `422` with that step name.

6. **Indexing.** Navidrome’s filesystem watcher indexes both names.
   Listeners of both libraries see two catalog rows for one inode. Disk
   blocks are not duplicated. The session does not call `startScan` and does
   not store Navidrome admin credentials.

7. **Android.** This slice does not change the app. Personal tracks mix into
   Artists and Albums. A library switcher is a later app change.

8. **Out of this decision:** approval queue, auto-provision, per-user quota,
   delete-private endpoint, copy fallback, SQLite share index, bundled Opus
   converter, honoring Subsonic `uploadRole`.

Handler detail: [library-upload-spec.md](../../specs/library-upload-spec.md).

### Rejected alternatives

| Alternative | Why rejected |
|-------------|--------------|
| Admin `scope=public` upload (ADR-0186 public scope) | Upload is private; publishing is an explicit hard link |
| Copy when `link(2)` returns `EXDEV` | Duplicates blocks and hides a split mount |
| Session mkdir of `private/{username}` or ND library create | Same auto-provision rejection as ADR-0186 |
| Session `startScan` or ND admin credentials | Watcher-only; no second admin client |
| Approval queue, quota, delete-private, share SQLite | Not this slice |
| Ship Opus conversion or a catalog scanner | Operator script; the script searches |
| Android library switcher in this slice | App has no library column; `getArtist` ignores `musicFolderId` |

## Consequences

- Operators still provision `private/{username}/`, the Navidrome library, and
  the user ACL. The app path for a missing private library stays `503`.
- Admins see every library in Navidrome. They do not gain a public upload API.
- A shared track is two catalog rows and one inode. Unshare removes only the
  public name.
- Until a later app change, private uploads show up in the existing Artists
  and Albums lists. `getArtist` cannot be filtered by `musicFolderId`
  (navidrome issue 5539).
- `public/`, `private/`, and `.spool` must sit on one filesystem. `.spool`
  must not be configured as a Navidrome library.
- An invalid pipeline refuses process start. Empty `MUSIC_UPLOAD_ROOT` still
  boots; requests return `501`.
- Compose and `.env.example` keep the feature commented out.

## Verification

When implementing:

- Boot refuses a bad pipeline, `publish` not last, `validate` missing or
  after a script, a missing or non-executable script, a script step without
  `UPLOAD_SCRIPTS_DIR`, and an unparseable timeout.
- `memberToken` alone is `401`. No `scope`. No admin write into `public/`.
- Empty root returns `501` `uploadDisabled` before the body is read.
- Missing `private/{username}/` is `503` and the directory is not created.
- `EXDEV` is `409` `crossDeviceLink` with no copy. Script failure is `422`,
  temp dir removed, private library unchanged.
- Share of an inode that is already linked returns the existing public name.
  Unshare unlinks only that public name.
- Script environment has no Subsonic credentials.
- Android clients are unchanged.
