"""Convert DOCX body content to Markdown; emit one JSON result on stdout."""

import json
import os
from pathlib import Path
import posixpath
import re
from string import punctuation
import sys
from urllib.parse import unquote, urlsplit
from xml.etree import ElementTree as ET
from zipfile import BadZipFile, ZIP_DEFLATED, ZIP_STORED, ZipFile
import zlib

MIB = 1024 * 1024
MAX_ARCHIVE_BYTES = 16 * MIB
MAX_EXPANDED_BYTES = 64 * MIB
MAX_MEMBERS = 2048
MAX_XML_BYTES = 2 * MIB
MAX_IMAGE_BYTES = 8 * MIB
MAX_STDOUT_BYTES = 64 * 1024


class ConversionError(ValueError):
    """A failure safe to report directly to the caller."""


def check_members(archive):
    members = archive.infolist()
    if len(members) > MAX_MEMBERS or sum(part.file_size for part in members) > MAX_EXPANDED_BYTES:
        raise ConversionError("DOCX archive exceeds resource limits")
    if len({part.filename for part in members}) != len(members):
        raise ValueError("Duplicate DOCX archive member")
    for part in members:
        if part.flag_bits & 1 or part.compress_type not in (ZIP_STORED, ZIP_DEFLATED):
            raise ValueError("Encrypted or unsupported DOCX archive member")


def read_part(archive, name, limit):
    part = archive.getinfo(name)
    if part.is_dir() or part.file_size > limit:
        raise ConversionError("DOCX part exceeds resource limits or is not a file")
    with archive.open(part) as stream:
        data = stream.read(limit + 1)
    if len(data) > limit:
        raise ConversionError("DOCX part exceeds resource limits")
    if len(data) != part.file_size:
        raise ValueError("Incomplete DOCX part")
    return data


class NoDoctype(ET.TreeBuilder):
    def doctype(self, name, pubid, system):
        raise ValueError("DOCTYPE is not allowed in a DOCX part")


def read_xml(archive, name):
    return ET.fromstring(read_part(archive, name, MAX_XML_BYTES), parser=ET.XMLParser(target=NoDoctype()))

W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
A = "{http://schemas.openxmlformats.org/drawingml/2006/main}"
WP = "{http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing}"
RELS = "{http://schemas.openxmlformats.org/package/2006/relationships}"
TYPES = "{http://schemas.openxmlformats.org/package/2006/content-types}"
DOCX_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"
IMAGE_EXTENSIONS = {".png", ".jpg", ".jpeg", ".gif", ".bmp", ".webp", ".tif", ".tiff"}


def relationship_target(part, target):
    uri = urlsplit(target)
    path = unquote(uri.path, errors="strict")
    if uri.scheme or uri.netloc or uri.query or uri.fragment or not path or "\\" in path or "\0" in path:
        raise ValueError("Invalid DOCX relationship target")
    joined = path[1:] if path.startswith("/") else posixpath.join(posixpath.dirname(part), path)
    normalized = posixpath.normpath(joined)
    if normalized in (".", "..") or normalized.startswith(("/", "../")):
        raise ValueError("Invalid DOCX relationship target")
    return normalized


def relationships(archive, name):
    root = read_xml(archive, name)
    if root.tag != RELS + "Relationships":
        raise ValueError("Invalid DOCX relationships")
    return root.findall(RELS + "Relationship")


def main_part(archive):
    candidates = [rel for rel in relationships(archive, "_rels/.rels")
                  if rel.get("Type") == R + "/officeDocument"]
    if len(candidates) != 1 or candidates[0].get("TargetMode", "Internal") != "Internal":
        raise ValueError("Invalid DOCX main relationship")
    part = relationship_target("", candidates[0].attrib["Target"])
    types = read_xml(archive, "[Content_Types].xml")
    if types.tag != TYPES + "Types" or not any(
        item.get("PartName") == "/" + part and item.get("ContentType") == DOCX_TYPE
        for item in types.findall(TYPES + "Override")
    ):
        raise ValueError("Invalid DOCX content type")
    return part


