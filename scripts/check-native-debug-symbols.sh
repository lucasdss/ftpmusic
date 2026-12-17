#!/usr/bin/env bash
# Gate: every Play/internal testing AAB must keep release native symbol config
# and must package extractable symbols when unstripped .so exist (ADR-0018).
#
# Exit 0 = PASS (optional WARN for pre-stripped dependency .so only)
# Exit 1 = FAIL
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GRADLE_FILE="$ROOT/compose/app/build.gradle.kts"
AAB="$ROOT/compose/app/build/outputs/bundle/release/app-release.aab"
MERGED_LIBS="$ROOT/compose/app/build/intermediates/merged_native_libs/release"
SYMBOLS_ZIP_DIR="$ROOT/compose/app/build/outputs/native-debug-symbols/release"

fail() {
  echo "❌ native-debug-symbols: $*" >&2
  exit 1
}

warn() {
  echo "⚠️  native-debug-symbols: $*" >&2
}

pass() {
  echo "✅ native-debug-symbols: $*"
}

# 1) Static: release must set SYMBOL_TABLE (or FULL)
if [[ ! -f "$GRADLE_FILE" ]]; then
  fail "missing $GRADLE_FILE"
fi

# Require SYMBOL_TABLE or FULL (release is the only buildType that sets ndk today).
if ! grep -qE 'debugSymbolLevel[[:space:]]*=[[:space:]]*"(SYMBOL_TABLE|FULL)"' "$GRADLE_FILE"; then
  fail "ndk.debugSymbolLevel must be SYMBOL_TABLE or FULL in compose/app/build.gradle.kts"
fi
pass "release debugSymbolLevel configured"

# 2) AAB required (caller runs bundleRelease / make bundle-release first)
if [[ ! -f "$AAB" ]]; then
  fail "missing AAB at $AAB — run: make bundle-release (or cd compose && ./gradlew :app:bundleRelease)"
fi

SO_LIST="$(unzip -Z1 "$AAB" | grep -E '^base/lib/.+\.so$' || true)"
SO_COUNT="$(printf '%s\n' "$SO_LIST" | grep -c '.' || true)"
if [[ -z "${SO_LIST// }" ]]; then
  SO_COUNT=0
fi

if [[ "$SO_COUNT" -eq 0 ]]; then
  pass "no native .so in AAB — nothing to symbolicate"
  exit 0
fi

echo "   packaged .so ($SO_COUNT):"
printf '%s\n' "$SO_LIST" | sed 's/^/     /'

# 3) Play 16 KB page-size gate (arm64-v8a / x86_64 ELF LOAD align >= 16384)
# https://developer.android.com/guide/practices/page-sizes
ALIGN_TMP="$(mktemp -d)"
trap 'rm -rf "$ALIGN_TMP"' EXIT
unzip -qo "$AAB" 'base/lib/arm64-v8a/*.so' 'base/lib/x86_64/*.so' -d "$ALIGN_TMP" 2>/dev/null || true
UNALIGNED=()
while IFS= read -r -d '' so; do
  # PT_LOAD p_align (program header); fail if any LOAD is below 16 KB.
  min_align="$(
    python3 - "$so" <<'PY'
import struct, sys
path = sys.argv[1]
with open(path, "rb") as fh:
    hdr = fh.read(64)
if hdr[:4] != b"\x7fELF":
    print(0); raise SystemExit
ei_class, ei_data = hdr[4], hdr[5]
endian = "<" if ei_data == 1 else ">"
if ei_class == 2:
    e_phoff = struct.unpack_from(endian + "Q", hdr, 32)[0]
    e_phentsize, e_phnum = struct.unpack_from(endian + "HH", hdr, 54)
    fmt = endian + "IIQQQQQQ"
    need = 56
else:
    e_phoff = struct.unpack_from(endian + "I", hdr, 28)[0]
    e_phentsize, e_phnum = struct.unpack_from(endian + "HH", hdr, 42)
    fmt = endian + "IIIIIIII"
    need = 32
