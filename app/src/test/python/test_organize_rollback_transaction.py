import json
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[2] / "main/python/tools/organize_rollback_transaction.py"
TID = "d319c316-a1f7-4df4-a082-8863702de371"
NOW = "2026-12-07T08:00:00.000Z"


class RollbackOrganizerTransactionTest(unittest.TestCase):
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
                rolled_back_at TEXT, kind TEXT NOT NULL
            );
            CREATE TABLE change_operation (
                transaction_id TEXT NOT NULL REFERENCES change_transaction(id),
                seq INTEGER NOT NULL, forward_sql TEXT NOT NULL, inverse_sql TEXT,
                forward_args TEXT NOT NULL, inverse_args TEXT,
                PRIMARY KEY(transaction_id, seq)
            );
            CREATE TABLE event(id INTEGER PRIMARY KEY, title TEXT NOT NULL);
        """)
        self.db.execute("INSERT INTO change_transaction VALUES(?, 'proposed', ?, NULL, 'organizer')", (TID, NOW))
        self.db.execute("INSERT INTO change_operation VALUES(?, 1, '', NULL, '{}', NULL)", (TID,))
        self.db.commit()

    def rollback(self, tid=TID, path=None):
        return subprocess.run(
            [sys.executable, str(SCRIPT), str(path or self.path), tid, NOW],
            capture_output=True, text=True, timeout=10,
        )

    def test_rollback_marks_transaction_and_retains_staged_audit_operations(self):
        result = self.rollback()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout), {"rolled_back": True})
        self.assertEqual(self.db.execute("SELECT status, rolled_back_at FROM change_transaction WHERE id=?", (TID,)).fetchone(),
                         ("rolled_back", NOW))
        self.assertEqual(self.db.execute("SELECT count(*) FROM change_operation WHERE transaction_id=?", (TID,)).fetchone(), (1,))
        self.assertEqual(self.db.execute("SELECT count(*) FROM event").fetchone(), (0,))

    def test_rollback_is_idempotent_for_already_rolled_back_transaction(self):
        self.db.execute("UPDATE change_transaction SET status='rolled_back', rolled_back_at=? WHERE id=?", (NOW, TID))
        self.db.commit()
        result = self.rollback()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout), {"rolled_back": False})
        self.assertEqual(self.db.execute("SELECT count(*) FROM change_operation").fetchone(), (1,))

    def test_rollback_rejects_applied_transaction_without_mutation(self):
        self.db.execute("UPDATE change_transaction SET status='applied' WHERE id=?", (TID,))
        self.db.commit()
        result = self.rollback()
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, "")
        self.assertEqual(self.db.execute("SELECT status FROM change_transaction").fetchone(), ("applied",))
        self.assertEqual(self.db.execute("SELECT count(*) FROM change_operation").fetchone(), (1,))

    def test_rollback_does_not_create_missing_database(self):
        missing = self.path.with_name("missing.db")
        result = self.rollback(path=missing)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(missing.exists())
