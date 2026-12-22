from contextlib import closing
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[2] / "main/python/tools/organize_list_items.py"


class OrganizeListItemsTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.database = Path(temporary.name) / ("schedule #%3F.db" if sys.platform == "win32" else "schedule #?.db")
        with closing(sqlite3.connect(self.database)) as connection:
            connection.executescript("""
                CREATE TABLE item(id INTEGER PRIMARY KEY, title TEXT, event_id INTEGER,
                    due TEXT, type TEXT, done INTEGER, deleted_at TEXT, merged_into INTEGER);
                INSERT INTO item VALUES
                    (1, 'Open', 5, '2099-01-01', 'task', 0, NULL, NULL),
                    (2, 'Completed', 5, '2020-01-01', 'task', 1, NULL, NULL),
                    (3, 'Ungrouped', NULL, '2020-01-01', 'memo', 0, NULL, NULL),
                    (4, 'Deleted', NULL, '2020-01-01', 'memo', 0, '2020-01-01', NULL),
                    (5, 'Merged', 5, '2099-01-01', 'task', 0, NULL, 1),
                    (6, 'Other event', 6, '2099-01-01', 'task', 0, NULL, NULL);
            """)

    def run_tool(self, request, database=None):
        result = subprocess.run(
            [sys.executable, str(SCRIPT), str(database or self.database), json.dumps(request)],
            capture_output=True, text=True, timeout=5,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        return json.loads(result.stdout)

    def test_includes_visible_history_in_due_and_id_order(self):
        self.assertEqual([row["id"] for row in self.run_tool({})["items"]], [2, 3, 1, 6])

    def test_filters_and_exact_projection(self):
        reply = self.run_tool({"event_id": 5, "type": "task", "done": True})
        self.assertEqual(reply, {"ok": True, "items": [
            {"id": 2, "title": "Completed", "event_id": 5, "due": "2020-01-01",
             "type": "TASK", "done": True},
        ]})
        reply = self.run_tool({"event_id": None, "type": "MEMO", "done": False})
        self.assertEqual(reply, {"ok": True, "items": [
            {"id": 3, "title": "Ungrouped", "event_id": None, "due": "2020-01-01",
             "type": "MEMO", "done": False},
        ]})

    def test_invalid_filters_fail_without_exposing_database_details(self):
        for request in [[], {"event_id": True}, {"event_id": -1}, {"done": 0},
                        {"type": "task' OR 1=1"}, {"limit": 1}, {"event_id": 2**63}]:
            with self.subTest(request=request):
                self.assertEqual(self.run_tool(request), {"ok": False, "error": "list_items_failed"})

    def test_missing_database_is_not_created(self):
        missing = self.database.with_name("missing.db")
        self.assertEqual(self.run_tool({}, missing), {"ok": False, "error": "list_items_failed"})
        self.assertFalse(missing.exists())
