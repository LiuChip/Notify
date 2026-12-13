import hashlib
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

from pypdf import PdfWriter
from pypdf.generic import DecodedStreamObject, DictionaryObject, NameObject

SCRIPT = Path(__file__).resolve().parents[2] / "debug/python/tools/pdf_to_markdown.py"


def make_pdf(path, pages, password=None):
    writer = PdfWriter()
    for text in pages:
        page = writer.add_blank_page(width=300, height=400)
        if text:
            name = NameObject
            font = DictionaryObject({name("/Type"): name("/Font"), name("/Subtype"): name("/Type1"),
                                     name("/BaseFont"): name("/Helvetica")})
            page[name("/Resources")] = DictionaryObject({name("/Font"): DictionaryObject({name("/F1"): font})})
            stream = DecodedStreamObject()
            stream.set_data(f"BT /F1 12 Tf 10 300 Td ({text}) Tj ET".encode("ascii"))
            page.replace_contents(stream)
    if password:
        writer.encrypt(password, algorithm="RC4-128")
    writer.write(path)


class PdfToMarkdownTest(unittest.TestCase):
    def convert(self, path):
        output = path.parent / "output"
        output.mkdir(exist_ok=True)
        completed = subprocess.run([sys.executable, str(SCRIPT), str(path), str(output)],
                                   capture_output=True, check=True, timeout=10)
        return json.loads(completed.stdout)

    def test_stages_bounded_page_chunks_and_manifest(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "two-pages.pdf"
            output = Path(directory) / "output"
            output.mkdir()
            make_pdf(path, ["First *meeting*", "Second reminder"])
            result = self.convert(path)
            self.assertEqual(result, {"ok": True, "manifest": "manifest.json"})
            manifest = json.loads((output / "manifest.json").read_text())
            self.assertEqual(manifest["version"], 1)
            self.assertEqual(manifest["pages"], 2)
            self.assertEqual(manifest["chunks"][0]["index"], 1)
            self.assertEqual((manifest["chunks"][0]["startPage"], manifest["chunks"][0]["endPage"]), (1, 2))
            self.assertEqual(manifest["chunks"][0]["file"], "chunk-0001.json")
            chunk_bytes = (output / "chunk-0001.json").read_bytes()
            self.assertEqual(manifest["chunks"][0]["bytes"], len(chunk_bytes))
            self.assertEqual(manifest["chunks"][0]["sha256"], hashlib.sha256(chunk_bytes).hexdigest())
            self.assertEqual(json.loads(chunk_bytes), {"pages": [
                {"number": 1, "text": "First \\*meeting\\*"},
                {"number": 2, "text": "Second reminder"},
            ]})

    def test_rejects_encrypted_pdf(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "encrypted.pdf"
            make_pdf(path, ["Protected text"], password="test-password")
            self.assertEqual(self.convert(path), {"ok": False, "error": "Encrypted PDFs are not supported"})

    def test_rejects_corrupt_pdf(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "corrupt.pdf"
            path.write_bytes(b"%PDF-1.7\ncorrupt")
            self.assertFalse(self.convert(path)["ok"])

    def test_rejects_pdf_without_extractable_text(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "blank.pdf"
            make_pdf(path, [None])
            self.assertEqual(self.convert(path), {"ok": False, "error": "PDF has no extractable text"})

    def test_rejects_oversize_chunk_without_truncation(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "large.pdf"
            output = Path(directory) / "output"
            output.mkdir()
            make_pdf(path, ["a" * 66_000])
            self.assertEqual(self.convert(path), {"ok": False, "error": "PDF chunk exceeds the output limit"})
            self.assertEqual(list(output.iterdir()), [])


if __name__ == "__main__":
    unittest.main()