MARKDOWN_ESCAPES = str.maketrans({char: "\\" + char for char in punctuation})


def literal(text):
    # CommonMark backslash-escapes ASCII punctuation. Only source text and alt text
    # pass through here, never the heading, table or image syntax we generate.
    return text.translate(MARKDOWN_ESCAPES)


class Images:
    def __init__(self, archive, document_part):
        self.document_part = document_part
        self.parts = {}
        self.files = {}
        folder, name = posixpath.split(document_part)
        rels = posixpath.join(folder, "_rels", name + ".rels")
        if rels in archive.namelist():
            self.parts = {rel.attrib["Id"]: rel for rel in relationships(archive, rels)
                          if rel.get("Type") == R + "/image"}

    def markdown(self, drawing):
        drawings = drawing.iter(W + "drawing")
        next(drawings)  # the root of this subtree
        if next(drawings, None) is not None:
            raise ConversionError("DOCX nested drawings are not supported")
        properties = next(drawing.iter(WP + "docPr"), None)
        alt = properties.get("descr", "") if properties is not None else ""
        alt = re.sub(r"\s+", " ", alt).strip() or "Image"
        alt = literal(alt)
        for blip in drawing.iter(A + "blip"):
            embed = blip.get(f"{{{R}}}embed")
            if embed is None:
                continue
            rel = self.parts[embed]
            if rel.get("TargetMode") == "External":
                continue
            part = relationship_target(self.document_part, rel.attrib["Target"])
            suffix = posixpath.splitext(part)[1].lower()
            if suffix not in IMAGE_EXTENSIONS:
                yield f"[Unsupported image: {alt}]"
                continue
            if part not in self.files:
                self.files[part] = f"image-{len(self.files) + 1}{suffix}"
            yield f"![{alt}]({self.files[part]})"

    def write(self, archive, output):
        if not self.files:
            return
        output.mkdir(parents=True, exist_ok=True)
        # Open the caller's directory once; generated basenames never follow existing links.
        directory = os.open(output, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        created = []
        try:
            for part, name in self.files.items():
                data = read_part(archive, part, MAX_IMAGE_BYTES)
                fd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600, dir_fd=directory)
                created.append(name)
                with os.fdopen(fd, "wb") as image:
                    image.write(data)
        except Exception:
            for name in created:
                os.unlink(name, dir_fd=directory)
            raise
        finally:
            os.close(directory)


class PreviewBudget:
    def __init__(self, remaining):
        self.remaining = remaining

    def spend(self, size):
        if size > self.remaining:
            raise ConversionError("DOCX preview exceeds the output limit")
        self.remaining -= size

    def text(self, value):
        self.spend(len(value.encode("utf-8")))


def paragraph(node, images, limit):
    budget = PreviewBudget(limit)
    pieces = []

    def add(text):
        budget.text(text)
        pieces.append(text)

    for child in node.iter():
        if child.tag == W + "t":
            add(literal(child.text or ""))
        elif child.tag == W + "drawing":
            for reference in images.markdown(child):
                add(reference)
        elif child.tag == W + "tab":
            add("\t")
        elif child.tag in (W + "br", W + "cr"):
            add("\n")
    text = "".join(pieces).strip()
    style = node.find(f"{W}pPr/{W}pStyle")
    heading = re.fullmatch(r"Heading\s*([1-9])", style.get(W + "val", ""), re.I) if style is not None else None
    if text and heading:
        prefix = "#" * min(int(heading[1]), 6) + " "
        budget.text(prefix)
        text = prefix + text
    return text


def block_children(node):
    """Yield children in order, opening only the visible contents of Word controls."""
    stack = [iter(node)]
    while stack:
        child = next(stack[-1], None)
        if child is None:
            stack.pop()
        elif child.tag == W + "sdt":
            content = child.find(W + "sdtContent")
            if content is not None:
                stack.append(iter(content))
        else:
            yield child


