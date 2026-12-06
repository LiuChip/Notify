#!/usr/bin/env bash
set -euo pipefail
usage(){ echo "Usage: $0 /absolute/payload-dir" >&2; exit 2; }
[[ $# == 1 ]] || usage
root=${1%/}; zipf="$root/bootstrap-arm64-v8a.zip"; elf="$root/jniLibs/arm64-v8a/libpython3.so"; sum="$root/bootstrap-arm64-v8a.zip.sha256"
[[ -f "$zipf" && -f "$elf" && -f "$sum" ]] || { echo "Missing payload, ELF, or checksum manifest" >&2; exit 1; }
python3 - "$zipf" "$sum" <<'PY'
import hashlib, pathlib, re, sys

archive, manifest = map(pathlib.Path, sys.argv[1:])
with manifest.open('rb') as source:
    record = source.read(128)
match = re.fullmatch(rb'([0-9a-f]{64}) [ *]bootstrap-arm64-v8a\.zip\n?', record)
if not match:
    raise SystemExit('Invalid bootstrap checksum manifest')
digest = hashlib.sha256()
with archive.open('rb') as source:
    for block in iter(lambda: source.read(1024 * 1024), b''):
        digest.update(block)
if digest.hexdigest().encode('ascii') != match[1]:
    raise SystemExit('Bootstrap archive SHA-256 mismatch')
PY
command -v llvm-readelf >/dev/null || { echo "llvm-readelf required (use NDK toolchain)" >&2; exit 2; }
llvm-readelf -h -l "$elf" > "$root/elf-report.txt"
grep -Eq 'AArch64|ARM aarch64' "$root/elf-report.txt" || { echo "ELF is not AArch64" >&2; exit 1; }
grep -Eq 'DYN|ET_DYN' "$root/elf-report.txt" || { echo "ELF is not PIE ET_DYN" >&2; exit 1; }
python3 - "$root/elf-report.txt" <<'PY'
import re, sys

with open(sys.argv[1]) as report:
    loads = [line.split() for line in report if re.match(r'^\s*LOAD\s', line)]
if not loads:
    raise SystemExit('ELF has no LOAD segments')
for fields in loads:
    raw = fields[-1]
    alignment = int(raw, 16) if re.fullmatch(r'0x[0-9a-f]+', raw, re.I) else 0
    if alignment < 0x4000 or alignment & (alignment - 1):
        raise SystemExit(f'Invalid LOAD segment alignment: {raw}')
PY
unzip -Z1 "$zipf" | grep -q '^MANIFEST.sha256$' || { echo "ZIP missing internal manifest" >&2; exit 1; }
if unzip -Z1 "$zipf" | grep -Ev '^(lib/python3(/|$)|MANIFEST.sha256$)' | grep -q .; then echo "ZIP contains non-data or native entry" >&2; exit 1; fi
python3 - "$zipf" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    library = [entry for entry in z.infolist()
               if entry.filename.startswith('lib/python3/') and not entry.is_dir()]
    if not library:
        raise SystemExit('ZIP missing standard-library data')
    for entry in library:
        with z.open(entry) as data:
            if data.read(4) == b'\x7fELF':
                raise SystemExit('ZIP contains ELF native payload: '+entry.filename)
PY
printf 'Verified Task32 payload: SHA-256, AArch64 PIE, 16KiB LOAD alignment, stdlib data.\n'
