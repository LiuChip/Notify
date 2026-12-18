#!/usr/bin/env python3
"""Fail if any shared library has a PT_LOAD alignment below 16 KiB."""
import re
import subprocess
import sys

readelf, *files = sys.argv[1:]
if not files:
    raise SystemExit("usage: verify_16kb.py <llvm-readelf> <shared-library>...")
failed = False
for file_name in files:
    result = subprocess.run([readelf, "-lW", file_name], check=True, capture_output=True, text=True)
    alignments = [
        int(match.group(1), 16)
        for line in result.stdout.splitlines()
        if line.split() and line.split()[0] == "LOAD"
        if (match := re.search(r"(0x[0-9a-fA-F]+)\s*$", line))
    ]
    if not alignments:
        print(f"{file_name}: no PT_LOAD segments found", file=sys.stderr)
        failed = True
        continue
    print(f"{file_name}: PT_LOAD p_align = {', '.join(hex(value) for value in alignments)}")
    if any(value < 16384 or value % 16384 for value in alignments):
        failed = True
if failed:
    raise SystemExit(1)
