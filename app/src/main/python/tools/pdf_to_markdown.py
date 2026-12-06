"""Extract text from a PDF into a page-ordered Markdown preview."""

import json
import os
from pathlib import Path
from string import punctuation
import sys

MAX_INPUT_BYTES = 16 * 1024 * 1024
MAX_STDOUT_BYTES = 64 * 1024
MAX_PAGES = 100
MARKDOWN_ESCAPES = str.maketrans({char: "\\" + char for char in punctuation})


class ConversionError(ValueError):
    """A failure safe to report to the caller."""


def encode(result):
    return (json.dumps(result, ensure_ascii=False) + "\n").encode("utf-8")


def convert(path):
    try:
        from pypdf import PdfReader
        from pypdf.errors import PyPdfError
    except ImportError:
        raise ConversionError("PDF parser is unavailable") from None

    blocks = []
    remaining = MAX_STDOUT_BYTES - len(encode({"ok": True, "text": "", "images": []}))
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
                if not text:
                    continue
                block = f"## Page {number}\n\n{text.translate(MARKDOWN_ESCAPES)}"
                # Budget the encoded preview, including JSON escapes and page separators.
                remaining -= len(encode(block)) - 3
                if blocks:
                    remaining -= 4  # JSON representation of two newline characters
                if remaining < 0:
                    raise ConversionError("PDF preview exceeds the output limit")
                blocks.append(block)
    except ConversionError:
        raise
    except OSError:
        raise ConversionError("Could not read the PDF") from None
    except (PyPdfError, ValueError, LookupError, TypeError, ArithmeticError, RecursionError):
        raise ConversionError("Invalid or unsupported PDF") from None

    if not blocks:
        raise ConversionError("PDF has no extractable text")
    return encode({"ok": True, "text": "\n\n".join(blocks), "images": []})


def main():
    try:
        if len(sys.argv) != 3:
            raise ConversionError("Expected an input PDF path and an output directory")
        payload = convert(Path(sys.argv[1]))
    except ConversionError as exc:
        payload = encode({"ok": False, "error": str(exc)})
    sys.stdout.buffer.write(payload)


if __name__ == "__main__":
    main()