def table(node, images, limit):
    budget = PreviewBudget(limit)
    rows = []
    for row in block_children(node):
        if row.tag != W + "tr":
            continue
        for name in ("gridBefore", "gridAfter"):
            omitted = row.find(f"{W}trPr/{W}{name}")
            if omitted is not None and omitted.get(W + "val") != "0":
                raise ConversionError("DOCX table geometry with omitted columns is not supported")
        cells = []
        budget.spend(2)  # row delimiters; charge remaining formatting once the width is known
        for cell in block_children(row):
            if cell.tag != W + "tc":
                continue
            span = cell.find(f"{W}tcPr/{W}gridSpan")
            if ((span is not None and span.get(W + "val") != "1")
                    or cell.find(f"{W}tcPr/{W}hMerge") is not None
                    or cell.find(f"{W}tcPr/{W}vMerge") is not None):
                raise ConversionError("DOCX table geometry with merged cells is not supported")
            budget.spend(3)  # column delimiters
            pieces = []
            for p in block_children(cell):
                if p.tag == W + "tbl":
                    raise ConversionError("DOCX nested tables are not supported")
                if p.tag != W + "p":
                    continue
                if pieces:
                    budget.spend(4)  # <br>
                text = paragraph(p, images, budget.remaining).replace("\n", "<br>")
                budget.text(text)
                pieces.append(text)
            cells.append("<br>".join(pieces))
        rows.append(cells)
    width = max(map(len, rows), default=0)
    if not width:
        return ""
    # Account for the header separator and every missing cell before allocating padding.
    budget.spend((6 * width + 2) + 3 * sum(width - len(row) for row in rows))
    rows.insert(1, ["---"] * width)
    return "\n".join("| " + " | ".join(row + [""] * (width - len(row))) + " |" for row in rows)


def convert(source, output):
    with source.open("rb") as file:
        info = os.fstat(file.fileno())
        if info.st_size > MAX_ARCHIVE_BYTES:
            raise ConversionError("DOCX input exceeds resource limits")
        with ZipFile(file) as archive:
            return convert_archive(archive, output)


def convert_archive(archive, output):
    check_members(archive)
    part = main_part(archive)
    document = read_xml(archive, part)
    body = document.find(W + "body")
    if document.tag != W + "document" or body is None:
        raise ValueError("Invalid DOCX main document")
    images = Images(archive, part)
    budget = PreviewBudget(MAX_STDOUT_BYTES)
    blocks = []
    for node in block_children(body):
        if node.tag not in (W + "p", W + "tbl"):
            continue
        render = paragraph if node.tag == W + "p" else table
        text = render(node, images, budget.remaining)
        if text:
            if blocks:
                budget.spend(2)  # blank line between body blocks
            budget.text(text)
            blocks.append(text)
    payload = encode({"ok": True, "text": "\n\n".join(filter(None, blocks)),
                      "images": list(images.files.values())})
    if len(payload) > MAX_STDOUT_BYTES:
        raise ConversionError("DOCX preview exceeds the output limit")
    images.write(archive, output)
    return payload


def encode(result):
    return (json.dumps(result, ensure_ascii=False) + "\n").encode("utf-8")


def main():
    try:
        if len(sys.argv) != 3:
            raise ConversionError("Expected an input DOCX path and an output directory")
        payload = convert(Path(sys.argv[1]), Path(sys.argv[2]))
    except ConversionError as exc:
        payload = encode({"ok": False, "error": str(exc)})
    except (BadZipFile, ET.ParseError, KeyError, LookupError, RuntimeError, ValueError, zlib.error):
        payload = encode({"ok": False, "error": "Invalid, encrypted or unsupported DOCX"})
    except OSError:
        payload = encode({"ok": False, "error": "Could not read the DOCX or write its images"})
    sys.stdout.buffer.write(payload)


if __name__ == "__main__":
    main()
