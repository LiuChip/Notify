"""Convert an XLSX workbook to a bounded, read-only Markdown preview."""

from datetime import datetime, time
import json
import os
from pathlib import Path
from string import punctuation
import sys
from xml.etree.ElementTree import ParseError
from zipfile import BadZipFile, ZipFile
from zlib import error as ZlibError

MAX_INPUT_BYTES = 16 * 1024 * 1024
MAX_ARCHIVE_BYTES = 32 * 1024 * 1024
MAX_ARCHIVE_ENTRIES = 1024
MAX_STDOUT_BYTES = 64 * 1024
MAX_SHEETS = 32
MAX_ROWS = 2000
MAX_COLUMNS = 64
MARKDOWN_ESCAPES = str.maketrans({char: "\\" + char for char in punctuation})


class ConversionError(ValueError):
    """A failure safe to report to the caller."""


def encode(result):
    return (json.dumps(result, ensure_ascii=False) + "\n").encode("utf-8")


def cell_text(value, number_format):
    if value is None:
        return ""
    if isinstance(value, datetime):
        from openpyxl.styles.numbers import is_datetime

        if value.time() == time() and is_datetime(number_format) == "date":
            return value.date().isoformat()
        return value.isoformat(sep=" ")
    if isinstance(value, (bool, int, float)):
        return str(value)
    if isinstance(value, str) and len(value) > MAX_STDOUT_BYTES:
        raise ConversionError("Spreadsheet preview exceeds the output limit")
    return " ".join(str(value).splitlines()).translate(MARKDOWN_ESCAPES)


def sheet_markdown(sheet, remaining):
    rows = []
    width = 0
    # Do not trust declared dimensions: some writers underreport populated cells.
    sheet.reset_dimensions()
    for number, row in enumerate(sheet.iter_rows(), 1):
        if number > MAX_ROWS or len(row) > MAX_COLUMNS:
            raise ConversionError("Spreadsheet exceeds the sheet dimension limit")
        cells = []
        for cell in row:
            text = cell_text(cell.value, cell.number_format)
            remaining -= len(encode(text)) - 3  # JSON string framing is not part of the preview.
            if remaining < 0:
                raise ConversionError("Spreadsheet preview exceeds the output limit")
            cells.append(text)
        while cells and not cells[-1]:
            cells.pop()
        if cells:
            width = max(width, len(cells))
            rows.append(cells)
    if not rows:
        return None

    def render(cells):
        return "| " + " | ".join(cells + [""] * (width - len(cells))) + " |"

    lines = ["## " + cell_text(sheet.title, None), "", render(rows[0]), render(["---"] * width)]
    lines.extend(render(row) for row in rows[1:])
    return "\n".join(lines)


def check_archive(stream):
    with ZipFile(stream) as archive:
        entries = archive.infolist()
        if len(entries) > MAX_ARCHIVE_ENTRIES or sum(e.file_size for e in entries) > MAX_ARCHIVE_BYTES:
            raise ConversionError("Spreadsheet exceeds the archive limit")
        if any(entry.flag_bits & 1 for entry in entries):
            raise ConversionError("Encrypted spreadsheets are not supported")
        if len({entry.filename for entry in entries}) != len(entries):
            raise ConversionError("Invalid or unsupported spreadsheet")
    stream.seek(0)


def convert(path):
    # Select the defused parser explicitly even when lxml is installed in the runtime.
    os.environ["OPENPYXL_LXML"] = "False"
    os.environ["OPENPYXL_DEFUSEDXML"] = "True"
    try:
        from defusedxml.common import DefusedXmlException
        from openpyxl import DEFUSEDXML, load_workbook
        from openpyxl.utils.exceptions import InvalidFileException
    except ImportError:
        raise ConversionError("Spreadsheet parser is unavailable") from None
    if not DEFUSEDXML:
        raise ConversionError("Spreadsheet parser is unavailable")

    blocks = []
    remaining = MAX_STDOUT_BYTES - len(encode({"ok": True, "text": "", "images": []}))
    try:
        with path.open("rb") as stream:
            if os.fstat(stream.fileno()).st_size > MAX_INPUT_BYTES:
                raise ConversionError("Spreadsheet exceeds the input size limit")
            check_archive(stream)
            workbook = load_workbook(stream, read_only=True, data_only=True, keep_links=False)
            try:
                if len(workbook.sheetnames) > MAX_SHEETS:
                    raise ConversionError("Spreadsheet exceeds the sheet count limit")
                for sheet in workbook.worksheets:
                    block = sheet_markdown(sheet, remaining)
                    if block is not None:
                        remaining -= len(encode(block)) - 3 + (4 if blocks else 0)
                        if remaining < 0:
                            raise ConversionError("Spreadsheet preview exceeds the output limit")
                        blocks.append(block)
            finally:
                workbook.close()
    except ConversionError:
        raise
    except (BadZipFile, DefusedXmlException, InvalidFileException, ParseError, ZlibError,
            OSError, ValueError, LookupError, TypeError, ArithmeticError, RuntimeError):
        raise ConversionError("Invalid or unsupported spreadsheet") from None

    if not blocks:
        raise ConversionError("Spreadsheet has no extractable cells")
    return encode({"ok": True, "text": "\n\n".join(blocks), "images": []})


if __name__ == "__main__":
    try:
        if len(sys.argv) != 3:
            raise ConversionError("Expected a spreadsheet path and an output directory")
        payload = convert(Path(sys.argv[1]))
    except ConversionError as exc:
        payload = encode({"ok": False, "error": str(exc)})
    sys.stdout.buffer.write(payload)
