from contextlib import closing
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[2] / "main/python/tools/organize_similar_items.py"


class SimilarItemsTest(unittest.TestCase):
    def test_ranks_text_and_due_and_excludes_unavailable_candidates(self):
        with tempfile.TemporaryDirectory() as root:
            database = Path(root) / "schedule.db"
            with closing(sqlite3.connect(database)) as db, db:
                db.execute("""CREATE TABLE item(id INTEGER PRIMARY KEY, title TEXT, event_id INTEGER,
                           due TEXT, next_occurrence TEXT, type TEXT, done INTEGER, content TEXT,
                           deleted_at TEXT, merged_into INTEGER)""")
                db.executemany("INSERT INTO item VALUES (?, ?, NULL, ?, NULL, ?, 0, ?, ?, ?)", [
                    (1, "项目会议", "2026-12-10T00:00:00.000Z", "memo", "weekly", None, None),
                    (2, "项目会议", "2026-12-18T00:00:00.000Z", "memo", "weekly", None, None),
                    (3, "项目会议", "2026-12-10T00:00:00.000Z", "memo", "weekly", None, None),
                    (4, "项目会议纪要", "2026-12-10T00:00:00.000Z", "memo", None, None, None),
                    (5, "项目会议", "2026-12-10T00:00:00.000Z", "task", "weekly", None, None),
                    (6, "项目会议", "2026-12-10T00:00:00.000Z", "memo", "weekly", "deleted", None),
                    (7, "项目会议", "2026-12-10T00:00:00.000Z", "memo", "weekly", None, 2),
                    (8, "Shopping", "2026-12-10T00:00:00.000Z", "memo", None, None, None),
                ])
            result = subprocess.check_output([sys.executable, SCRIPT, database, "1"], text=True)
            reply = json.loads(result)
            self.assertTrue(reply["ok"])
            self.assertEqual([3, 2, 4], [item["id"] for item in reply["items"]])
            self.assertEqual({"id", "title", "event_id", "due", "type", "done"}, set(reply["items"][0]))
            for invalid in ("true", "6", "7", "99"):
                result = subprocess.check_output([sys.executable, SCRIPT, database, invalid], text=True)
                self.assertEqual({"ok": False, "error": "similar_items_failed"}, json.loads(result))
