from base64 import b64decode
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZIP_DEFLATED, ZipFile


SCRIPT = Path(__file__).resolve().parents[2] / "main/python/tools/docx_to_markdown.py"
W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
A = "http://schemas.openxmlformats.org/drawingml/2006/main"
WP = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
RELS = "http://schemas.openxmlformats.org/package/2006/relationships"
TYPES = "http://schemas.openxmlformats.org/package/2006/content-types"


def paragraph(text):
    return f"<w:p><w:r><w:t>{text}</w:t></w:r></w:p>"


def package(body):
    return {
        "[Content_Types].xml": (
            f'<Types xmlns="{TYPES}">'
            '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
            '<Default Extension="png" ContentType="image/png"/>'
            '<Override PartName="/word/document.xml" '
            'ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
            '</Types>'
        ),
        "_rels/.rels": (
            f'<Relationships xmlns="{RELS}"><Relationship Id="main" '
            f'Type="{R}/officeDocument" Target="word/document.xml"/></Relationships>'
        ),
        "word/document.xml": (
            f'<w:document xmlns:w="{W}" xmlns:r="{R}" xmlns:a="{A}" xmlns:wp="{WP}">'
            f"<w:body>{body}</w:body></w:document>"
        ),
    }


class DocxConversionTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.source = self.root / "input document.docx"
        self.output = self.root / "private output"

    def write_package(self, parts):
        with ZipFile(self.source, "w", ZIP_DEFLATED) as archive:
            for name, value in parts.items():
                archive.writestr(name, value)

    def run_cli(self, *args):
        result = subprocess.run(
            [sys.executable, str(SCRIPT), *map(str, args)],
            capture_output=True,
            timeout=10,
        )
        self.assertEqual(result.returncode, 0, result.stderr.decode())
        self.assertEqual(result.stderr, b"")
        self.assertEqual(len(result.stdout.splitlines()), 1)
        return json.loads(result.stdout)

    def convert(self):
        return self.run_cli(self.source, self.output)

    def test_heading_paragraphs_and_table_keep_body_order(self):
        heading = ('<w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr>'
                   '<w:r><w:t>Agenda</w:t></w:r></w:p>')
        rows = [(("Day",), ("Task",)), (("Mon",), ("A | B", "More"))]
        table = "<w:tbl>" + "".join(
            "<w:tr>" + "".join(
                "<w:tc>" + "".join(map(paragraph, cell)) + "</w:tc>" for cell in row
            ) + "</w:tr>" for row in rows
        ) + "</w:tbl>"
        self.write_package(package(heading + paragraph("\u65e5\u7a0b") + table + paragraph("After")))
        self.assertEqual(self.convert(), {
            "ok": True,
            "text": "## Agenda\n\n\u65e5\u7a0b\n\n| Day | Task |\n| --- | --- |\n| Mon | A \\| B<br>More |\n\nAfter",
            "images": [],
        })

    def test_inline_image_position_and_controlled_output_name(self):
        image = (
            '<w:r><w:drawing><wp:inline><wp:docPr id="1" name="picture" descr="Proof"/>'
            '<a:graphic><a:graphicData><a:blip r:embed="image"/></a:graphicData></a:graphic>'
            '</wp:inline></w:drawing></w:r>'
        )
        parts = package('<w:p><w:r><w:t>Before </w:t></w:r>' + image +
                        '<w:r><w:t> after</w:t></w:r>' + image + '</w:p>')
        parts['word/_rels/document.xml.rels'] = (
            f'<Relationships xmlns="{RELS}"><Relationship Id="image" Type="{R}/image" '
            'Target="media/unsafe%20name.png"/></Relationships>'
        )
        png = b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jS8sAAAAASUVORK5CYII=')
        parts['word/media/unsafe name.png'] = png
        self.write_package(parts)
        self.assertEqual(self.convert(), {
            'ok': True, 'text': 'Before ![Proof](image-1.png) after![Proof](image-1.png)',
            'images': ['image-1.png'],
        })
        self.assertEqual(list(self.output.iterdir()), [self.output / 'image-1.png'])
        self.assertEqual((self.output / 'image-1.png').read_bytes(), png)

        outside = self.root / 'outside.png'
        outside.write_bytes(b'leave intact')
        (self.output / 'image-1.png').unlink()
        (self.output / 'image-1.png').symlink_to(outside)
        result = self.convert()
        self.assertEqual(set(result), {'ok', 'error'})
        self.assertIs(result['ok'], False)
        self.assertEqual(outside.read_bytes(), b'leave intact')

    def assert_rejected(self, result):
        self.assertEqual(set(result), {'ok', 'error'})
        self.assertIs(result['ok'], False)
        self.assertIsInstance(result['error'], str)
        self.assertTrue(result['error'])
        self.assertFalse(self.output.exists())

    def test_bad_zip_returns_only_error_json(self):
        self.source.write_bytes(b'Not a Word document')
        self.assert_rejected(self.convert())

    def test_expanded_archive_over_limit_even_for_unused_member(self):
        parts = package(paragraph('Ordinary text'))
        with ZipFile(self.source, 'w', ZIP_DEFLATED) as archive:
            for name, value in parts.items():
                archive.writestr(name, value)
            with archive.open('word/media/unreferenced.png', 'w') as member:
                for _ in range(65):
                    member.write(b'\0' * (1024 * 1024))
        self.assertLess(self.source.stat().st_size, 100_000)
        self.assert_rejected(self.convert())

    def test_irregular_table_padding_cannot_expand_past_preview_limit(self):
        cell = '<w:tc>' + paragraph('A') + '</w:tc>'
        wide = '<w:tr>' + cell * 200 + '</w:tr>'
        narrow = '<w:tr>' + cell + '</w:tr>'
        self.write_package(package('<w:tbl>' + wide + narrow * 200 + '</w:tbl>'))
        result = self.convert()
        self.assert_rejected(result)
        self.assertIn('output limit', result['error'])

    def test_json_output_over_transport_limit_returns_error(self):
        self.write_package(package(paragraph('\u65e5' * 24_000)))
        self.assert_rejected(self.convert())

    def test_zip_with_document_xml_but_no_word_package_metadata_is_rejected(self):
        parts = package(paragraph('Ordinary text'))
        self.write_package({'word/document.xml': parts['word/document.xml']})
        self.assert_rejected(self.convert())

    def test_document_text_is_not_interpreted_as_an_image_link(self):
        self.write_package(package(paragraph('![Fake](https://example.test/remote.png)')))
        self.assertEqual(self.convert(), {
            'ok': True, 'text': r'!\[Fake\](https://example.test/remote.png)', 'images': [],
        })

    def test_invalid_packages_return_error(self):
        for name, value in (
            ('word/document.xml', '<broken'),
            ('word/document.xml', f'<w:document xmlns:w="{W}"/>'),
            ('word/document.xml', ('<!DOCTYPE x>' + package('')['word/document.xml']).encode('utf-16')),
        ):
            with self.subTest(value=value[:32]):
                parts = package('')
                parts[name] = value
                self.write_package(parts)
                self.assert_rejected(self.convert())


if __name__ == "__main__":
    unittest.main()
