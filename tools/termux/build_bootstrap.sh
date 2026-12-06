#!/usr/bin/env bash
set -euo pipefail

# Reproducible packaging entrypoint. This script intentionally does not fetch source.
# Build CPython/Termux in a reviewed, pinned checkout, then point TERMUX_STAGE at it.
usage() { echo "Usage: $0 /absolute/android-sdk/ndk/28.2.13676358 /absolute/stage [out-dir]" >&2; exit 2; }
[[ $# == 2 || $# == 3 ]] || usage
ndk=${1%/}; stage=${2%/}; out=${3:-.tooling/termux}
[[ "$ndk" = /* && "$stage" = /* ]] || usage
[[ -f "$ndk/source.properties" ]] || { echo "NDK not found: $ndk" >&2; exit 2; }
awk '$1=="Pkg.Revision" && $2=="=" && $3=="28.2.13676358" {ok=1} END{exit !ok}' "$ndk/source.properties" || { echo "Expected NDK 28.2.13676358" >&2; exit 2; }
[[ -f "$stage/bin/python3" ]] || { echo "Missing staged bin/python3 (build reviewed CPython first)" >&2; exit 2; }
[[ -f "$stage/MANIFEST.sha256" ]] || { echo "Missing staged MANIFEST.sha256" >&2; exit 2; }
mkdir -p "$out" "$out/jniLibs/arm64-v8a"
# Native files are installed by APK; data-only files are extracted to filesDir/termux.
cp -a "$stage/bin/python3" "$out/jniLibs/arm64-v8a/libpython3.so"
chmod 0755 "$out/jniLibs/arm64-v8a/libpython3.so"
( cd "$stage" && zip -X -q -r "$OLDPWD/$out/bootstrap-arm64-v8a.zip" . -x 'bin/python3' )
sha256sum "$out/bootstrap-arm64-v8a.zip" | awk '{print $1 "  bootstrap-arm64-v8a.zip"}' > "$out/bootstrap-arm64-v8a.zip.sha256"
cp "$out/bootstrap-arm64-v8a.zip.sha256" app/src/main/assets/termux/bootstrap-arm64-v8a.zip.sha256 2>/dev/null || true
printf 'Generated %s and %s\n' "$out/bootstrap-arm64-v8a.zip" "$out/jniLibs/arm64-v8a/libpython3.so"
