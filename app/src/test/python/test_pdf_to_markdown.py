import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

from pypdf import PdfWriter
from pypdf.generic import DecodedStreamObject, DictionaryObject, NameObject

SCRIPT = Path(__file__).resolve().parents[2] / "main/python/tools/pdf_to_markdown.py"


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
        completed = subprocess.run([sys.executable, str(SCRIPT), str(path), str(path.parent / "images")],
                                   capture_output=True, check=True, timeout=10)
        return json.loads(completed.stdout)

    def test_preserves_page_order_and_escapes_markdown(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "two-pages.pdf"
            make_pdf(path, ["First *meeting*", "Second reminder"])
            self.assertEqual(self.convert(path), {"ok": True, "images": [],
                "text": "## Page 1\n\nFirst \\*meeting\\*\n\n## Page 2\n\nSecond reminder"})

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

    def test_rejects_oversize_preview_without_truncation(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "large.pdf"
            make_pdf(path, ["a" * 66_000])
            self.assertEqual(self.convert(path), {"ok": False, "error": "PDF preview exceeds the output limit"})


if __name__ == "__main__":
    unittest.main()
