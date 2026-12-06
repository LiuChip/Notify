import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[2] / "main/python/tools/organize_create_event.py"


class OrganizeCreateEventTest(unittest.TestCase):
    def run_tool(self, request):
        with tempfile.TemporaryDirectory() as directory:
            result = subprocess.run(
                [sys.executable, str(SCRIPT), json.dumps(request)],
                cwd=directory, capture_output=True, text=True, timeout=5,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(list(Path(directory).iterdir()), [])
            return json.loads(result.stdout)

    def test_returns_only_a_normalized_proposal(self):
        title = "\u5468\u4f1a"
        self.assertEqual(self.run_tool({"title": f" {title} "}), {
            "ok": True, "operation": {"kind": "create_event", "title": title},
        })

    def test_rejects_invalid_titles_and_unexpected_fields(self):
        invalid = [[], {}, {"title": 7}, {"title": " "}, {"title": "a\nb"},
                   {"title": "a" * 201}, {"title": "\U0001f600" * 101},
                   {"title": "\ud800"}, {"title": "valid", "transaction_id": "other"}]
        for request in invalid:
            with self.subTest(request=request):
                self.assertEqual(self.run_tool(request), {"ok": False, "error": "invalid_create_event"})
