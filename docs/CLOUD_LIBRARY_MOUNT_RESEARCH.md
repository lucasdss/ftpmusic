# Private-library cloud ingest research

Research date: 2026-12-21. Records whether a user's Google Drive or OneDrive
folder can feed that user's private Navidrome library, and which job runner
and OAuth path would fit if cloud ingest is later built. Docs only. No
session, app, compose, or ADR change in this pass. Product path stays with
the user after this note.

Related: [ADR-0190](adr/0190-private-upload-hardlink-share.md),
[library-upload-spec.md](../specs/library-upload-spec.md).

## Verdict

A live mount of OneDrive or Google Drive as the private Navidrome library
is possible in a lab. It does not fit the current private-library contract.

The workable path is: the user connects a cloud folder, a durable job copies
audio onto local disk, and each file goes through the existing pipeline into
`private/{username}/`. Navidrome stays on local files. The watcher can index
them. Share stays a hard link on the same filesystem. The Android app keeps
streaming through Subsonic. The cost is time, disk, and new session work:
OAuth, encrypted token storage, a job runner, and a staging area.

"Mount" here means connect and pick a folder. A FUSE mount is unnecessary
once the job downloads the files. `rclone copy` talks to the Drive and
OneDrive APIs and does not need `/dev/fuse`. Prefer a native Go downloader
so token refresh stays in the session.

If cloud ingest proceeds, integrate goqite, copy into staging, and reuse
the pipeline. Keep River SQLite as the heavier alternative. Skip Asynq,
gue, Redis, Postgres, a FUSE mount supervisor, and a custom runner. Do not
`rclone sync` the private library to match the cloud.

## Why live mount still fails

[ADR-0190](adr/0190-private-upload-hardlink-share.md) keeps `public/`,
`private/`, and `.spool` on one filesystem and uses `link(2)` only. A cloud
mount is another filesystem. Share then fails with `EXDEV`, and the session
maps that to HTTP `409` `crossDeviceLink`
([store.go](../ftpmusic-session/internal/library/store.go) `mapLinkErr`).
Copy-on-`EXDEV` was rejected in ADR-0190 because it duplicates blocks and
hides a split mount.

