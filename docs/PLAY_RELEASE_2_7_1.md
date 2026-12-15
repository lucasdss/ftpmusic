# Play release 2.7.1

**versionCode:** 48 · **versionName:** 2.7.1 · **Room:** 74

Hotfix after 2.7.0. Ship signed AAB to **Closed Testing** first, then
promote when green. Build locally; upload in Play Console (no CI upload).

## Play Console (“What’s new”)

Paste into the release notes field. 500-character limit. English only; the
app has no other store locale.

```
• Fix backup restore when the zip was made on a build whose Room database was already v74 (Play 2.7.0 wrongly reported the app as v73 and refused those backups).
• Fix a release-build cold-start crash from R8 stripping Gson TypeToken signatures.
```

## Why this release

- Sync `AppDatabase.VERSION` with `@Database(version = 74)` so backup/restore
  no longer thinks the app is still on Room 73.
- Export writes `roomDbVersion` from the snapshot SQLite `user_version`.
- Restore accepts under-reported manifests (manifest 73 / DB 74) from that bug.
- Regression test: `AppDatabase.VERSION` must match the highest exported schema.
- Avoid Gson `TypeToken` in PreferenceBootstrap / JournalTrackSelector; keep
  TypeToken subclasses in ProGuard so minify cannot crash cold start.