mins = None
with open(path, "rb") as fh:
    fh.seek(e_phoff)
    for _ in range(e_phnum):
        ph = fh.read(e_phentsize)
        vals = struct.unpack(fmt, ph[:need])
        p_type = vals[0]
        p_align = vals[7] if ei_class == 2 else vals[7]
        if p_type == 1:  # PT_LOAD
            mins = p_align if mins is None else min(mins, p_align)
print(mins or 0)
PY
  )"
  if [[ "${min_align:-0}" -lt 16384 ]]; then
    UNALIGNED+=("$so (align=${min_align})")
  fi
done < <(find "$ALIGN_TMP/base/lib" -type f -name '*.so' -print0 2>/dev/null || true)

if [[ "${#UNALIGNED[@]}" -gt 0 ]]; then
  echo "   64-bit .so with ELF LOAD align < 16 KB:" >&2
  for s in "${UNALIGNED[@]}"; do
    echo "     $s" >&2
  done
  fail "Play requires 16 KB page-size support — rebuild natives with -Wl,-z,max-page-size=16384"
fi
pass "64-bit ELF LOAD segments are 16 KB aligned"

# 4) Embedded metadata or AGP zip
# Count hits instead of grep -q: with pipefail, early -q exit SIGPIPEs unzip
# (status 141) and the if wrongly treats symbols as missing.
HAS_META=0
META_HITS="$(
  unzip -Z1 "$AAB" |
    grep -ciE 'BUNDLE-METADATA/.+debugsymbols|BUNDLE-METADATA/.+native.?debug|BUNDLE-METADATA/.+symbols' ||
    true
)"
if [[ "${META_HITS}" -gt 0 ]]; then
  HAS_META=1
fi
HAS_ZIP=0
if compgen -G "$SYMBOLS_ZIP_DIR"'/*.zip' >/dev/null 2>&1; then
  HAS_ZIP=1
fi

if [[ "$HAS_META" -eq 1 || "$HAS_ZIP" -eq 1 ]]; then
  pass "native debug symbols present (metadata=$HAS_META zip=$HAS_ZIP)"
  exit 0
fi

# 5) No metadata: fail only if merged libs contain unstripped .so
UNSTRIPPED=()
STRIPPED=0
FOUND_MERGED=0
if [[ -d "$MERGED_LIBS" ]]; then
  while IFS= read -r -d '' so; do
    FOUND_MERGED=1
    info="$(file -b "$so" 2>/dev/null || true)"
    # "not stripped" / missing the word stripped → treat as having symbols to package
    if echo "$info" | grep -qi 'not stripped'; then
      UNSTRIPPED+=("$so")
    elif echo "$info" | grep -qi 'stripped'; then
      STRIPPED=$((STRIPPED + 1))
    else
      # Ambiguous file(1) output — require symbols to be safe
      UNSTRIPPED+=("$so")
    fi
  done < <(find "$MERGED_LIBS" -type f -name '*.so' -print0 2>/dev/null)
fi

if [[ "${#UNSTRIPPED[@]}" -gt 0 ]]; then
  echo "   unstripped natives without AAB/zip symbols:" >&2
  for s in "${UNSTRIPPED[@]}"; do
    echo "     $s" >&2
  done
  fail "unstripped .so present but AAB has no debugsymbols metadata / native-debug-symbols zip"
fi

if [[ "$FOUND_MERGED" -eq 1 && "$STRIPPED" -gt 0 ]]; then
  warn "AAB has .so but all merged natives are pre-stripped (e.g. androidx.graphics.path) — Play soft-warn OK"
  pass "accepted: no extractable symbols (NO-SOURCE)"
  exit 0
fi

# Merged intermediates missing (stale clean) but AAB has .so and no metadata
warn "could not inspect merged_native_libs; AAB has .so without embedded symbols"
fail "rebuild with: cd compose && ./gradlew :app:bundleRelease then re-run this check"