Navidrome indexes a library with a filesystem watcher. The current
[watcher](https://github.com/navidrome/navidrome/blob/master/scanner/watcher.go)
starts that watcher when the storage type supports it.
`Scanner.WatcherWait` (default `"5s"`) only waits after a change is already
detected ([Navidrome configuration](https://www.navidrome.org/docs/usage/configuration/options/)).
Operators report that network mounts can be readable and still miss automatic
detection, and that a periodic `Scanner.Schedule` is the fallback
([discussion 6101](https://github.com/navidrome/navidrome/discussions/6101),
[discussion 5494](https://github.com/navidrome/navidrome/discussions/5494)).
Cloud-side edits do not raise local inotify events. rclone's maintainer
states that `rclone mount` does not support inotify
([rclone issue 8276](https://github.com/rclone/rclone/issues/8276)).

Share also needs a hard link from the private inode into
`public/shared/{username}/`. On an rclone FUSE mount, `ln` returns
`Function not implemented` ([rclone issue 4980](https://github.com/rclone/rclone/issues/4980)).

Docker has to see a host mount. A FUSE mount inside the session container
is invisible to Navidrome. The session image is Alpine 3.21 with
`ca-certificates` and `wget` only
([deploy/Dockerfile](../ftpmusic-session/deploy/Dockerfile)). It has no
rclone, no FUSE userspace, and no `/dev/fuse` privileges.

Scan and playback would read cloud bytes. `rclone mount` documents VFS
file caching for reliability, because cloud storage is not a local disk
([rclone mount](https://rclone.org/commands/rclone_mount/)). A full VFS
cache duplicates the library on disk anyway.

## Local sync path

1. The user signs in to Drive or OneDrive from `/library` and picks one
   music folder. The phone does not need a new playback source.
2. The session stores the encrypted refresh token and enqueues one import
   job. The job payload is username, provider, and connection id. Tokens
   stay out of the queue.
3. The worker copies new audio into a staging directory that is not a
   Navidrome library. `.spool` is the existing temp pattern
   ([ADR-0190](adr/0190-private-upload-hardlink-share.md)).
4. Each new or changed audio file goes through the current pipeline:
   magic-byte sniff, optional operator scripts, then `link(2)` into flat
   `private/{username}/`
   ([pipeline.go](../ftpmusic-session/internal/library/pipeline.go),
   [store.go](../ftpmusic-session/internal/library/store.go)).
5. Navidrome's watcher indexes the local private files.
6. Publish to the public library stays the current hard-link share.

Use a native Drive or Graph download, or
[`rclone copy`](https://rclone.org/commands/rclone_copy/), into staging.
`rclone copy` copies source files to the destination and skips identical
files. It does not delete destination files.
[`rclone sync`](https://rclone.org/commands/rclone_sync/) updates the
destination to match the source, including deleting files that are missing
from the source. Sync onto `private/{username}/` would remove tracks the
user uploaded by hand, and it would also skip sniff, scripts, and collision
renaming.

Staging keeps a half-downloaded or non-audio cloud file out of the library
until `validate` accepts it.

## Job runner

The session is a single Go gateway.
[go.mod](../ftpmusic-session/go.mod) has no queue library and no
`golang.org/x/oauth2`. Direct dependencies are `google/uuid`,
`prometheus/client_golang`, `golang.org/x/crypto`, `golang.org/x/sys`,
and `modernc.org/sqlite`. The process-level background loop started from
[cmd/gateway/main.go](../ftpmusic-session/cmd/gateway/main.go) is
`party.Service.RunGC`, a one-minute ticker. Party storage is SQLite WAL
with `busy_timeout` 5000 and `MaxOpenConns` 1
([kv/store.go](../ftpmusic-session/internal/kv/store.go)).

### Surveyed options

| Runner | Fit | Why |
| --- | --- | --- |
| [goqite](https://pkg.go.dev/maragu.dev/goqite) | Recommended | SQLite queue, bring-your-own `database/sql` driver, `jobs.Runner` with `Limit`, automatic timeout `Extend`, and graceful shutdown. No non-test dependencies. |
| [River SQLite](https://riverqueue.com/docs/sqlite) | Heavier alternative | Retries, unique jobs, and periodic jobs. SQLite driver is experimental. |
| [Asynq](https://github.com/hibiken/asynq) | Reject | Redis only. Extra service. |
| [gue](https://github.com/vgarvardt/gue) | Reject | PostgreSQL only. Extra service. |
| [robfig/cron](https://pkg.go.dev/github.com/robfig/cron/v3) and [gocron](https://pkg.go.dev/github.com/go-co-op/gocron/v2) | Reject as the runner | In-process schedulers. A restart loses in-flight imports. A ticker like `RunGC` may still enqueue work. |
| Custom runner | Reject | The request is to integrate an existing runner. |

goqite's newest GitHub tag is `v0.4.0`
([releases](https://github.com/maragudk/goqite/releases)). pkg.go.dev still
labels the `v0.4.0` page as not the latest module version, including the
unversioned package page ([goqite](https://pkg.go.dev/maragu.dev/goqite),
[v0.4.0](https://pkg.go.dev/maragu.dev/goqite@v0.4.0)). Confirm the pin
again at implementation time. The import path is `maragu.dev/goqite`.
v0.3.0 moved the module off `github.com/maragudk/goqite`.

River SQLite support was introduced in River 0.23.0. The Go driver
`riversqlite` is tested with `modernc.org/sqlite`. River's SQLite docs
still call the support experimental and say the schema may still change.
Those docs recommend WAL and `SetMaxOpenConns(1)`. Throughput is
irrelevant here: a handful of long copy jobs. River OSS periodic jobs
keep the schedule in memory on the cluster leader and can skip across
restart unless combined with unique jobs and `RunOnStart`
([periodic jobs](https://riverqueue.com/docs/periodic-jobs)). Durable
periodic jobs are a paid Pro feature. Unique jobs can keep at most one
matching job in the chosen states
([unique jobs](https://riverqueue.com/docs/unique-jobs)). Keep River if
built-in unique, periodic, and retry policy is later worth the heavier
schema and migrations.

Asynq's README says it is backed by Redis. gue's README says it is a Go
queue on top of PostgreSQL.

### Recommended goqite integration

If this product path is later built:

1. Add `maragu.dev/goqite` and `maragu.dev/goqite/jobs`.
2. Open a second SQLite file beside `KV_PATH`, for example `jobs.db`, with
   WAL, `busy_timeout`, and `MaxOpenConns` 1. Keep the queue off
   `session.db`, because the party store already serializes on one
   connection.
3. Apply the goqite SQLite schema. Create one queue named `cloud-import`.
4. Start `jobs.NewRunner` from `main` with `Limit: 1` for copy jobs, the
   same process context used for `RunGC`, and `Extend` long enough that a
   slow file cannot lose the lease. Default queue timeout is 5 seconds
   and default runner `Extend` is 5 seconds. Both are too short for a
   multi-hour import unless `Extend` is raised. The runner already
   extends while the job runs by sleeping `extend - extend/5`
   ([jobs/runner.go](https://raw.githubusercontent.com/maragudk/goqite/master/jobs/runner.go)).
5. Register one job, `cloud-import`. The handler loads the encrypted
   grant, lists the chosen folder, downloads each audio file into
   staging, and calls the existing pipeline. Already-published files are
   skipped so a redelivery is safe.
6. After a successful connect, and on a later ticker, enqueue with
   `jobs.Create`. Product code owns uniqueness: at most one queued or
   running import per username and provider. goqite has no unique or
   periodic jobs.
7. On shutdown, cancel the runner context and wait for the in-flight job.
   Today `main` waits 10 seconds for HTTP shutdown. A copy job needs its
   own wait, and the copy must be resumable because that wait can still
   expire.

goqite caveats to carry into any later implementation:

- `jobs.Create` gob-encodes the job name plus payload. Current signature
  is `(ctx, queue, name, goqite.Message)`
  ([jobs](https://pkg.go.dev/maragu.dev/goqite/jobs)).
- On job error the runner logs and returns without deleting, so the
  message is redelivered after timeout until `MaxReceive` (default 3).
  Poison messages then stop being receivable. There is no dead-letter
  queue.
- An undecodable message is logged and left, not deleted.
- The runner deletes the message only after the handler returns nil.
- A multi-hour import relies on `Extend` and an idempotent copy.
- `jobs.Runner.Start` waits for in-flight jobs after the context is
  cancelled. The handler context is derived from that runner context, so
  cancel still stops the copy.

## OAuth and token control

The session has no `golang.org/x/oauth2` dependency and no encryption key
today. `host_creds` stores JSON-marshaled Subsonic credentials as plaintext
`TEXT` in operator SQLite
([kv/store.go](../ftpmusic-session/internal/kv/store.go)). That pattern
fits short-lived party host credentials. Long-lived cloud refresh tokens
need a different store.

### Protocol

Use [golang.org/x/oauth2](https://pkg.go.dev/golang.org/x/oauth2)
authorization code with PKCE: `GenerateVerifier`, `S256ChallengeOption`,
`VerifierOption`. `GenerateVerifier` follows RFC 7636. Do not implement a
custom OAuth protocol. The session is a confidential web client. Google
requires `redirect_uri` to match the registered value exactly, including
scheme, case, and trailing slash
([Google web-server OAuth](https://developers.google.com/identity/protocols/oauth2/web-server)).
Microsoft requires the same exact match
([Microsoft auth-code flow](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-auth-code-flow)).
The redirect URI must also match `PUBLIC_BASE_URL`.

Google's current web-server docs use
`https://accounts.google.com/o/oauth2/v2/auth`.
[endpoints.Google](https://pkg.go.dev/golang.org/x/oauth2/endpoints) still
lists AuthURL `https://accounts.google.com/o/oauth2/auth` and TokenURL
`https://oauth2.googleapis.com/token`. Prefer the documented v2 auth URL,
or `endpoints.Google`, and record both.

OneDrive uses `endpoints.AzureAD("common")` so personal and work accounts
both work. `endpoints.Microsoft` still lists the legacy live.com URLs
`https://login.live.com/oauth20_authorize.srf` and
`https://login.live.com/oauth20_token.srf`. `AzureAD("")` defaults the
tenant to `common`. Auth and token URLs are
`https://login.microsoftonline.com/{tenant}/oauth2/v2.0/authorize` and
`.../token`.

Register the Microsoft callback as a confidential web redirect. SPA
redirect refresh tokens last 24 hours. Confidential-client refresh tokens
last 90 days, and Microsoft says to replace the stored refresh token when
a new one is returned
([Microsoft refresh tokens](https://learn.microsoft.com/en-us/entra/identity-platform/refresh-tokens)).
rclone OneDrive docs: unused refresh expires after 90 days
([rclone OneDrive](https://rclone.org/onedrive/)). Microsoft confidential
web apps send `client_secret` on token exchange. PKCE is recommended for
all app types and required for SPAs.

### Scopes and operator credentials

Google Drive:

- Request `access_type=offline`. Use `prompt=consent` when a refresh token
  must be issued again.
- Scope `https://www.googleapis.com/auth/drive.readonly`. Google lists
  `drive.readonly` and `drive` as restricted. `drive.file` grants per-file
  access for files the app created or that the user opened or shared with
  the app through a picker
  ([Drive API scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth)).
  rclone's Drive docs say `drive.file` cannot see files uploaded through
  the Drive web interface
  ([rclone Drive](https://rclone.org/drive/)). `drive.file` is not enough
  for an existing music folder.
- Restricted scopes that store or transmit data need a security assessment
  for public apps. Backup-and-sync can qualify for restricted Drive
  scopes.
- A Google Cloud project with an External consent screen in Testing is
  issued a refresh token that expires in 7 days, unless the only scopes
  are a subset of name, email, and profile
  ([Google OAuth refresh-token expiration](https://developers.google.com/identity/protocols/oauth2)).
- A production unused refresh token expires after 6 months. There is a
  limit of 100 refresh tokens per Google account per client id. Creating
  a new one past that limit invalidates the oldest.
- The operator must use their own client id. rclone issue
  [9580](https://github.com/rclone/rclone/issues/9580) says the shared
  Drive client id will be heavily rate-limited from 1 April 2027. Some
  rclone Drive help text still says the shared client id stops working
  during 2026.
- Google revoke in official samples: `POST https://oauth2.googleapis.com/revoke`.

Microsoft:

- Confidential client plus PKCE.
- Scopes `offline_access` and `Files.Read`. Graph delegated `Files.Read`
  is "Read the signed-in user's files", AdminConsentRequired No, and is
  available for personal Microsoft accounts. On personal accounts it also
  includes files shared with the user
  ([Graph permissions](https://learn.microsoft.com/en-us/graph/permissions-reference)).
  OneDrive docs say delegated `Files.Read` is valid on both personal and
  work or school accounts
  ([OneDrive permissions](https://learn.microsoft.com/en-us/onedrive/developer/rest-api/concepts/permissions_reference?view=odsp-graph-online)).
  A work tenant's consent policy can still require admin approval.
- rclone's default OneDrive scope set is
  `Files.Read Files.ReadWrite Files.Read.All Files.ReadWrite.All Sites.Read.All offline_access`.
  That write set is wider than a read-only import needs.

Client secrets stay in operator env. They do not go in the database. Add a
separate `CLOUD_TOKEN_KEY` (or similar) for AES-GCM. `golang.org/x/crypto`
is already a direct dependency. AES-GCM itself is in the Go standard
library (`crypto/aes`, `crypto/cipher`).

### Session auth and cookie path

Library routes already live under `/rest/ext/library` in
[httpserver/server.go](../ftpmusic-session/internal/httpserver/server.go).
`libraryUser` accepts the `libraryToken` cookie or Subsonic. The cookie
Path is `/rest/ext/library`, HttpOnly, SameSite=Lax
([library_pair.go](../ftpmusic-session/internal/httpserver/library_pair.go)).
A browser sends a cookie only when the request path matches Path, and
subpaths match
([MDN Set-Cookie](https://developer.mozilla.org/en-US/docs/Web/HTTP/Headers/Set-Cookie)).
SameSite=Lax sends the cookie on a top-level GET navigation from another
site.

Map later routes under that same prefix so the cookie is sent:

- `GET /rest/ext/library/cloud/{provider}/start` requires existing library
  auth. A party `memberToken` must not authorize cloud connect. ADR-0190
  already rejects a party `memberToken` alone for library upload. Cookie
  mutations already use `requireOriginUnlessSubsonic`
  ([cors.go](../ftpmusic-session/internal/httpserver/cors.go)). The start
  redirect is a top-level navigation from `/library`.
- `GET /rest/ext/library/cloud/{provider}/callback` is a top-level GET
  from the provider. SameSite=Lax sends the cookie when Path matches.
  Bind the callback to the username stored with the server-side `state`,
  not to a client-supplied username.
- `GET /rest/ext/library/cloud/{provider}/folders` lists folders with the
  access token. The browser never sees provider tokens.
- `POST /rest/ext/library/cloud/{provider}/disconnect` revokes when the
  provider supports it, deletes the stored grant, and cancels pending
  jobs.

`state` and the PKCE verifier are stored server-side, single-use, short
TTL, and bound to the Subsonic username. After callback, redirect to
`/library` with no tokens in the URL.

### Token lifetime inside the worker

- Tokens stay server-side, encrypted at rest, and bound to the Subsonic
  username. `/library` and the Android app never receive them.
- The worker decrypts the grant, uses `oauth2.Config.TokenSource` to
  refresh, and writes back a rotated Microsoft refresh token when one is
  returned.
- `invalid_grant` marks the connection `reconnect_required` and stops the
  job.
- Job payload must not contain tokens.
- If rclone is used later, it must not own a separate token file that can
  diverge from the session grant. The Alpine image currently has no
  rclone.

## What already fits

- Private library root stays a local directory that operators provision.
  Missing `private/{username}/` stays `503` `privateLibraryNotProvisioned`.
- Publish already flattens to a basename and renames collisions
  (`cleanBasename`, `linkInto` in
  [store.go](../ftpmusic-session/internal/library/store.go)). Navidrome
  builds Artist and Album from tags, so nested cloud folders are not
  required for cataloguing.
- Share, unshare, and hard links still work after the file is a local
  private inode.
- Watcher-only indexing can stay, because the published files are local
  writes. The session still does not call `startScan` and does not store
  Navidrome admin credentials.
- App playback stays Subsonic. Private tracks still mix into Artists and
  Albums until a later `musicFolderId` change. That caveat already exists
  in ADR-0190. `getArtist` ignores `musicFolderId`
  (navidrome issue 5539).

## Pipeline limits a whole-folder import will hit

- Default `UPLOAD_MAX_BYTES` is 100 MiB (`104857600`). A large FLAC fails
  with `413 fileTooLarge`. `writeSpool` uses the same default when
  `MaxBytes` is unset.
- `validate` accepts ID3, FLAC, Ogg, WAV, MP4/M4A (`ftyp`), AAC ADTS, and
  MPEG frame sync
  ([pipeline.go](../ftpmusic-session/internal/library/pipeline.go) `sniff`).
  Other cloud files are skipped or rejected. The `/library` browser
  filter also accepts opus, wma, and aiff by extension
  ([client.ts](../ftpmusic-session/web/library/src/client.ts)). Opus still
  has to pass `sniff`.
- Default pipeline is `validate,publish`. An operator `script:to-opus`
  runs per file with a default 2 minute timeout, so a large library
  import is slow. `validate` and `publish` are not under that timer.
- `cleanBasename` rejects `/`, `\`, `..`, NUL, and leading-dot names.
  Spaces and most Unicode are allowed. A cloud name the jail rejects
  cannot publish until it is rewritten.
- Current `/library` multi-file upload is capped at 200 files in the
  browser (`UPLOAD_QUEUE_CAP`). A cloud folder can be much larger, so
  the job cannot reuse that queue.

## Product choices this note leaves open

- Incremental copy of new files, versus also updating files that changed
  in the cloud.
- Whether deleting a cloud file later removes the private copy. Default
  should keep the private file unless the user asks otherwise. There is
  no delete-private API today.
- Whether a cloud folder import may coexist with manual uploads in the
  same private directory. Staging plus pipeline makes that possible. A
  raw sync does not.
- Disk quota. The server stores a full local copy of the imported
  library.
- First import time. Drive and OneDrive throttle listings and downloads.
  rclone Drive docs say Drive rate limiting keeps rclone near 2 files
  per second for small-file transfers, while individual large files can
  move much faster. rclone also notes a default Google quota of 10
  transactions per second per client id.
- Flatten versus preserve cloud paths. Current publish flattens. Path
  preserve is still an unsettled upload follow-up.

## Compared with upload and with live mount

Manual upload is already shipped on `/library` and needs no cloud
credentials. Cloud connect is easier for a large existing folder, and
slower on the first run.

Live mount avoids a second copy only until scan, playback, or cache reads
the bytes. Local sync pays that copy once, then uses the library path
that already exists.

## Sources

### Local contract

- [ADR-0190](adr/0190-private-upload-hardlink-share.md)
- [ftpmusic-session/internal/library/store.go](../ftpmusic-session/internal/library/store.go)
- [ftpmusic-session/internal/library/pipeline.go](../ftpmusic-session/internal/library/pipeline.go)
- [ftpmusic-session/internal/httpserver/server.go](../ftpmusic-session/internal/httpserver/server.go)
- [ftpmusic-session/internal/httpserver/library_pair.go](../ftpmusic-session/internal/httpserver/library_pair.go)
- [ftpmusic-session/internal/httpserver/cors.go](../ftpmusic-session/internal/httpserver/cors.go)
- [ftpmusic-session/internal/kv/store.go](../ftpmusic-session/internal/kv/store.go)
- [ftpmusic-session/internal/config/config.go](../ftpmusic-session/internal/config/config.go)
- [ftpmusic-session/cmd/gateway/main.go](../ftpmusic-session/cmd/gateway/main.go)
- [ftpmusic-session/go.mod](../ftpmusic-session/go.mod)
- [ftpmusic-session/deploy/Dockerfile](../ftpmusic-session/deploy/Dockerfile)
- [ftpmusic-session/web/library/src/client.ts](../ftpmusic-session/web/library/src/client.ts)

### rclone, Navidrome, FUSE

- [rclone copy](https://rclone.org/commands/rclone_copy/)
- [rclone sync](https://rclone.org/commands/rclone_sync/)
- [rclone mount](https://rclone.org/commands/rclone_mount/)
- [rclone Google Drive](https://rclone.org/drive/)
- [rclone OneDrive](https://rclone.org/onedrive/)
- [rclone issue 8276, mount and inotify](https://github.com/rclone/rclone/issues/8276)
- [rclone issue 4980, mount hard links](https://github.com/rclone/rclone/issues/4980)
- [rclone issue 9580, shared Drive client id](https://github.com/rclone/rclone/issues/9580)
- [Navidrome configuration options](https://www.navidrome.org/docs/usage/configuration/options/)
- [Navidrome scanner/watcher.go](https://github.com/navidrome/navidrome/blob/master/scanner/watcher.go)
- [Navidrome discussion 5494](https://github.com/navidrome/navidrome/discussions/5494)
- [Navidrome discussion 6101](https://github.com/navidrome/navidrome/discussions/6101)

### Job runners

- [goqite](https://pkg.go.dev/maragu.dev/goqite)
- [goqite v0.4.0](https://pkg.go.dev/maragu.dev/goqite@v0.4.0)
- [goqite jobs](https://pkg.go.dev/maragu.dev/goqite/jobs)
- [goqite jobs/runner.go](https://raw.githubusercontent.com/maragudk/goqite/master/jobs/runner.go)
- [goqite releases](https://github.com/maragudk/goqite/releases)
- [River SQLite](https://riverqueue.com/docs/sqlite)
- [River unique jobs](https://riverqueue.com/docs/unique-jobs)
- [River periodic jobs](https://riverqueue.com/docs/periodic-jobs)
- [Asynq README](https://github.com/hibiken/asynq)
- [gue README](https://github.com/vgarvardt/gue)
- [robfig/cron v3](https://pkg.go.dev/github.com/robfig/cron/v3)
- [gocron v2](https://pkg.go.dev/github.com/go-co-op/gocron/v2)

### OAuth, Drive, Graph

- [golang.org/x/oauth2](https://pkg.go.dev/golang.org/x/oauth2)
- [golang.org/x/oauth2/endpoints](https://pkg.go.dev/golang.org/x/oauth2/endpoints)
- [Google web-server OAuth](https://developers.google.com/identity/protocols/oauth2/web-server)
- [Google OAuth refresh-token expiration](https://developers.google.com/identity/protocols/oauth2)
- [Google Drive API scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth)
- [Microsoft authorization code flow](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-auth-code-flow)
- [Microsoft refresh tokens](https://learn.microsoft.com/en-us/entra/identity-platform/refresh-tokens)
- [Microsoft Graph permissions reference](https://learn.microsoft.com/en-us/graph/permissions-reference)
- [OneDrive API permission scopes](https://learn.microsoft.com/en-us/onedrive/developer/rest-api/concepts/permissions_reference?view=odsp-graph-online)
- [MDN Set-Cookie Path and SameSite](https://developer.mozilla.org/en-US/docs/Web/HTTP/Headers/Set-Cookie)
