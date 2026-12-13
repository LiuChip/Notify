from datetime import date
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

from openpyxl import Workbook


SCRIPT = Path(__file__).resolve().parents[2] / "debug/python/tools/excel_to_markdown.py"


class ExcelToMarkdownTest(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / "schedule.xlsx"

    def convert(self):
        result = subprocess.run(
            [sys.executable, str(SCRIPT), str(self.path), str(self.path.parent / "images")],
            capture_output=True, check=True, timeout=10,
        )
        return json.loads(result.stdout)

    def test_preserves_sheet_order_merge_anchor_and_date(self):
        workbook = Workbook()
        sheet = workbook.active
        sheet.title = "Plan | Week"
        sheet.append(["Due", "Task", "Owner"])
        sheet.append([date(2027, 1, 8), "Review | notes", None])
        sheet.merge_cells("B2:C2")
        workbook.create_sheet("Follow up").append(["Send report"])
        workbook.save(self.path)
        self.assertEqual(self.convert(), {"ok": True, "images": [], "text": (
            "## Plan \\| Week\n\n| Due | Task | Owner |\n| --- | --- | --- |\n"
            "| 2027-01-08 | Review \\| notes |  |\n\n## Follow up\n\n"
            "| Send report |\n| --- |"
        )})

    def test_rejects_invalid_workbook(self):
        self.path.write_bytes(b"not an Excel file")
        self.assertEqual(self.convert(), {"ok": False, "error": "Invalid or unsupported spreadsheet"})

    def test_rejects_excessive_uncompressed_archive(self):
        from zipfile import ZIP_DEFLATED

        with ZipFile(self.path, "w", compression=ZIP_DEFLATED) as archive:
            archive.writestr("xl/sharedStrings.xml", b"x" * (33 * 1024 * 1024))
        self.assertEqual(self.convert(), {"ok": False, "error": "Spreadsheet exceeds the archive limit"})

    def test_rejects_preview_that_cannot_fit_instead_of_truncating(self):
        workbook = Workbook()
        for _ in range(3):
            workbook.active.append(["x" * 30_000])
        workbook.save(self.path)
        self.assertEqual(self.convert(), {"ok": False, "error": "Spreadsheet preview exceeds the output limit"})

    def test_rejects_sheet_with_cells_beyond_the_column_limit(self):
        workbook = Workbook()
        workbook.active["BM1"] = "Outside the preview"
        workbook.save(self.path)
        self.assertEqual(self.convert(), {"ok": False, "error": "Spreadsheet exceeds the sheet dimension limit"})
