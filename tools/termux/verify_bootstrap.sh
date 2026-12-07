#!/usr/bin/env bash
set -euo pipefail
usage(){ echo "Usage: $0 /absolute/payload-dir" >&2; exit 2; }
[[ $# == 1 ]] || usage
root=${1%/}; zipf="$root/bootstrap-arm64-v8a.zip"; elf="$root/jniLibs/arm64-v8a/libpython3.so"; sum="$root/bootstrap-arm64-v8a.zip.sha256"
[[ -f "$zipf" && -f "$elf" && -f "$sum" ]] || { echo "Missing payload, ELF, or checksum manifest" >&2; exit 1; }
python3 - "$zipf" "$sum" <<'PY'
import hashlib, pathlib, re, sys

archive, manifest = map(pathlib.Path, sys.argv[1:])
# Match BootstrapInstaller.MAX_ARCHIVE_BYTES before hashing the payload.
if archive.stat().st_size > 128 * 1024 * 1024:
    raise SystemExit('Bootstrap archive exceeds size limit')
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
llvm-readelf -h -l -d "$elf" > "$root/elf-report.txt"
grep -Eq 'AArch64|ARM aarch64' "$root/elf-report.txt" || { echo "ELF is not AArch64" >&2; exit 1; }
grep -Eq 'DYN|ET_DYN' "$root/elf-report.txt" || { echo "ELF is not PIE ET_DYN" >&2; exit 1; }
python3 - "$root/elf-report.txt" <<'PY'
from pathlib import Path
import re, sys

with open(sys.argv[1]) as report:
    lines = report.read().splitlines()
if (not any(re.match(r'^\s*INTERP\s', line) for line in lines)
        or not any(line.strip() == '[Requesting program interpreter: /system/bin/linker64]'
                   for line in lines)):
    raise SystemExit('ELF missing Android 64-bit program interpreter')
loads = [line.split() for line in lines if re.match(r'^\s*LOAD\s', line)]
if not loads:
    raise SystemExit('ELF has no LOAD segments')
for fields in loads:
    raw = fields[-1]
    alignment = int(raw, 16) if re.fullmatch(r'0x[0-9a-f]+', raw, re.I) else 0
    if alignment < 0x4000 or alignment & (alignment - 1):
        raise SystemExit(f'Invalid LOAD segment alignment: {raw}')

# Only the launcher's baseline Android NDK dependencies may be supplied by the OS.
system_libraries = {'libc.so', 'libdl.so', 'libm.so', 'liblog.so', 'libandroid.so', 'libz.so'}
native = Path(sys.argv[1]).parent / 'jniLibs/arm64-v8a'
for line in lines:
    if '(NEEDED)' not in line:
        continue
    needed = re.search(r'\(NEEDED\)\s+Shared library: \[(lib[A-Za-z0-9_.+-]+\.so)\]\s*$', line)
    if not needed:
        raise SystemExit('Unsupported launcher dependency name')
    name = needed[1]
    if name not in system_libraries:
        bundled = native / name
        if bundled.is_symlink() or not bundled.is_file():
            raise SystemExit(f'Missing launcher dependency: {name}')
PY
python3 - "$zipf" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    entries = z.infolist()
    # Match BootstrapInstaller.MAX_ENTRIES, counting the manifest and directories too.
    if len(entries) > 30_000:
        raise SystemExit('Too many bootstrap entries')
    # Match BootstrapInstaller.MAX_DATA_BYTES; directory entries are not extracted as files.
    if sum(entry.file_size for entry in entries if not entry.is_dir()) > 256 * 1024 * 1024:
        raise SystemExit('Bootstrap expanded data exceeds size limit')
    seen = set()
    for entry in entries:
        name = entry.filename.removesuffix('/')
        allowed = (name == 'MANIFEST.sha256' and not entry.is_dir()
                   or name.startswith('lib/python3/')
                   or entry.is_dir() and name in ('lib', 'lib/python3'))
        if (not allowed or name in seen
                or any(part in ('', '.', '..') for part in name.split('/'))
                or any(ch == '\\' or ord(ch) < 32 or 127 <= ord(ch) <= 159
                       for ch in entry.orig_filename)):
            raise SystemExit('Unsupported bootstrap entry')
        seen.add(name)
    if 'MANIFEST.sha256' not in seen:
        raise SystemExit('ZIP missing internal manifest')
    library = [entry for entry in entries
               if entry.filename.startswith('lib/python3/') and not entry.is_dir()]
    if not library:
        raise SystemExit('ZIP missing standard-library data')
    if not any(entry.filename == 'lib/python3/python314.zip' for entry in library):
        raise SystemExit('ZIP missing runtime standard-library archive: lib/python3/python314.zip')
    for entry in entries:
        if entry.is_dir():
            continue
        try:
            with z.open(entry) as data:
                if data.read(4) == b'\x7fELF':
                    raise SystemExit('ZIP contains ELF native payload: '+entry.filename)
                while data.read(1024 * 1024):
                    pass  # Reading to EOF checks the member CRC.
        except zipfile.BadZipFile:
            raise SystemExit('Corrupt bootstrap ZIP member: '+entry.filename)
PY
printf 'Verified Task32 payload: SHA-256, AArch64 PIE, 16KiB LOAD alignment, stdlib data.\n'
