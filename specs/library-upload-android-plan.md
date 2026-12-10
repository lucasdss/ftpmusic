# Android library upload — next steps

Session upload is shipped (`8d92f70`, [ADR-0190](../docs/adr/0190-private-upload-hardlink-share.md),
[library-upload-spec.md](library-upload-spec.md)). The phone still cannot
send a file. This plan is the app sequence. It does not add session routes.

Uno-reverse (2026-12-10) collapsed a later share slice and a persisted
`local:` → filename map. Share is the second action on the upload result,
while that result is still on screen.

## What is already true

- `POST /rest/ext/library/upload` accepts one multipart `file` part with
  Subsonic `u` plus `t`+`s` (or `p`). A party `memberToken` is not enough.
- Success is `202` `{"filename","message":"queued for indexing"}`. The file
  lands in `private/{username}/`. Navidrome’s watcher indexes it.
- `POST /rest/ext/library/shares` hard-links that basename into
  `public/shared/{username}/`. The same inode already linked returns the
  existing public name. `DELETE` and `GET` stay on the server for a later
  slice. This plan does not call them.
- Non-audio is `400` `unsupportedMediaType` with no `step`. A bad basename
  is `400` `invalidFilename`. A username outside `[A-Za-z0-9._-]+`, including
  `.` and `..`, is `400` `invalidUsername`. Oversize is `413`. A missing
  private directory is `503` `privateLibraryNotProvisioned`. The feature off
  is `501` `uploadDisabled` before the body is read. A script failure is
  `422` `pipelineFailed` with `step`. `409` `crossDeviceLink` and `500`
  (name already a different inode, missing `public/`, other I/O) are real.
- There is no preflight. The app learns that upload is off by calling it.
- `getArtists` and `getAlbumList2` take no `musicFolderId`. After indexing,
  the new album joins Albums and Artists. A share can show a second row.
  Album and artist JSON have no library id, so a row cannot be badged.

## Order

[ADR-0180](../docs/adr/0180-local-device-audio-and-read-media.md) is Accepted
and unimplemented. Its plan is
[local-device-audio-plan.md](local-device-audio-plan.md). Upload stays behind
that work. The upload source is an **On this device** row (`local:` +
content URI). Open-with stays play-only.

1. **On this device.** Follow the existing plan: permission, `LibraryTab.DEVICE`,
   MediaStore browse, `playLocal`. No upload code in that change.
2. **Upload, then share from the result.** One action on a device row.
   Stream that content URI. The `202` line shows the basename and offers
   Share. Leaving the screen drops the basename.

A library switcher waits until a catalog row can say which library it came
from. `getArtist` ignores `musicFolderId` (Navidrome issue 5539), so a
switcher would still mix an artist’s albums.

## Upload and share

**Hero.** The device track the person already chose. One overflow action
when a server login exists: Upload. The result replaces that action until
the person leaves the screen. Memory only.

**Call.** One OkHttp `POST` on `DynamicBaseUrl` with
`SubsonicAuthHelper.buildAuthParams`. Path `/rest/ext/library/upload`. One
`file` part. The body writes the `ContentResolver` stream. The file is never
a byte array. Write timeout covers `UPLOAD_MAX_BYTES` (default 100 MiB).
The party client’s 15s write timeout is the wrong client. No `scope` field.
No `memberToken`. `SubsonicApi` stays the Retrofit GET surface.

**State.** One `Call`. A second tap does nothing while it is active.
`onDispose` cancels it and does not retry. The device file stays on the
phone either way.

**Result line.**

- Upload `202`: show `filename`, and that Albums updates when the server
  finishes indexing. Second action on that line: Share, posting
  `{"filename":"<that basename>"}` to `/rest/ext/library/shares`.
- Share `202`: the line becomes the returned public name. A second Share
  tap is safe; the server returns the name already linked.
- Leaving the screen drops the basename. Coming back does not offer Share.
  Uploading the same name again is a new POST. If that private name is
  already another inode, the fallback sentence shows and the existing
  private file stays.

**Sentences.**

| Code | What the person sees |
|------|----------------------|
| 202 upload | Filename, queued for indexing |
| 202 share | The returned public name |
| 400 `unsupportedMediaType` | This file is not audio the server accepts |
| 400 `invalidFilename` | The name cannot be stored. The app does not rewrite it and retry |
| 413 | File is over the server limit |
| 422 `pipelineFailed` | Server pipeline failed. `step` stays out of the sentence |
| 501 | Upload is off on this server |
| 503 | This account has no private library yet |
| 401 | Sign-in failed |
| network | Could not reach the server. The private library is unchanged |
| 409, 500, anything else | The server did not store the file |

**Cut from this slice.** A persisted `local:` id → filename map, a stored
public alias, `GET /rest/ext/library/shares`, Unshare, a library switcher,
multi-file, folder upload, scan polling, Open-with upload, progress percent,
a personal-library tab, Room rows for the upload, a capabilities route.
Publish-after-leaving, publish-from-another-device, and unshare wait for a
later decision. The session still has no private-file list, so a phone-local
map would not cover those cases either: it dies with the install and with
the MediaStore id.

## Tests

JVM, no device.

- Multipart request has one `file` part, Subsonic query auth, and no
  `memberToken`.
- The body is the content-URI stream, not a byte array of the file.
- Mapped codes use the sentences above. `409` and `500` use the fallback
  sentence.
- A second tap while the `Call` is active starts no second call.
- The share body is the upload `202` filename. That filename is not written
  to disk.

## Platform skills when implementing

| Slice | Load | Skip |
|-------|------|------|
| On this device (ADR-0180) | Its own plan. Interface: less-is-more, android-compose-design, compose-ui. Platform: android-intent-security for Open-with. | This file |
| Upload and share | Interface: less-is-more, then android-compose-design, then compose-ui. | media3-cast, navigation-3, adaptive. No new route. |
| Tests | Existing unit harness. testing-setup only if that harness cannot host the client test. | Screenshot / E2E for this slice |

Edge-to-edge: the action lives on the library list. Do not add a second
status-bar inset.

## Kept on purpose

- ADR-0180 before any upload control. Open-with stays play-only.
- Merged Artists and Albums. A shared file can appear twice. The app does
  not label which copy is which.
- Subsonic query auth only. `501` before the body is how the app learns the
  feature is off.
- Stream the content URI. Cancel on leave and no automatic retry. `publish`
  does not replace a different inode already at that name.
- `422` `step` stays out of the sentence. The app does not create
  `private/{username}/` and does not copy on `409`.
- Upload stays off in production until an operator sets `MUSIC_UPLOAD_ROOT`,
  mounts the music volume read-write on ftpmusic-session, and provisions
  `private/{username}/` plus the Navidrome ACL.
