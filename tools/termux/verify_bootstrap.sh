#!/usr/bin/env bash
set -euo pipefail
usage(){ echo "Usage: $0 /absolute/payload-dir" >&2; exit 2; }
[[ $# == 1 ]] || usage
root=${1%/}; zipf="$root/bootstrap-arm64-v8a.zip"; sum="$root/bootstrap-arm64-v8a.zip.sha256"
[[ -f "$zipf" && -f "$sum" ]] || { echo "Missing payload or checksum manifest" >&2; exit 1; }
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
LC_ALL=C python3 - "$root" <<'PY'
from pathlib import Path
import re, subprocess, sys

root = Path(sys.argv[1])
jni = root / 'jniLibs'
native = jni / 'arm64-v8a'
launcher = native / 'libpython3.so'
library_name = r'lib[A-Za-z0-9_.+-]+\.so'

def unsupported_path(path):
    raise SystemExit(f'Unsupported native payload path: {path.relative_to(root)}')

for directory in (jni, native):
    if directory.is_symlink() or not directory.is_dir():
        unsupported_path(directory)
for entry in sorted(jni.iterdir()):
    if entry != native:
        unsupported_path(entry)
artifacts = sorted(native.iterdir())
for artifact in artifacts:
    if (artifact.is_symlink() or not artifact.is_file()
            or not re.fullmatch(library_name, artifact.name)):
        unsupported_path(artifact)
if launcher not in artifacts:
    raise SystemExit(f'Missing launcher ELF: {launcher.relative_to(root)}')

def verify_elf(artifact):
    try:
        report = subprocess.check_output(['llvm-readelf', '-W', '-h', '-l', '-d', str(artifact)])
    except (OSError, subprocess.CalledProcessError):
        raise SystemExit(f'{artifact.name}: llvm-readelf failed')
    if artifact == launcher:
        (root / 'elf-report.txt').write_bytes(report)
    lines = report.decode('utf-8', errors='replace').splitlines()
    if not any(re.fullmatch(r'\s*Machine:\s*(AArch64|ARM aarch64)\s*', line) for line in lines):
        raise SystemExit(f'{artifact.name}: ELF is not AArch64')
    if not any(re.fullmatch(r'\s*Type:\s*(DYN|ET_DYN)(?:\s+\([^)]*\))?\s*', line) for line in lines):
        raise SystemExit(f'{artifact.name}: ELF is not ET_DYN')

    interp_segments = [line for line in lines if re.match(r'^\s*INTERP\s', line)]
    interpreters = [line.strip() for line in lines if '[Requesting program interpreter:' in line]
    if artifact == launcher:
        if (len(interp_segments) != 1
                or interpreters != ['[Requesting program interpreter: /system/bin/linker64]']):
            raise SystemExit(f'{artifact.name}: ELF missing Android 64-bit program interpreter')
    elif interp_segments or interpreters:
        raise SystemExit(f'{artifact.name}: Unexpected program interpreter')

    loads = [line.split() for line in lines if re.match(r'^\s*LOAD\s', line)]
    if not loads:
        raise SystemExit(f'{artifact.name}: ELF has no LOAD segments')
    for fields in loads:
        raw = fields[-1]
        alignment = int(raw, 16) if re.fullmatch(r'0x[0-9a-f]+', raw, re.I) else 0
        if alignment < 0x4000 or alignment & (alignment - 1):
            raise SystemExit(f'{artifact.name}: Invalid LOAD segment alignment: {raw}')
    return lines

# Every DT_NEEDED edge must resolve to a packaged file or a baseline Android library.
system_libraries = {'libc.so', 'libdl.so', 'libm.so', 'liblog.so', 'libandroid.so', 'libz.so'}
allowed_dependencies = system_libraries | {artifact.name for artifact in artifacts}
needed_tag = r'\s*0x[0-9a-fA-F]+\s+\(NEEDED\)'
for artifact in [launcher, *(path for path in artifacts if path != launcher)]:
    dependency = 'launcher dependency' if artifact == launcher else 'dependency'
    for line in verify_elf(artifact):
        if not re.match(needed_tag, line):
            continue
        needed = re.fullmatch(rf'{needed_tag}\s+Shared library: \[({library_name})\]\s*', line)
        if not needed:
            raise SystemExit(f'{artifact.name}: Unsupported {dependency} name')
        if needed[1] not in allowed_dependencies:
            raise SystemExit(f'{artifact.name}: Missing {dependency}: {needed[1]}')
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
