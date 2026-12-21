from contextlib import closing
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[2] / "main/python/tools/organize_list_events.py"


class OrganizeListEventsTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.database = Path(temporary.name) / ("schedule #%3F.db" if sys.platform == "win32" else "schedule #?.db")

    def run_tool(self):
        result = subprocess.run([sys.executable, str(SCRIPT), str(self.database)],
                                capture_output=True, text=True, timeout=5)
        self.assertEqual(result.returncode, 0, result.stderr)
        return json.loads(result.stdout)

    def test_returns_event_projection_in_id_order(self):
        with closing(sqlite3.connect(self.database)) as connection:
            connection.executescript("""
                CREATE TABLE fixture(id, title, status, item_count, schedule_count,
                    task_count, task_done, task_open);
                INSERT INTO fixture VALUES (9, 'Archived', 'archived', 0, 0, 0, 0, 0);
                INSERT INTO fixture VALUES (2, 'Review', 'active', 3, 1, 2, 1, 1);
                CREATE VIEW v_event_summary AS SELECT *, 'internal' AS category FROM fixture;
            """)
        self.assertEqual(self.run_tool(), {"ok": True, "events": [
            {"id": 2, "title": "Review", "status": "active", "item_count": 3,
             "schedule_count": 1, "task_count": 2, "task_done": 1, "task_open": 1},
            {"id": 9, "title": "Archived", "status": "archived", "item_count": 0,
             "schedule_count": 0, "task_count": 0, "task_done": 0, "task_open": 0},
        ]})

    def test_missing_database_is_not_created(self):
        self.assertEqual(self.run_tool(), {"ok": False, "error": "list_events_failed"})
        self.assertFalse(self.database.exists())

    def test_missing_view_reports_only_generic_failure(self):
        with closing(sqlite3.connect(self.database)):
            pass
        self.assertEqual(self.run_tool(), {"ok": False, "error": "list_events_failed"})
