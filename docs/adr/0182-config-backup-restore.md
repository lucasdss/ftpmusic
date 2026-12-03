# ADR 0182: Config backup & restore via SAF

Date: 2026-12-03  
Status: Accepted  
Related: ADR-0018 (Auto Backup excludes secure prefs), ADR-0033 (server config),
ADR-0149 (settings IA),
[`specs/config-backup-restore-spec.md`](../../specs/config-backup-restore-spec.md)

## Context

`ftpmusic_secure` EncryptedSharedPreferences is excluded from Android Auto
Backup because the Keystore master key is not restored. Users need an explicit
portable backup of settings + Room user data that works with local storage,
Google Drive, and other SAF providers. Audio downloads live in Media3
SimpleCache with absolute span paths and cannot be safely zip-copied.

## Decision

1. Ship Settings → Backup & restore (`settings/backup`) exporting/importing a
   versioned zip via SAF.
2. Include full checkpointed `ftpmusic.db`, non-secret prefs, cast prefs, and
   `collection_covers/`. Secrets are opt-in and passphrase-encrypted.
3. Persist download intent as `downloadedTrackIds` in the manifest; on restore,
   after cache initialize, re-mark downloads and re-queue with fresh stream URLs.
4. Replace DB then process-restart so Room/Hilt remount; refuse newer DB
   versions than the running app.
5. **Restore safety (2026-12-03 amendment):** validate and decrypt fully before
   mutating; resolve restart capability before DB swap; snapshot prefs for
   rollback if apply fails pre-swap; reject zip-slip / oversized extracts; when
   a backup omits secrets, clear device secret keys so restored URL/username
   cannot keep a stale password.
6. **Restore hardening (2026-12-03 follow-up):** validate SQLite header +
   `user_version` vs manifest before swap; clear absent pref keys on apply;
   read export download IDs from the checkpointed DB copy; heal peeks pending
   IDs and retains them until a configured enqueue pass; force process exit if
   restart fails after DB swap.

## Consequences

- Restored offline library metadata is immediate; audio bytes refill when online.
- Drive/cloud copies of backups without passphrase contain no passwords.
- Auto Backup rules unchanged; this feature fills the secure-prefs gap.
- Restoring a secrets-free backup requires re-entering the server password
  (and other secrets) on the destination device.
