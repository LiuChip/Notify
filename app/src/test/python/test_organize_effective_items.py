from contextlib import closing
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[2] / "main/python/tools/organize_effective_items.py"
NOW = "2026-12-07T00:00:00.000Z"
EARLIER = "2026-12-06T23:59:59.999Z"
LATER = "2026-12-07T00:00:00.001Z"


class OrganizeEffectiveItemsTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.database = Path(temporary.name) / "schedule.db"
        with closing(sqlite3.connect(self.database)) as connection:
            connection.executescript("""
                CREATE TABLE event(id INTEGER PRIMARY KEY, status TEXT);
                INSERT INTO event VALUES (1, 'active'), (2, 'archived');
                CREATE TABLE item(id INTEGER PRIMARY KEY, title TEXT, event_id INTEGER,
                    due TEXT, next_occurrence TEXT, type TEXT, done INTEGER, rrule TEXT,
                    deleted_at TEXT, merged_into INTEGER);
                CREATE VIEW v_joined_item AS SELECT i.*, e.status AS event_status
                    FROM item i LEFT JOIN event e ON i.event_id = e.id;
            """)
            connection.executemany("""INSERT INTO item
                (id, title, event_id, due, next_occurrence, type, done, deleted_at, merged_into)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""", [
                (1, "Future", 1, LATER, None, "task", 0, None, None),
                (2, "Repeating", 1, EARLIER, NOW, "schedule", 0, None, None),
                (3, "At cutoff", None, NOW, None, "memo", 0, None, None),
                (4, "Overdue", 1, EARLIER, None, "task", 0, None, None),
                (5, "Older next occurrence", 1, LATER, EARLIER, "schedule", 0, None, None),
                (6, "Archived", 2, LATER, None, "task", 0, None, None),
                (7, "Done", 1, LATER, None, "task", 1, None, None),
                (8, "Deleted", 1, LATER, None, "task", 0, NOW, None),
                (9, "Merged", 1, LATER, None, "memo", 0, None, 3),
                *((i, f"Memo {i}", None, LATER, None, "memo", 0, None, None)
                  for i in range(10, 90)),
            ])
            connection.execute("UPDATE item SET rrule = 'FREQ=DAILY' WHERE id = 2")
            connection.commit()

    def run_tool(self, now):
        result = subprocess.run([sys.executable, str(SCRIPT), str(self.database), now],
                                capture_output=True, text=True, timeout=5)
        self.assertEqual(result.returncode, 0, result.stderr)
        return json.loads(result.stdout)

    def test_returns_all_effective_items_ordered_by_occurrence_then_id(self):
        reply = self.run_tool(NOW)
        self.assertIs(reply["ok"], True)
        items = reply["items"]
        self.assertEqual([row["id"] for row in items], [4, 2, 3, 1, *range(10, 90)])
        self.assertEqual(items[1], {"id": 2, "title": "Repeating", "event_id": 1,
                                    "due": EARLIER, "next_occurrence": NOW,
                                    "rrule": "FREQ=DAILY", "type": "SCHEDULE", "done": False})

    def test_rejects_invalid_or_noncanonical_cutoffs(self):
        for now in ("", "2026-12-07", "2026-12-07T00:00:00Z", "2026-02-30T00:00:00.000Z"):
            with self.subTest(now=now):
                self.assertEqual(self.run_tool(now), {"ok": False, "error": "effective_items_failed"})
