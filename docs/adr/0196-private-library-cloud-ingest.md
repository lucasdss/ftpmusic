# ADR-0196: Private-library cloud ingest

Date: 2026-12-21  
Status: Accepted  
Related: [ADR-0190](0190-private-upload-hardlink-share.md),
[ADR-0193](0193-library-upload-pairing.md),
[specs/cloud-library-ingest-spec.md](../../specs/cloud-library-ingest-spec.md),
[docs/CLOUD_LIBRARY_MOUNT_RESEARCH.md](../CLOUD_LIBRARY_MOUNT_RESEARCH.md)

## Background and Forces

ADR-0190 stores private tracks as local files under `private/{username}/` and
shares them with `link(2)` on one filesystem. A live Google Drive or OneDrive
mount cannot hard-link, is invisible to the Navidrome watcher, and would make
share fail with `409 crossDeviceLink`.

Users still want to point at a cloud music folder instead of uploading each
file. The Android app stays a Subsonic client. Tokens must not reach the
browser or the app.

## Decision

1. Live FUSE or rclone mounts are rejected.
2. The paired `/library` user connects Google Drive or OneDrive with
   authorization-code OAuth and PKCE. Refresh tokens stay on the server,
   AES-GCM sealed with `CLOUD_TOKEN_KEY`, bound to the Subsonic username.
3. One process worker copies new or changed audio through `library.Upload`
   into the existing pipeline. `.spool` remains the only temp tree.
   `cloud.db` sits beside `KV_PATH` so import writes do not stall party
   `session.db`.
4. Publish, share, and watcher indexing stay the ADR-0190 path. Cloud delete
   keeps the private copy. Manual uploads coexist.
5. Cloud ingest is off unless `MUSIC_UPLOAD_ROOT`, `CLOUD_TOKEN_KEY`, and at
   least one confidential client pair are set. Disabled routes return
   `501` `cloudDisabled`. `GET /rest/ext/library/cloud` returns the
   configured providers and this user's connections. Tokens stay sealed.
6. A provider HTTP `401` refreshes once. A repeated `401` or token
   `invalid_grant` sets `reconnectRequired` and bumps the generation.
   Per-file `403`, `429`, `5xx`, missing files, and broken streams do not
   stop later files. Status writes match the generation so an older pass
   cannot overwrite a newer pick or a reconnect.

Rejected: goqite or another queue process, a second staging tree, rclone sync
onto `private/{username}/`, and a health capability token.

## Consequences

Operators must register exact redirect URIs and keep client secrets in env.
The deploy and security runbook is
[WEB_JAM §3.7](../WEB_JAM_NAVIDROME_INTEGRATION.md#37-private-library-cloud-ingest-adr-0196).
A crash between publish and ledger write may collision-rename a second copy.
There is no per-user quota beyond `UPLOAD_MAX_BYTES`. Private tracks still mix
into Artists and Albums until a later app change.

## Verification

Go tests cover grant encryption, single-use OAuth state, the eight-start
cap, cross-site start rejection, callback username bind, party token rejection, disabled cloud, opaque folder ids, import skip
and publish, pagination, oversize and unsafe names, `invalid_grant`, provider
HTTP 403 remaining `importing`, later files continuing after a per-file
provider failure, one refresh after HTTP `401`, folder replace, generation
restart, reconnect during import, disconnect during an in-flight upload,
and ledger idempotency. Library vitest covers cloud helpers and error mapping.
