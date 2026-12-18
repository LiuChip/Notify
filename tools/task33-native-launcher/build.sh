#!/usr/bin/env bash
set -euo pipefail

usage() {
    printf 'Usage: bash %s /absolute/android-sdk/ndk/28.2.13676358\n' "$0" >&2
    exit 2
}

[[ $# == 1 && "$1" = /* ]] || usage
ndk=${1%/}
[[ -f "$ndk/source.properties" ]] || { printf 'NDK not installed at %s\n' "$ndk" >&2; exit 2; }
if ! awk '$1 == "Pkg.Revision" && $2 == "=" && $3 == "28.2.13676358" { ok = 1 } END { exit !ok }' "$ndk/source.properties"; then
    printf 'Expected NDK 28.2.13676358 at %s\n' "$ndk" >&2
    exit 2
fi

case "$(uname -s)/$(uname -m)" in
    Darwin/arm64|Darwin/x86_64) host=darwin-x86_64 ;;
    Linux/x86_64) host=linux-x86_64 ;;
    *) printf 'Unsupported NDK host\n' >&2; exit 2 ;;
esac
bin="$ndk/toolchains/llvm/prebuilt/$host/bin"
source_dir=$(cd -- "$(dirname -- "$0")" && pwd -P)
root=$(cd -- "$source_dir/../.." && pwd -P)
out="$root/.tooling/task33-native-launcher/jniLibs/arm64-v8a"

mkdir -p -- "$out"
"$bin/aarch64-linux-android26-clang" -std=c11 -O2 -Wall -Wextra -Werror \
    -fPIE -pie -Wl,-z,max-page-size=16384 \
    -o "$out/libtask33_argv_probe.so" "$source_dir/argv_probe.c"
"$bin/llvm-readelf" -h -l -d "$out/libtask33_argv_probe.so"
printf 'Generated %s\n' "$out/libtask33_argv_probe.so"
