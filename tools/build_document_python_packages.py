#!/usr/bin/env python3
"""Build the deterministic pure-Python document dependency archive for the APK."""
import argparse
from pathlib import Path
import zipfile

PINNED = {
    "pypdf-7.1.0.dist-info": "pypdf",
    "openpyxl-3.1.5.dist-info": "openpyxl",
    "et_xmlfile-2.0.0.dist-info": "et_xmlfile",
    "defusedxml-0.7.1.dist-info": "defusedxml",
}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("site_packages", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    root = args.site_packages.resolve(strict=True)
    for directory, package in PINNED.items():
        metadata = root / directory / "METADATA"
        if not metadata.is_file() or f"Name: {package}\n" not in metadata.read_text(errors="strict"):
            raise SystemExit(f"Missing pinned package metadata: {metadata}")
    files = sorted(
        path for path in root.rglob("*")
        if path.is_file() and "__pycache__" not in path.parts and path.suffix != ".pyc"
    )
    if not files:
        raise SystemExit("No package files found")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(args.output, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for path in files:
            relative = path.relative_to(root).as_posix()
            if path.suffix in {".so", ".dylib", ".dll", ".pyd"}:
                raise SystemExit(f"Native module is not permitted in this pure-Python archive: {relative}")
            entry = zipfile.ZipInfo(relative, date_time=(1980, 1, 1, 0, 0, 0))
            entry.compress_type = zipfile.ZIP_DEFLATED
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, path.read_bytes(), compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)


if __name__ == "__main__":
    main()
