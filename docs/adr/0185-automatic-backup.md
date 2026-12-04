# ADR 0185: Automatic backup while charging

Date: 2026-12-04
Status: Accepted
Related: ADR-0182 (manual SAF zip),
[`specs/automatic-backup-foundation.md`](../../specs/automatic-backup-foundation.md)

## Context

The manual zip is the only copy of settings and the library database. Android
will not run a music app at a clock time. Doze starts while the phone is
unplugged; charging is when deferred work is allowed to run. A Drive or
Dropbox account inside the app is a second product. The existing Export button
already writes a zip to those apps while the user is present.

## Decision

1. Opt-in WorkManager job, 24-hour minimum, constraints charging + device idle
   + battery not low + storage not low. Skip when audio is playing, buffering,
   or a library sync is running. No exact alarm, no boot receiver, no
   data-sync foreground service.
2. Publish `filesDir/backups/ftpmusic-backup-<epoch>.zip` by writing a partial
   file and renaming. Secrets are never included. Retention is a day count
   (default 14, range 1–90). The newest epoch is never deleted.
3. The database snapshot holds the Room connection in exclusive locking mode,
   checkpoints, and copies only when busy is zero. A failed read of encrypted
   prefs aborts before any file is created. Manual export uses the same
   snapshot.
4. The user may pick a folder once. After the phone copy succeeds, copy that
   zip into the folder and prune the same epoch names there. A folder failure
   leaves the phone copy as the success. No Drive or Dropbox sign-in.

## Consequences

- A night that never charges keeps the previous zip. The screen shows the last
  success time, or “Not yet”.
- A cloud folder is best-effort. It depends on that app being allowed to run.
- Automatic zips omit the server password. Restoring one clears it, and the
  confirm says so.
- These files do not survive uninstall. Export remains the way to put a zip
  somewhere else.
