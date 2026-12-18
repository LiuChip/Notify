#!/usr/bin/env bash
set -euo pipefail
usage() { echo "Usage: $0 /absolute/android-sdk/ndk/28.2.13676358 /absolute/stage [out-dir]" >&2; exit 2; }
[[ $# == 2 || $# == 3 ]] || usage
ndk=${1%/}; stage=${2%/}; out=${3:-.tooling/termux}
[[ "$ndk" = /* && "$stage" = /* ]] || usage
[[ -f "$ndk/source.properties" ]] || { echo "NDK not found: $ndk" >&2; exit 2; }
awk '$1=="Pkg.Revision" && $2=="=" && $3=="28.2.13676358" {ok=1} END{exit !ok}' "$ndk/source.properties" || { echo "Expected NDK 28.2.13676358" >&2; exit 2; }
for entry in "$stage" "$stage/bin" "$stage/bin/python3" "$stage/lib" "$stage/lib/python3" "$stage/MANIFEST.sha256"; do
    [[ ! -L "$entry" ]] || { echo "unsupported staged entry: $entry" >&2; exit 2; }
done
[[ -f "$stage/bin/python3" ]] || { echo "Missing staged bin/python3 (build reviewed CPython first)" >&2; exit 2; }
[[ -f "$stage/MANIFEST.sha256" ]] || { echo "Missing staged MANIFEST.sha256" >&2; exit 2; }
out=$(python3 -c 'import os,sys; print(os.path.abspath(sys.argv[1]))' "$out")
mkdir -p "$out"
# Data-only allowlist: never archive arbitrary stage files or native binaries.
python3 - "$stage" "$out/bootstrap-arm64-v8a.zip" <<'PY'
import hashlib, os, re, sys, zipfile
stage, dest = sys.argv[1:]
allowed=[]
base=os.path.join(stage, 'lib/python3')
for root, dirs, files in os.walk(base):
    dirs.sort(); files.sort()
    for directory in dirs:
        p=os.path.join(root,directory)
        if os.path.islink(p): raise SystemExit(f'unsupported staged entry: {p}')
    for f in files:
        p=os.path.join(root,f)
        if os.path.islink(p) or not os.path.isfile(p): raise SystemExit(f'unsupported staged entry: {p}')
        with open(p, 'rb') as fh:
            if fh.read(4) == b'\x7fELF': raise SystemExit(f'native ELF in data stage: {p}')
        allowed.append(os.path.relpath(p, stage))
if not allowed: raise SystemExit('missing standard-library data: lib/python3/')
if 'lib/python3/python314.zip' not in allowed:
    raise SystemExit('missing runtime standard-library archive: lib/python3/python314.zip')
# Validate only the paths selected above. Never open a path supplied by the manifest.
remaining = set(allowed) | {'bin/python3'}
with open(os.path.join(stage, 'MANIFEST.sha256'), encoding='utf-8') as manifest:
    for number, line in enumerate(manifest, 1):
        if line.startswith('#') or not line.strip():
            continue
        record = re.fullmatch(r'([0-9a-f]{64}) [ *](.+)', line.rstrip('\n'))
        if not record or record[2] not in remaining:
            raise SystemExit(f'Invalid or duplicate MANIFEST.sha256 record at line {number}')
        relative = record[2]
        remaining.remove(relative)
        digest = hashlib.sha256()
        with open(os.path.join(stage, relative), 'rb') as source:
            for block in iter(lambda: source.read(1024 * 1024), b''):
                digest.update(block)
        if digest.hexdigest() != record[1]:
            raise SystemExit(f'MANIFEST.sha256 mismatch for {relative}')
if remaining:
    raise SystemExit(f'MANIFEST.sha256 missing entry for {min(remaining)}')
allowed.append('MANIFEST.sha256')
missing=[p for p in allowed if not os.path.isfile(os.path.join(stage,p))]
if missing: raise SystemExit('missing staged entry: '+', '.join(missing))
epoch=int(os.environ.get('SOURCE_DATE_EPOCH','0'))
with zipfile.ZipFile(dest,'w',compression=zipfile.ZIP_DEFLATED) as z:
    for rel in sorted(set(allowed)):
        info=zipfile.ZipInfo(rel, (1980,1,1,0,0,0) if epoch == 0 else __import__('time').gmtime(epoch)[:6])
        info.compress_type=zipfile.ZIP_DEFLATED
        with open(os.path.join(stage,rel),'rb') as f: z.writestr(info,f.read())
PY
mkdir -p "$out/jniLibs/arm64-v8a"
cp -a "$stage/bin/python3" "$out/jniLibs/arm64-v8a/libpython3.so"
chmod 0755 "$out/jniLibs/arm64-v8a/libpython3.so"
( cd "$out" && sha256sum bootstrap-arm64-v8a.zip ) > "$out/bootstrap-arm64-v8a.zip.sha256"
cp "$stage/MANIFEST.sha256" "$out/MANIFEST.sha256"
printf 'Generated %s and %s\n' "$out/bootstrap-arm64-v8a.zip" "$out/jniLibs/arm64-v8a/libpython3.so"
