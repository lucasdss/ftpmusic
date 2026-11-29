# ADR 0170: Share track file + Save to Downloads

Date: 2026-11-29  
Status: Accepted  
Related: ADR-0167, ADR-0153, `specs/share-track-file-export-spec.md`

## Context

ADR-0167 ships guest link share only. Users asked to attach the audio file
(email/WhatsApp) and save into system Downloads. Play policy forbids broad
storage / media-read permissions (ADR-0153). Audio lives in Media3 SimpleCache
spans without stable user-facing filenames.

## Decision

1. Expand `ShareTrackSheet` into modes: Link | Share file | Save to Downloads.
2. Add `TrackFileExporter` to materialize a named temp file from cache span or
   authenticated stream, then either:
   - FileProvider (`cache/share_exports/`) + `ACTION_SEND` audio attachment, or
   - MediaStore Downloads insert (`IS_PENDING` write, then clear pending).
3. No new storage permissions; no SAF folder picker; always system Downloads.
4. Reuse `buildStreamUrl` + `AudioCacheValidation` for network fetch; do not
   promote to offline download as a side effect.
5. Share in-flight mutex covers link, file, and save.

## Consequences

- Manifest gains a non-exported FileProvider + `file_paths.xml`.
- Recipients of Share file get a copy of the library file (DRM-free assumption
  for self-hosted libraries).
- Link mode semantics unchanged (still requires server `EnableSharing`).
