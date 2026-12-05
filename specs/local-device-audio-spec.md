# Spec: On-device audio library + Open with

See [ADR-0180](../docs/adr/0180-local-device-audio-and-read-media.md) and
[local-device-audio-plan.md](local-device-audio-plan.md).

## Problem

FTP Music can decode almost any audio format for Subsonic streams, but:

1. It does **not** appear when opening an audio file from WhatsApp, Files, or
   Downloads (“Open with”).
2. There is **no** browse of audio already on the device (MediaStore).

Today playback is HTTP Subsonic (plus radio HTTP). ExoPlayer’s upstream is
HTTP-only; the Play restricted-permission guard forbids `READ_MEDIA_AUDIO`.

## Goals

1. Register as an audio viewer/player so the system chooser lists **FTP Music**.
2. Play one-shot `content://` / `file://` URIs from Open-with / share.
3. Browse and play **On this device** audio via MediaStore after runtime grant.
4. When interrupting an existing queue: **play now**, then **resume** the prior
   Dual CONTEXT / remaining PRIORITY (not replace the whole Continue Playing
   body).
5. Stay compliant: **no** `MANAGE_EXTERNAL_STORAGE`; still forbid non-audio
   `READ_MEDIA_*`.

## Non-goals

- All Files Access / arbitrary filesystem scan beyond MediaStore audio.
- Merging device files into Room as Subsonic entities (device rows stay `local:`).
- Android Auto “On this device” browse or Cast of local files.
- Party/Jam guest local audio.
- Renaming existing offline “Local*” types (`LocalOnlyPolicy`, etc.).
- Open-with → upload (Open-with is play-only; upload is a separate action).

## Related: upload to server

Uploading **On this device** audio into Navidrome via `ftpmusic-session` is
specified in [ADR-0186](../docs/adr/0186-library-upload-session-multilib.md) and
[library-upload-spec.md](library-upload-spec.md). That work **requires** this
spec’s DEVICE tab, `local:` identity, and MediaStore permission path first.

## Actors / surfaces

| Actor | Entry |
|-------|--------|
| WhatsApp / Files / Downloads | `ACTION_VIEW` / `ACTION_SEND` audio → `MainActivity` |
| Library tab | `library?tab=device` → **On this device** |
| Cast session | Refuse local play with toast |
| Android Auto | No device browse node; reject `local:` playables |
| Party host | Native replace blocked like `playStream` |

## Identity contract

- `mediaId = local:{stableKey}`
  - Prefer MediaStore `_ID` as `stableKey`.
  - Else stable hash of the URI string.
- `mediaMetadata.extras["type"] = "local"`.
- Stream/uri string is the `content://` or `file://` URI with **no** Subsonic
  `?id=` query (so `alignStreamUrlToTrackId` is a no-op).
- Helper: `LocalAudioIds.isLocalMediaId` / `isLocalUri` (mirror radio helpers).

Naming: UI **“On this device”**; ids prefix `local:`. Do not overload repo
“local” offline/cache language.

## Permissions

| API | Permission | When |
|-----|------------|------|
| 33+ | `READ_MEDIA_AUDIO` | Before MediaStore browse |
| ≤32 | `READ_EXTERNAL_STORAGE` (`maxSdkVersion=32` in manifest) | Same |

- Open-with often carries a **temporary** URI grant; play immediately without
  requiring MediaStore permission for that one-shot when the grant is enough.
- Persistable URI permission: attempt `takePersistableUriPermission` when flags
  allow; ignore failure.
- Denied browse: explanation + deep link to app Settings (mirror Bluetooth /
  notification permission UX).

Play policy: remove `READ_MEDIA_AUDIO` and `READ_EXTERNAL_STORAGE` from
`PlayRestrictedPermissions.FORBIDDEN`; keep All Files Access and image/video
media reads forbidden. Update
[PLAY_POLICY_2026_10_29_COMPLIANCE.md](../docs/PLAY_POLICY_2026_10_29_COMPLIANCE.md).

