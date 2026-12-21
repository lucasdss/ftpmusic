# Spec: Private-library cloud ingest

See [ADR-0190](../docs/adr/0190-private-upload-hardlink-share.md),
[ADR-0193](../docs/adr/0193-library-upload-pairing.md),
[library-upload-spec.md](library-upload-spec.md),
[library-upload-web-spec.md](library-upload-web-spec.md),
[docs/CLOUD_LIBRARY_MOUNT_RESEARCH.md](../docs/CLOUD_LIBRARY_MOUNT_RESEARCH.md).

**Status:** implemented. Live FUSE mount stays rejected. The user connects
one Drive or OneDrive folder; one worker copies audio through the existing
pipeline into `private/{username}/`.

## Problem

Manual `/library` upload does not scale to a cloud music folder. A live
mount cannot hard-link, is invisible to the Navidrome watcher, and would
make share fail with `409 crossDeviceLink`.

## Goals

1. A paired `/library` user connects Google Drive or OneDrive and picks one
   folder.
2. The session stores an encrypted refresh token bound to that Subsonic
   username. The browser and the Android app never receive provider tokens.
3. One worker streams new or changed audio into `library.Upload`.
4. Publish, share, and watcher indexing stay the ADR-0190 path.
5. Disconnect revokes when the provider supports it, deletes the grant,
   and stops further publishes.

## Non-goals

- FUSE, rclone, Redis, Postgres, River, goqite, or a second staging tree.
- Android playback changes.
- Path preserve under `private/{username}/`.
- Deleting a private file when the cloud file disappears.
- A per-user disk quota beyond `UPLOAD_MAX_BYTES`.
- Auto-provision of `private/{username}/` or a Navidrome library.
- Party `memberToken` as cloud auth.
- Shipping operator OAuth client secrets in the image.
- A health capability token. `/library` feature-detects with `GET .../cloud`.
- Google shared drives.

## Settled choices

| Choice | Decision |
| --- | --- |
| New vs changed cloud files | Import when the provider id is new, or when the content fingerprint changed. |
| Cloud delete | Keep the private copy. |
| Manual uploads | Coexist. Import never deletes `private/{username}/`. |
| Quota | Per-file `UPLOAD_MAX_BYTES` only. |
| Paths | Flatten through the existing publish jail. |
| Downloader | Native Drive and Graph HTTP. Token refresh stays in the session. |
| Runner | One process worker, connection row, ingest ledger, boot resume, 15 minute ticker. |
| Providers | Google Drive and OneDrive only. |
| Connections | At most one folder per username and provider. |
| Cloud rename, same bytes | Ledger hit keeps the old private basename. |

## Enablement

Cloud ingest is off unless all of these are set:

- `MUSIC_UPLOAD_ROOT`
- `CLOUD_TOKEN_KEY` (32-byte key, hex or standard base64)
- At least one confidential client: `GOOGLE_DRIVE_CLIENT_ID` +
  `GOOGLE_DRIVE_CLIENT_SECRET`, and/or `ONEDRIVE_CLIENT_ID` +
  `ONEDRIVE_CLIENT_SECRET`

A partial client fails startup. A configured client with a missing or
short `CLOUD_TOKEN_KEY` fails startup. `library.upload` stays tied to
`MUSIC_UPLOAD_ROOT`. Cloud routes return `501` `cloudDisabled` when off.
They do not reuse `uploadDisabled`.

Redirect URIs are exactly:

```text
{PUBLIC_BASE_URL}/rest/ext/library/cloud/google/callback
{PUBLIC_BASE_URL}/rest/ext/library/cloud/onedrive/callback
```

## Architecture

```text
/library  --OAuth+PKCE-->  cloud.db grant store (AES-GCM)
                              |
                              v
                    one worker reads folder_id + ledger
                              |
                              v
                    library.Upload stream  (.spool, validate, publish)
                              |
                              v
                    private/{username}/   Navidrome watcher
```

`cloud.db` sits beside `KV_PATH` so import writes do not stall party
`session.db`. `.spool` is the only temp tree.

