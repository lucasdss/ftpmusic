# Plan: Config backup & restore

## Steps

1. Spec + ADR-0182 (this cut).
2. `data/backup` — keys lists, passphrase crypto, manifest JSON, zip export,
   restore + pending heal store.
3. TrackDao: `getDownloadedTrackIds`, `markDownloadIntent`.
4. Soften post-restore download wipe: FtpmusicApp runs heal after
   `CacheService.initialize`.
5. Settings leaf `settings/backup` + SAF launchers + strings + NavHost.
6. Unit tests: crypto round-trip, manifest validation, schema refuse, heal list.
7. `assembleDebug` + targeted tests; strike TODO line 1; commit/push.

## Plan challenge mitigations

| Failure | Mitigation |
|---------|------------|
| initialize() wipes is_downloaded | Pending heal IDs + post-init re-mark/enqueue |
| Absolute cache paths | Null paths; re-queue only |
| Secrets on Drive | Passphrase AES-GCM blob |
| Live DB writers | WAL checkpoint + process restart after swap |
| Newer backup schema | Refuse when roomDbVersion > app |
