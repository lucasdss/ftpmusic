# ADR-0180: On-device audio library + `READ_MEDIA_AUDIO`

## Status

Accepted (planning; implementation pending)

## Context

FTP Music plays nearly any audio codec via ExoPlayer for Subsonic/OpenSubsonic
streams, but it never appears in the system “Open with” chooser (e.g. WhatsApp
`.opus` voice notes) and has no on-device MediaStore browse. Root causes:

1. `MainActivity` only declares `MAIN`/`LAUNCHER` — no `ACTION_VIEW` audio filters.
2. ExoPlayer upstream is HTTP-only (`OfflineAwareHttpDataSourceFactory`).
3. [`PlayRestrictedPermissions`](../../compose/app/src/main/java/com/lucasdss/ftpmusic/app/PlayRestrictedPermissions.kt)
   forbids `READ_MEDIA_AUDIO` / `READ_EXTERNAL_STORAGE`, matching the Oct 29 2026
   Play compliance matrix claim of “no `READ_MEDIA_*`”.

Product choice: **full on-device library (MediaStore)** plus Open-with — not
SAF-only one-shots. That requires declaring and requesting audio media read
permission. All Files Access (`MANAGE_EXTERNAL_STORAGE`) remains forbidden.

In this codebase “local” already means offline/cached Subsonic
(`LocalOnlyPolicy`, `LocalSearchRepository`). On-device items use the `local:`
mediaId prefix and UI label **“On this device”**.

Related: [PLAY_POLICY_2026_10_29_COMPLIANCE.md](../PLAY_POLICY_2026_10_29_COMPLIANCE.md),
[specs/local-device-audio-spec.md](../../specs/local-device-audio-spec.md),
[specs/local-device-audio-plan.md](../../specs/local-device-audio-plan.md),
[ADR-0186](0186-library-upload-session-multilib.md) (device → server upload).

## Sequencing with library upload

Play and browse **On this device** (this ADR) ship **before** session library
upload. ADR-0186 depends on `local:` identity, MediaStore browse, and the DEVICE
tab as the only Android upload source in v1. Open-with remains **play-only**;
upload is a separate deliberate action on device rows.

An earlier planning non-goal (“no uploading device files to Navidrome”) is
**lifted** by ADR-0186. Merging device files into Room as Subsonic entities
remains out of scope for this ADR.

## Decision

1. **Declare** `READ_MEDIA_AUDIO` and `READ_EXTERNAL_STORAGE` (`maxSdkVersion=32`)
   for the on-device library / Open-with core feature. Request at runtime before
   MediaStore browse (API 33+ → `READ_MEDIA_AUDIO`; API ≤32 → storage read).
2. **Allowlist change:** remove `READ_MEDIA_AUDIO` and `READ_EXTERNAL_STORAGE`
   from `PlayRestrictedPermissions.FORBIDDEN` in the same change set as the
   manifest declare. Keep `MANAGE_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`,
   `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, and
   `READ_MEDIA_VISUAL_USER_SELECTED` forbidden.
3. **Browse source of truth:** MediaStore audio. Open-with uses
   `LocalAudioResolver` (MediaStore lookup when possible, else
   `MediaMetadataRetriever` / display name).
4. **Identity:** `mediaId = local:{stableKey}` (MediaStore `_ID` or URI hash);
   `mediaMetadata.extras["type"] = "local"`; URI has no Subsonic `?id=` query.
5. **Queue interrupt (play-now, resume prior):** Dual **PRIORITY insert + seek**
   when something is already playing so CONTEXT survives; idle → single CONTEXT
   (radio-like). Do **not** use `setSingleContext` for interrupt — that drops
   the prior Continue Playing body.
6. **Cast / Android Auto:** phone-only. Refuse Cast enqueue/transfer for local
   URIs; omit device nodes from Auto browse; reject `local:` like radio
   special-cases in session Play Next / add handlers.
7. **Persistence:** prefer MediaStore-backed URIs. Drop unreadable `local:` rows
   on queue restore (transient WhatsApp grants must not poison restore).
8. **Compliance doc:** rewrite the All Files Access matrix row — still no All
   Files Access; audio media read is intentional and pointed at this ADR.

## Consequences

- Play Console may require a media/storage permission declaration / rationale
  for audio library core functionality.
- Cover import stays on `PickVisualMedia` (no `READ_MEDIA_IMAGES`).
- Party/Jam native replace paths stay blocked via existing `partyBlocksNative()`.
- Implementation order and test matrix live in
  [local-device-audio-plan.md](../../specs/local-device-audio-plan.md).
- Upload-to-server UX and `ftpmusic-session` multipart contract live in
  [ADR-0186](0186-library-upload-session-multilib.md) and
  [library-upload-spec.md](../../specs/library-upload-spec.md); they must not
  ship until this ADR’s play/browse path is implemented.
