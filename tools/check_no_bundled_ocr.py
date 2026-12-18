"""Check the default Android APK for the former bundled Tesseract payload."""

import argparse
import re
import sys
from zipfile import BadZipFile, ZipFile


# Match source, legacy bytecode and tagged __pycache__ files.
OCR_SCRIPT = re.compile(r"image_ocr(?:\.pyc?|\.[a-z0-9_-]+(?:\.opt-[0-9]+)?\.pyc)")
# Match the former native engine and its Leptonica dependency, including
# versioned shared libraries and Android-packaged executable wrappers.
NATIVE_OCR = re.compile(r"(?:lib)?(?:tesseract|leptonica|lept)(?:[-_.].*)?")


def is_ocr_member(path):
    if path.endswith("/"):
        return False
    parts = path.lower().split("/")
    name = parts[-1]
    return (
        OCR_SCRIPT.fullmatch(name) is not None
        or name.endswith(".traineddata")
        or "tessdata" in parts[:-1]
        or NATIVE_OCR.fullmatch(name) is not None
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", help="path to the assembled default app APK")
    args = parser.parse_args()

    try:
        with ZipFile(args.apk) as apk:
            entries = set(apk.namelist())
    except (OSError, BadZipFile) as error:
        parser.exit(2, f"Cannot inspect APK {args.apk}: {error}\n")
    if not {"AndroidManifest.xml", "classes.dex"} <= entries:
        parser.exit(2, f"Not an Android application APK: {args.apk}\n")

    matches = sorted(entry for entry in entries if is_ocr_member(entry))
    if matches:
        print(f"Bundled OCR entries in {args.apk}:", file=sys.stderr)
        for entry in matches:
            print(f"  {entry}", file=sys.stderr)
        return 1
    print(f"No bundled OCR entries in {args.apk}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