## AuthZ

Every cloud route uses `libraryUser`. A party `memberToken` alone is
`401`. POST folder and disconnect use `requireOriginUnlessSubsonic`.
Start and callback are top-level GET navigations. Start rejects
`Sec-Fetch-Site: cross-site` and a present Origin that is not allowlisted.
Callback cannot use that check, because the provider redirect is cross-site;
the username bind on `state` is the callback control.

Deploy and the operator security runbook are in
[WEB_JAM §3.7](../docs/WEB_JAM_NAVIDROME_INTEGRATION.md#37-private-library-cloud-ingest-adr-0196).

The callback requires the library cookie or Subsonic auth, and the
authenticated username must match `state`. `state` is persisted, single-use,
10 minute TTL, bound to username and provider. The PKCE verifier stays
server-side. If the cookie expired during consent, the callback is `401`
and `state` is still consumed. The redirect to `/library` carries no tokens.

## HTTP

| Route | Result |
| --- | --- |
| `GET /rest/ext/library/cloud` | JSON `{"providers":["google"|"onedrive",...],"connections":[...]}`. `providers` lists configured clients only. Never tokens. |
| `GET /rest/ext/library/cloud/{provider}/start` | `302` to the provider authorize URL. |
| `GET /rest/ext/library/cloud/{provider}/callback` | Exchange code, store grant, `302` `/library`. |
| `GET /rest/ext/library/cloud/{provider}/folders?parent=` | Folder children. `parent` omitted means the provider root. |
| `POST /rest/ext/library/cloud/{provider}/folder` | JSON `{"id","name"}`. Store folder, set `importing`. `202`. |
| `POST /rest/ext/library/cloud/{provider}/disconnect` | Revoke, delete grant and ledger. `204`. |

Unknown provider: `404`. Unconfigured provider: `501` `cloudDisabled`.
Missing `private/{username}/`: `503` before start or folder pick.
Folder pick without a grant: `409` `cloudNotConnected`.
`parent` and folder `id` are opaque provider ids. URLs, paths, and `..`
are `400` `invalidCloudFolder`. Download URLs are built by the server
from the file id. Redirects may follow only allowlisted provider hosts.

Each `connections` item has `provider`, `status`, `folderId`, `folderName`,
`imported`, `skipped`, `failed`, `lastError`, `updatedAt`. Status is
`connected`, `importing`, or `reconnectRequired`.

## OAuth

Authorization code with PKCE via `golang.org/x/oauth2`.

- Google authorize URL: `https://accounts.google.com/o/oauth2/v2/auth`.
  Token URL: `https://oauth2.googleapis.com/token`. Scope
  `https://www.googleapis.com/auth/drive.readonly`. `access_type=offline`.
  First connect and reconnect send `prompt=consent`.
- OneDrive: `endpoints.AzureAD("common")`. Scopes `offline_access` and
  `Files.Read`. Confidential client sends `client_secret` on exchange.

Tokens are AES-GCM sealed with `CLOUD_TOKEN_KEY`. The worker loads the
grant, refreshes, and writes back a rotated refresh token before the next
provider call. A token write matches the connection generation, so a
reconnect cannot be overwritten by an in-flight refresh. Provider HTTP
`401` refreshes once and retries. A second `401` is `reconnectRequired`.

## Fingerprint

- Google: `md5Checksum` if present, else `sha256Checksum`, else
  `size` + `modifiedTime`.
- OneDrive: `sha256Hash` if present, else `quickXorHash`, else `cTag`.
- Never fingerprint on basename alone.

## Import

1. Folder pick stores the folder, bumps a generation, sets `importing`,
   and wakes the worker. A second pick replaces the folder. Reconnect
   also bumps the generation. Status writes match that generation, so an
   older pass cannot mark a newer pick `connected` or overwrite
   `reconnectRequired`. The worker re-reads the row between files and
   restarts when the generation changed, including after an empty walk.
2. The worker lists the folder recursively and follows pagination
   (`nextPageToken` / `@odata.nextLink`).
3. Google Docs, shortcuts, packages, and other non-file items are
   `skipped` without download. Sniff still decides audio.
4. Ledger hit on provider id + fingerprint is `skipped`.
5. The download streams into `library.Upload` with a `MaxBytes+1` cap.
   Unsafe basename, oversize, sniff rejection, a missing remote file, or
   pipeline rejection is `failed`. The folder continues.
6. Ledger write happens after a successful publish. A crash between
   publish and ledger may collision-rename a second copy on the next pass.
7. `invalid_grant` sets `reconnectRequired` and stops that connection.
   Token-endpoint `invalid_grant` and a provider HTTP `401` that remains
   after one forced refresh count. Provider HTTP `403` does not.
8. `503`, `409`, or disk full stops that connection and sets `lastError`.
9. Provider `403`, `429`, or `5xx`, and a broken download stream, leave
   `importing` and retry on the next pass. The worker continues with later
   files in the same pass. It waits briefly before the next file after a
   `429`.
10. Disconnect deletes the grant. The in-flight `Upload` may finish. Later
    files are not published.
11. The 15 minute ticker repeats connections that have a folder and are
    not `reconnectRequired`.
12. Shutdown cancels the worker. The ledger makes the next boot resume.

## Edge cases

| Case | Behavior |
| --- | --- |
| Upload disabled or cloud env missing | `501` `cloudDisabled`. Manual upload still works when the music root is set. |
| Missing private dir | `503`. |
| Party `memberToken` only | `401`. |
| Cookie mutation without Origin | `403`. |
| Cross-site start navigation | `403` `forbidden`. No new OAuth state. |
| Callback username mismatch or expired cookie | `401`. State consumed. No grant. |
| Replayed or expired `state` | `400` `invalidOAuthState`. |
| Ninth outstanding OAuth start | `429` `rateLimited`. Expired states are swept first. |
| Provider `error=access_denied` | `302` `/library`. No grant. |
| Missing refresh token | `302` `/library`. No grant. |
| Folder id not a folder | `400` `invalidCloudFolder`. |
| Nested folders | Recurse. Publish flattens. |
| Empty folder | Pass succeeds. Counts stay zero. |
| Unsafe cloud name | `failed`. Never rewrite into the jail. |
| Duplicate basename | Existing collision rename. |
| Same file again | Ledger skip. |
| Cloud file changed | New publish. Old private file stays. |
| Cloud file deleted | Private file stays. |
| Disconnect during import | Grant gone. In-flight file may finish. |
| Process restart mid-import | Ledger skips finished files. |
| Two folder picks | Second pick replaces the folder. Worker uses the new id. |
| Provider HTTP `401` once | Refresh and retry that call. |
| Provider HTTP `401` after refresh | `reconnectRequired`. |
| Unconfigured provider | Hidden on `/library`. Start returns `501`. |

## UI

Upload stays the hero. Cloud connect is a secondary block, shown only
when `GET .../cloud` is not `501`.

- Connect links are top-level navigations to `start`, and only configured
  providers are shown.
- After connect, the page lists folders, opens a child, and imports the
  current folder.
- One status line shows counts, reconnect required, or `lastError`.
- While `importing`, the page polls `GET .../cloud`.
- Disconnect is a quiet named action.
- Visible copy never shows tokens, secrets, or raw folder ids.

## Tests

Go tests cover grant encryption, persisted single-use state, the eight-start
cap, cross-site start rejection, callback username bind, party token rejection, disabled cloud, opaque folder ids,
import skip and publish through a fake provider, pagination, oversize and
unsafe names, `invalid_grant`, provider HTTP 403 remaining `importing`,
later files continuing after `403`, `429`, `404`, or a broken stream,
one forced refresh after provider HTTP `401`, folder replace, generation
restart, reconnect during import, disconnect during an in-flight upload,
fingerprint republish, rename with the same bytes, duplicate basenames,
sniff rejection, empty folders, and ledger idempotency on a second pass.
Library vitest covers cloud helpers and error mapping. Existing upload
tests stay green.
