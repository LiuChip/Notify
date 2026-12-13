"""Extract bounded, page-aware PDF chunks into a private output directory."""

import hashlib
import json
import os
from pathlib import Path
from string import punctuation
import sys

MAX_INPUT_BYTES = 16 * 1024 * 1024
MAX_CHUNK_BYTES = 48 * 1024
MAX_MANIFEST_BYTES = 16 * 1024
MAX_PAGES = 100
MAX_CHUNKS = 100
MARKDOWN_ESCAPES = str.maketrans({char: "\\" + char for char in punctuation})


class ConversionError(ValueError):
    """A failure safe to report to the caller."""


def encode(result):
    return (json.dumps(result, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8")


def write_staged(output, pages):
    output = Path(output)
    if not output.is_dir() or output.is_symlink():
        raise ConversionError("Invalid output directory")
    chunks = []
    pending = []
    pending_start = None

    def flush():
        nonlocal pending, pending_start
        if not pending:
            return
        index = len(chunks) + 1
        name = f"chunk-{index:04d}.json"
        payload = encode({"pages": pending})
        if len(payload) > MAX_CHUNK_BYTES:
            raise ConversionError("PDF chunk exceeds the output limit")
        path = output / name
        with path.open("xb") as stream:
            stream.write(payload)
        chunks.append({"index": index, "startPage": pending_start,
                       "endPage": pending[-1]["number"], "file": name,
                       "bytes": len(payload), "sha256": hashlib.sha256(payload).hexdigest()})
        if len(chunks) > MAX_CHUNKS:
            raise ConversionError("PDF exceeds the chunk limit")
        pending, pending_start = [], None

    for page in pages:
        candidate = pending + [page]
        if len(encode({"pages": candidate})) > MAX_CHUNK_BYTES:
            flush()
            pending_start = page["number"]
            pending = [page]
            if len(encode({"pages": pending})) > MAX_CHUNK_BYTES:
                raise ConversionError("PDF chunk exceeds the output limit")
        else:
            if not pending:
                pending_start = page["number"]
            pending = candidate
    flush()
    manifest = encode({"version": 1, "pages": pages[-1]["number"], "chunks": chunks})
    if len(manifest) > MAX_MANIFEST_BYTES:
        raise ConversionError("PDF manifest exceeds the output limit")
    with (output / "manifest.json").open("xb") as stream:
        stream.write(manifest)
    return encode({"ok": True, "manifest": "manifest.json"})


def convert(path, output):
    try:
        from pypdf import PdfReader
        from pypdf.errors import PyPdfError
    except ImportError:
        raise ConversionError("PDF parser is unavailable") from None
    pages = []
    try:
        with path.open("rb") as stream:
            if os.fstat(stream.fileno()).st_size > MAX_INPUT_BYTES:
                raise ConversionError("PDF exceeds the input size limit")
            reader = PdfReader(stream, strict=True, xref_stream_maximum_entries=100_000)
            if reader.is_encrypted:
                raise ConversionError("Encrypted PDFs are not supported")
            if len(reader.pages) > MAX_PAGES:
                raise ConversionError("PDF exceeds the page limit")
            for number, page in enumerate(reader.pages, 1):
                text = page.extract_text().strip()
                pages.append({"number": number, "text": text.translate(MARKDOWN_ESCAPES)})
    except ConversionError:
        raise
    except OSError:
        raise ConversionError("Could not read the PDF") from None
    except (PyPdfError, ValueError, LookupError, TypeError, ArithmeticError, RecursionError):
        raise ConversionError("Invalid or unsupported PDF") from None
    if not any(page["text"] for page in pages):
        raise ConversionError("PDF has no extractable text")
    return write_staged(output, pages)


def main():
    try:
        if len(sys.argv) != 3:
            raise ConversionError("Expected an input PDF path and an output directory")
        payload = convert(Path(sys.argv[1]), Path(sys.argv[2]))
    except ConversionError as exc:
        payload = encode({"ok": False, "error": str(exc)})
    sys.stdout.buffer.write(payload)


if __name__ == "__main__":
    main()
