# Automatic backup Foundation Document

**Document Type:** Technical Specification
**Date:** 2026-12-04
**Status:** Accepted 2026-12-04. The user asked to include a configurable folder. Phone copy is still the success that counts. See ADR-0185.
**Related:** ADR-0182, `specs/config-backup-restore-spec.md`

A simplification pass cut the unattended cloud folder, the generation ledger, the skip-reason catalog, and a second snapshot engine. Cloud copies stay on the existing Export button.

## 1. Executive summary

### 1.1 Objective

Add an opt-in backup that runs about once a day while the phone is charging and the screen is not in use, and keeps those zips for a number of days the user sets. The newest success is never deleted. The zip is the one ADR-0182 already defines. Automatic runs do not include secrets.

The user can also pick a folder once (on device, Google Drive, Dropbox, or any other files app). The phone zip is written first and is the success that counts. The folder copy runs after that and is best-effort: if the other app cannot run, the phone copy remains and the previous folder file is left alone. There is no Drive or Dropbox sign-in inside the app.

### 1.2 What exists today

Settings → Backup & restore writes one zip when the user taps Export. The destination can be a local folder, Google Drive, Dropbox, or any other files app. Nothing is scheduled.

The zip holds `manifest.json`, `prefs.json`, `ftpmusic.db`, and `collection_covers/`. `secrets.enc` is written only when the user opts in and types a passphrase that is not stored. Audio in `cacheDir/music_cache` is excluded. Restore validates, swaps the database, restarts the process, and re-queues downloaded tracks. A zip without secrets clears the server password and the other secret keys.

`ConfigBackupService.checkpointAndCopyDb` runs `PRAGMA wal_checkpoint(FULL)`, ignores failure, and copies `ftpmusic.db` while Room can still write. If that copy cannot be queried, export falls back to the live `TrackDao.getDownloadedTrackIds()`, which can disagree with the file in the zip. `SecureStorage.get` turns a keystore failure into null, and a missing preference is cleared on restore.

Android Auto Backup remains a separate, private, latest-only Google snapshot (25 MB) and stays unchanged.

### 1.3 Schedule

Android will not run this at 03:00. Exact alarms are unavailable to a music app under Play policy. Doze starts while the phone is unplugged; charging leaves Doze. The job is a WorkManager periodic request with a 24-hour minimum gap and the platform’s default flex. A night that never charges keeps the previous zip.

WorkManager is already in the app (`work-runtime-ktx` 2.9.1, Hilt worker factory). This is a new unique periodic work name. It does not join the metadata sync job, which has a network constraint and starts library sync.

## 2. Contract

### 2.1 User-facing behavior

Off until the user turns the switch on. Turning it off cancels the unique work and leaves the files. The Automatic card states whether backup is on or off. Off says nothing new is scheduled and that the settings below are saved until the switch is turned on. On says the next copies use the settings below. Those lines read the live schedule fields. There is no second snapshot.

- **When.** About once a day while charging, with the screen not in use, when battery and storage are not low. There is no clock time.
- **Keep for N days.** Default 14. Clamp 1–90. The stepper shows the current count. Delete other matching files older than N days. The file with the greatest epoch is never deleted.
- **Where.** On this phone, or on this phone and then copied to the chosen folder if that app can run. One tree, persisted. Clearing the folder releases the grant.
- **Secrets.** Not included. The server password, Last.fm key, custom headers, and party tokens stay on the device.
- **Passphrase.** The passphrase under Export is not used. The automatic job never stores one.
- **Contents.** Settings, library database, cover art, server address, and listening history. Audio is not included. Uninstall deletes the phone copies.
- **Last run.** The last success time, or “Not yet” before the first success. One stored timestamp. No per-reason status.
- **Copies on this phone.** Count and total size, or “No copies yet.” Each automatic zip shows its time, file size, and that secrets were left out. The list does not open the zip. Restore on a row calls `restoreFromUri`. The open-a-zip picker stays on Restore. Both use the existing confirm: a backup without secrets clears the server password on this device. No automatic restore.

Manual export and its passphrase stay as they are. The export field is labeled for that export only. The automatic job never includes secrets and never stores a passphrase.

- **Folder copy failed.** One line when the phone copy succeeded and the folder copy did not.

There is no frequency picker, no Wi-Fi switch, no notification, no skip-reason log, and no generation ledger.

### 2.2 When the job runs

Constraints, all required: charging, device idle, battery not low, storage not low. No network constraint. Do not add a boot receiver. Do not mark the worker device-protected, so it does not run before unlock. Do not start a data-sync foreground service. Stay on `Dispatchers.IO`. A run that does not finish inside the normal worker window retries next period; the previous zip stays.

Before creating a file, return success without a new zip when playback is active, library sync is running, or the in-process export/restore mutex is held. A skip must not enter backoff. The previous zip stays. The mutex dies with the process. Restore already kills the process, so there is no flag that waits for download heal.

On app start, if the switch is on, enqueue the same unique work the switch enqueues.

If the process dies or the zip throws, delete leftover `*.partial`. A run that started inside the constraints may finish even if the cable is unplugged mid-write.

