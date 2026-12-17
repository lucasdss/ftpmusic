# Play release 2.9.1

**versionCode:** 51 · **versionName:** 2.9.1 · **Room:** 76

Hotfix after 2.9.0 Play Console rejection for 16 KB memory page sizes.

## Play Console (“What’s new”)

Same user-facing notes as 2.9.0 (or the combined 2.8.0+2.9.0 paste). Technical
delta for this cut:

```
• Native loudness library rebuilt for 16 KB memory page sizes required by Google Play on 64-bit devices.
```

Character count: keep under 500 when pasting.

## Why this release

- `libftpmusic_lufs.so` shipped in 2.9.0 with ELF LOAD align 4 KB (NDK r27
  default). Play requires 16 KB alignment for apps targeting API 35+.
- Rebuild with `-Wl,-z,max-page-size=16384` / `common-page-size=16384` and
  `ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`.
- `make bundle-release` / `scripts/check-native-debug-symbols.sh` now fails if
  any arm64-v8a or x86_64 `.so` has LOAD align < 16384.

## Build / upload

```bash
cd /Users/lucasdss/workspace/ftpmusic-oss
# Clean native intermediates so linker flags apply:
rm -rf compose/app/.cxx compose/app/build/intermediates/cxx
make bundle-release
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
```

Upload to Play Console Closed Testing. Release name: **2.9.1**.