## MIME / intent filters

`MainActivity` (exported, `singleTop`) must declare, in addition to LAUNCHER:

- `ACTION_VIEW` + `DEFAULT` (+ `BROWSABLE` if useful) + `audio/*`
- Explicit MIME filters: `audio/ogg`, `audio/opus`, `application/ogg`
- Extension / pathPattern filters where useful: `.opus`, `.ogg`, `.mp3`,
  `.m4a`, `.flac`, `.wav`, `.aac` (scheme `content` / `file`)
- Optional `ACTION_SEND` / `SEND_MULTIPLE` + `audio/*`

WhatsApp voice notes often use odd MIME + extension; one `audio/*` filter alone
is not always enough.

## Intent handling

- Handle in `onCreate` **and** `onNewIntent` (`setIntent` + shared handler).
  `singleTop` drops warm Open-with intents without `onNewIntent`.
- URI from `intent.data` or `Intent.EXTRA_STREAM`.
- `LocalAudioResolver` → `Track` + uri → `PlaybackManager.playLocal`.
- Warm `MediaService` as today; ensure FGS for user playback.

## Queue behavior (2B)

| State | Behavior |
|-------|----------|
| Dual non-empty / current item | Insert local into PRIORITY (play-next band), **seek** to it, `play()`. CONTEXT and other PRIORITY/LATE remain; after local ends, Dual continues prior queue. |
| Idle / empty | Single-item CONTEXT like radio (`setSingleContextWithSource`). |

Do **not** interrupt via `playSingleTrack` / `playStream` CONTEXT replace — that
discards the prior Continue Playing body while only keeping Up Next.

Cast active: toast “Local files play on this device only”; no Dual Cast emit
with a content URI.

Party: `partyBlocksNative()` → same block/toast as other native replace paths.

## Playback / DataSource

- Wrap ExoPlayer upstream with `DefaultDataSource.Factory(context, offlineHttpFactory)`
  so `content`/`file` open locally while http(s) keep offline/network gates.
- Local schemes must play in airplane mode / software offline / cellular
  `LOCAL_ONLY` / unreachable server.
- Optional belt-and-suspenders: skip `OfflineAwareHttpDataSource` gates when
  scheme is non-http.

## Persistence

- Prefer MediaStore content URIs for rows that should survive process death.
- On restore: if `local:` and URI unreadable → **drop row** and fix index; do
  not fail the whole restore.
- Transient Open-with grants: one-shot play; no expectation of resume after
  death unless resolved to a MediaStore URI.

## Cast / Auto

- Never send `content://` / `file://` / `local:` through
  `SubsonicMediaItemConverter` as a remote Cast URL.
- Auto browse root: no device folder; Downloads/offline remains Subsonic cache.
- Session Play Next / `onAddMediaItems`: reject or no-op `local:` like radio.

## Library UI

- New tab enum: `DEVICE("On this device")`.
- Deep link: `library?tab=device`.
- Permission gate → MediaStore list (flat tracks + simple artist/album grouping
  OK for v1).
- Actions: play (`playLocal`), play next, add to queue — with Cast refuse for
  local URIs.

## Edge cases

| Case | Expected |
|------|----------|
| Revoked / missing URI mid-play | Error toast; skip / advance; no crash |
| Empty metadata | Fallback title from display name / “Audio” |
| Permission denied (browse) | Empty/denied UI + Settings link |
| Offline mode + device file | Plays |
| Cellular LOCAL_ONLY + device file | Plays |
| Process death + transient grant | Restore without crash; drop dead local row |
| Opus / ogg from WhatsApp | Appears in chooser; plays |

## Acceptance

1. WhatsApp opus → Open with lists FTP Music → plays; prior queue resumes after.
2. Library → On this device → grant → browse → play / play next.
3. Airplane mode: on-device play works; Subsonic stream still gated.
4. Cast connected: local play refused; Cast queue unchanged.
5. `PlayRestrictedPermissionsTest` green with audio-read declared and All Files
   Access still forbidden.
