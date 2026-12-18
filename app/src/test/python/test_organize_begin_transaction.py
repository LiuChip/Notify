import json
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[2] / "main/python/tools/organize_begin_transaction.py"
TID = "d319c316-a1f7-4df4-a082-8863702de371"
LIFECYCLE = "415083ad-825b-44e7-85f9-8d07950cdf6f"
NOW = "2026-12-07T08:00:00.000Z"


class BeginOrganizerTransactionTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / "schedule.db"
        self.db = sqlite3.connect(self.path)
        self.addCleanup(self.db.close)
        self.db.executescript("""
            PRAGMA journal_mode=WAL;
            CREATE TABLE change_transaction (
                id TEXT PRIMARY KEY, status TEXT NOT NULL, created_at TEXT NOT NULL,
                kind TEXT NOT NULL, lifecycle_id TEXT
            );
            CREATE TABLE change_operation (
                transaction_id TEXT NOT NULL REFERENCES change_transaction(id),
                seq INTEGER NOT NULL, forward_sql TEXT NOT NULL, inverse_sql TEXT,
                forward_args TEXT NOT NULL, inverse_args TEXT,
                PRIMARY KEY(transaction_id, seq)
            );
        """)

    def begin(self, tid=TID, path=None):
        return subprocess.run(
            [sys.executable, str(SCRIPT), str(path or self.path), tid, LIFECYCLE, NOW],
            capture_output=True, text=True, timeout=10,
        )

    def test_app_owned_begin_creates_a_proposed_row_visible_to_other_connections(self):
        result = self.begin()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout), {"transaction_id": TID})
        self.assertEqual(self.db.execute("SELECT * FROM change_transaction").fetchall(), [
            (TID, "proposed", NOW, "organizer", LIFECYCLE),
        ])

    def test_duplicate_id_fails_without_overwriting_the_original_transaction(self):
        self.db.execute("INSERT INTO change_transaction VALUES (?, 'applied', ?, 'organizer', ?)",
                        (TID, NOW, LIFECYCLE))
        self.db.commit()
        result = self.begin()
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, "")
        self.assertEqual(self.db.execute("SELECT status FROM change_transaction").fetchall(), [("applied",)])

    def test_begin_cannot_create_a_missing_database(self):
        missing = self.path.with_name("missing.db")
        result = self.begin(path=missing)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, "")
        self.assertFalse(missing.exists())

    def test_invalid_identifier_is_rejected_before_staging(self):
        result = self.begin(tid="not-a-uuid")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, "")
        self.assertEqual(self.db.execute("SELECT count(*) FROM change_transaction").fetchone(), (0,))

    def test_rejects_calendar_invalid_utc_timestamp_before_staging(self):
        invalid = subprocess.run(
            [sys.executable, str(SCRIPT), str(self.path), TID, LIFECYCLE, "2026-99-99T99:99:99.999Z"],
            capture_output=True, text=True, timeout=10,
        )
        self.assertNotEqual(invalid.returncode, 0)
        self.assertEqual(invalid.stdout, "")
        self.assertEqual(self.db.execute("SELECT count(*) FROM change_transaction").fetchone(), (0,))

    def test_rejects_non_utc_timestamp_before_staging(self):
        result = subprocess.run(
            [sys.executable, str(SCRIPT), str(self.path), TID, LIFECYCLE, "2026-12-07T16:00:00+08:00"],
            capture_output=True, text=True, timeout=10,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, "")
        self.assertEqual(self.db.execute("SELECT count(*) FROM change_transaction").fetchone(), (0,))
