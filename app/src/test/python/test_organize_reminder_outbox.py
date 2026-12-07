import importlib.util
from pathlib import Path
import sqlite3
import unittest

SCRIPT = Path(__file__).resolve().parents[2] / 'main/python/tools/organize_reminder_outbox.py'


class OrganizerReminderOutboxTest(unittest.TestCase):
    def setUp(self):
        spec = importlib.util.spec_from_file_location('organize_reminder_outbox', SCRIPT)
        self.outbox = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.outbox)
        self.db = sqlite3.connect(':memory:', isolation_level=None)
        self.addCleanup(self.db.close)

    def test_outbox_is_atomic_with_organizer_writes(self):
        self.db.execute('BEGIN IMMEDIATE')
        self.outbox.record_reminder_recovery(self.db, {4, 9})
        self.assertEqual([(4,), (9,)], self.db.execute('SELECT item_id FROM reminder_recovery ORDER BY item_id').fetchall())
        self.db.rollback()
        self.assertIsNone(self.db.execute("SELECT 1 FROM sqlite_master WHERE name='reminder_recovery'").fetchone())

    def test_new_generation_replaces_only_affected_jobs(self):
        self.db.execute('BEGIN IMMEDIATE')
        self.outbox.record_reminder_recovery(self.db, {4, 9})
        original = dict(self.db.execute('SELECT item_id, generation FROM reminder_recovery'))
        self.outbox.record_reminder_recovery(self.db, {9})
        current = dict(self.db.execute('SELECT item_id, generation FROM reminder_recovery'))
        self.assertEqual(original[4], current[4])
        self.assertNotEqual(original[9], current[9])

    def test_refuses_to_write_outside_transaction(self):
        with self.assertRaises(ValueError):
            self.outbox.record_reminder_recovery(self.db, {4})
