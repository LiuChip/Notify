"""Recognize a local image using packaged Tesseract, without network access.

Usage: image_ocr.py IMAGE UNUSED_OUTPUT_DIR TESSERACT TESSDATA_DIR
The app stages IMAGE locally and supplies the last two paths from its verified runtime;
they must not come from user input. OCR only returns text for preview.

Android engine target: Termux Tesseract 5.5.5, native PIE in the APK.
Termux source SHA-256: b02cf6f37cfc95be5bf7e4b2d39e51997b1ac41f7beb4e2bd16777bb67561c79.
Models: tesseract-ocr/tessdata_fast tag 4.1.0, installed by the app.
The Android launcher must terminate the Python/Tesseract process tree on cancel;
killing only the direct Python child bypasses its Tesseract cleanup.
"""

import hashlib
import json
import os
from pathlib import Path
import select
import stat
import subprocess
import sys
import time


MODEL_SHA256 = {
    "chi_sim.traineddata": "a5fcb6f0db1e1d6d8522f39db4e848f05984669172e584e8d76b6b3141e1f730",
    "eng.traineddata": "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2",
}
UNAVAILABLE = "OCR engine or model is unavailable"
FAILED = "Could not recognize the image"
OUTPUT_LIMIT = "OCR preview exceeds the output limit"
MAX_INPUT_BYTES = 16 * 1024 * 1024
MAX_STDOUT_BYTES = 64 * 1024
# Leave time for the outer Python runner (90 seconds) to collect the result.
ENGINE_TIMEOUT_SECONDS = 80


class RecognitionError(ValueError):
    """A failure safe to show in the OCR preview flow."""


def recognize(image, executable, tessdata):
    if not executable.is_absolute() or not tessdata.is_absolute():
        raise RecognitionError(UNAVAILABLE)
    try:
        for name, expected in MODEL_SHA256.items():
            with (tessdata / name).open("rb") as stream:
                if hashlib.file_digest(stream, "sha256").hexdigest() != expected:
                    raise RecognitionError(UNAVAILABLE)
    except OSError:
        raise RecognitionError(UNAVAILABLE) from None
    try:
        fd = os.open(image, os.O_RDONLY | os.O_NONBLOCK)
    except OSError:
        raise RecognitionError(FAILED) from None
    with os.fdopen(fd, "rb") as stream:
        metadata = os.fstat(stream.fileno())
        if not stat.S_ISREG(metadata.st_mode):
            raise RecognitionError(FAILED)
        if metadata.st_size > MAX_INPUT_BYTES:
            raise RecognitionError("Image exceeds the input size limit")
        args = [str(executable), "stdin", "stdout", "--tessdata-dir", str(tessdata),
                "-l", "chi_sim+eng", "--oem", "1", "--psm", "6"]
        try:
            child = subprocess.Popen(args, stdin=stream, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        except OSError:
            raise RecognitionError(UNAVAILABLE) from None
        with child:
            try:
                output = read_output(child)
                return output.decode("utf-8").strip()
            except (OSError, UnicodeDecodeError):
                raise RecognitionError(FAILED) from None
            finally:
                if child.poll() is None:
                    child.kill()


def read_output(child):
    deadline = time.monotonic() + ENGINE_TIMEOUT_SECONDS
    output = bytearray()
    while True:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise RecognitionError("OCR timed out")
        ready, _, _ = select.select([child.stdout], [], [], remaining)
        if not ready:
            raise RecognitionError("OCR timed out")
        chunk = os.read(child.stdout.fileno(), min(4096, MAX_STDOUT_BYTES + 1 - len(output)))
        if not chunk:
            break
        output.extend(chunk)
        if len(output) > MAX_STDOUT_BYTES:
            raise RecognitionError(OUTPUT_LIMIT)
    try:
        if child.wait(timeout=max(0, deadline - time.monotonic())) != 0:
            raise RecognitionError(FAILED)
    except subprocess.TimeoutExpired:
        raise RecognitionError("OCR timed out") from None
    return output


def encode(result):
    return (json.dumps(result, ensure_ascii=False) + "\n").encode("utf-8")


def main():
    try:
        if len(sys.argv) != 5:
            raise RecognitionError("Expected an input image, output directory, OCR engine and model directory")
        image, _, executable, tessdata = map(Path, sys.argv[1:])
        text = recognize(image, executable, tessdata)
        payload = encode({"ok": True, "text": text, "images": []})
        if len(payload) > MAX_STDOUT_BYTES:
            raise RecognitionError(OUTPUT_LIMIT)
    except RecognitionError as exc:
        payload = encode({"ok": False, "error": str(exc)})
    sys.stdout.buffer.write(payload)


if __name__ == "__main__":
    main()