### 2.3 What is written

Same zip entries and exclusions as today, with `includeSecrets` false. No audio. Skip `*.tmp` under `collection_covers/`.

Prefs are read with `SecureStorage.read`. Any `SecretRead.Failed` aborts before a file is created.

Snapshot, on the open Room connection, in this order:

1. `PRAGMA locking_mode = EXCLUSIVE`, then a statement that acquires the lock.
2. `PRAGMA wal_checkpoint(FULL)` outside an explicit SQL transaction. Checkpointing inside `BEGIN` does not run.
3. If `busy` is not 0, or the pragma throws, set `locking_mode` back to `NORMAL`, publish nothing, and keep the previous zip.
4. Copy only the main database file while the exclusive lock is still held. Read download ids from that copy. If the copy will not open, abort the same way.
5. Set `locking_mode` back to `NORMAL` before zipping covers or writing the zip, so playback is not blocked for the rest of the work.

Remove the live `TrackDao.getDownloadedTrackIds()` fallback in the same change. Manual export uses this snapshot and the same fail-closed prefs read, and still streams to the URI the user picked.

After the local rename, if a tree URI is stored, copy the zip into that folder under the same file name and delete matching epoch names that retention would drop. Never delete a name that is not `ftpmusic-backup-<epoch>.zip`. If the copy fails or times out, set the folder-failed flag and keep the phone zip.

Publish under `filesDir/backups/`, not cache. The name is the record: `ftpmusic-backup-<epochMillis>.zip`. Write `name.partial`, finish, then rename. At the start of a run, delete leftover `*.partial`. After a successful rename, delete other names matching that pattern whose epoch is older than N days and is not the greatest epoch. Leave every other filename alone.

Before writing, sum the snapshot database, the non-`.tmp` covers, and the json. If that sum is over `BackupZipExtractor.MAX_TOTAL_UNCOMPRESSED_BYTES` (512 MiB), write nothing.

### 2.4 Restore

Unchanged: validate with no writes, swap `ftpmusic.db`, restart the process. A local row passes the file it already wrote. Zip-slip, database-version refusal, and process exit after a swap stay.

### 2.5 Known contents

`prefs.json` is plaintext and includes the server URL and username. The database includes listen history and stream URLs that can carry Subsonic tokens even when secrets are off. That is already true of a manual export, and it is true of a zip copied into a folder the user picked. Status text is the timestamp on the Backup screen. Do not log the passphrase or raw exception text.

### 2.6 Out of scope

Drive or Dropbox sign-in, zipping audio, unattended restore, a clock-time schedule, changing Auto Backup rules, a device-protected worker, a backup notification, a generation ledger, a second retention count, and pruning filenames that do not match `ftpmusic-backup-<epochMillis>.zip`.

**Count cap.** Add a maximum file count only after a real automatic zip is measured and 90 days of them can fill a low-storage phone. Until then, `setRequiresStorageNotLow` and a failed write are the disk guard.

## 3. Edge cases

| Case | Behavior |
| --- | --- |
| Switch off | Cancel the unique work. Keep existing files. |
| Playback or library sync active | Return success with no new zip. |
| Phone never charges | Previous zip remains. The screen shows the old time, or “Not yet”. |
| Checkpoint busy, keystore `Failed`, copy will not open, or size over 512 MiB | No file created. Previous zip remains. |
| Process death mid-write | `*.partial` is removed on the next run. Previous renamed zip remains. |
| Clock jumps forward | The greatest epoch is never deleted. |
| Two runs the same day | Distinct epoch names. The earlier file is not opened for write. |
| Restore of an automatic zip | Existing restore. Confirm states that the server password on this device is cleared. |
| Newer database version inside a zip | Existing refusal. No swap. |

## 4. Work packages (only after this document is approved)

| Package | Files | Deliverable |
| --- | --- | --- |
| WP-1 Snapshot | `ConfigBackupService.kt` and its backup tests | Exclusive-lock checkpoint, fail closed, no live-id fallback, skip `*.tmp`. Manual export uses it. |
| WP-2 Archive | New archive type and its test | `filesDir/backups`, partial plus rename, epoch names, day retention with a newest-file floor. |
| WP-3 Schedule | New worker and the enqueue call site | 24-hour unique work, four constraints, two skip checks, in-process mutex. |
| WP-4 Settings | `BackupSettingsScreen.kt`, `BackupViewModel.kt`, strings, their tests | Switch, day count, last-success line, local list, restore confirm clause. |

Platform skills when implementation starts: settings UI uses the interface branch (`android-compose-design`, `compose-ui`, `less-is-more`). The worker stays off the main thread. Existing backup tests stay green. New tests cover the rows in section 3. No Cast, navigation, or Media3 skill.

## 5. Verification gates

- Manual export and restore tests still pass, including secrets-on, secrets-off wipe, zip-slip, and database version refusal.
- A failed or killed automatic run leaves the previous zip byte-for-byte.
- Retention never deletes the greatest epoch.
- A keystore `Failed` and a busy checkpoint create no file.
- Checkpoint-and-copy without the exclusive lock is gone from the export path.
- Modified-code coverage target remains 80%.
