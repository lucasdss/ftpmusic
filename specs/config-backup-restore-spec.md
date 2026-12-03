# Spec: Config backup & restore (SAF)

## Problem

Android Auto Backup excludes `ftpmusic_secure` (Keystore master key is not
restored). After reinstall or device transfer, users lose server credentials and
most settings. There is no user-facing export/import for prefs + Room user data.

## Contract

1. **Transport:** SAF `CreateDocument` / `OpenDocument` with MIME
   `application/zip`. Covers local storage, Google Drive, and other document
   providers (no Drive SDK).
2. **Package** (`ftpmusic-backup-YYYYMMDD.zip`):
   - `manifest.json` — schemaVersion, appVersion, roomDbVersion, createdAt,
     includeSecrets, downloadedTrackIds[]
   - `prefs.json` — non-secret SecureStorage keys + cast prefs; always includes
     server_url / server_username as connection hints
   - `secrets.enc` — only when Include secrets is on (PBKDF2 + AES-GCM);
     never plaintext passwords / Last.fm key / custom headers / party tokens
   - `ftpmusic.db` — full Room DB after WAL checkpoint
   - `collection_covers/**` — files under `filesDir/collection_covers/`
3. **Exclude:** `music_cache*`, Coil cache, waveforms, sync metrics prefs,
   diagnostics ring buffer.
4. **Secrets:** default off. When on, passphrase required (≥1 char); refuse
   export if empty. Import decrypts with passphrase or fails closed.
5. **Downloaded tracks:** do **not** zip SimpleCache. Persist download intent in
   `manifest.downloadedTrackIds`. On restore (after `CacheService.initialize`),
   re-mark `is_downloaded=1` with null path and `DownloadManager.enqueue` with
   fresh stream URLs.
6. **Schema:** refuse restore when `roomDbVersion` > current AppDatabase
   version. Older DBs open through Room migrations after process restart.
7. **Restore:** destructive confirm → apply prefs/secrets → replace DB + covers
   → persist pending heal IDs → process restart so Room remounts cleanly.
8. **UI:** Settings leaf `settings/backup` under About group.

## Out of scope

Native Google Drive SDK, zipping audio spans, backing up Coil/waveforms,
cross-app migration of party live sessions beyond writing stored keys.

## Edge cases

- `CacheService.initialize` clears missing spans via `clearCacheState` — heal
  after init using manifest IDs must win.
- Stale absolute `cached_file_path` — always null on heal; never restore spans.
- Export while sync/playback writes — checkpoint under IO; best-effort quiesce.
- Offline after restore — keep download flags + pending queue until server up.
- Passphrase wrong — no prefs/secrets applied; DB not replaced.
