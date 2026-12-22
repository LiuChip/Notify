import importlib.util
from pathlib import Path
import sqlite3
import unittest

SCRIPT = Path(__file__).resolve().parents[2] / 'main/python/tools/organize_refresh_event.py'
NOW = '2035-01-02T00:00:00.000Z'


class RefreshEventTest(unittest.TestCase):
    def setUp(self):
        spec = importlib.util.spec_from_file_location('organize_refresh_event', SCRIPT)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        self.refresh = module.refresh_event
        self.db = sqlite3.connect(':memory:', isolation_level=None)
        self.addCleanup(self.db.close)
        self.db.executescript('''
            CREATE TABLE event(id INTEGER PRIMARY KEY, status TEXT);
            CREATE TABLE item(event_id INTEGER, due TEXT, next_occurrence TEXT, done INTEGER, deleted_at TEXT, merged_into INTEGER, type TEXT);
            CREATE TABLE audit_log(id INTEGER PRIMARY KEY, action TEXT, reason TEXT);
            INSERT INTO event VALUES (1,'active'), (2,'active');
            INSERT INTO item VALUES (1,'2030-01-01T00:00:00.000Z',NULL,0,NULL,NULL,'schedule');
        ''')
        self.db.execute('BEGIN IMMEDIATE')

    def status(self, event_id):
        return self.db.execute('SELECT status FROM event WHERE id=?', (event_id,)).fetchone()[0]

    def test_archives_expired_but_leaves_empty_event_unchanged(self):
        self.refresh(self.db, 1, NOW)
        self.refresh(self.db, 2, NOW)
        self.assertEqual('archived', self.status(1))
        self.assertEqual('active', self.status(2))

    def test_effective_recurrence_reactivates_unless_manually_archived(self):
        self.db.execute("UPDATE event SET status='archived' WHERE id=1")
        self.db.execute('UPDATE item SET next_occurrence=?', (NOW,))
        self.db.execute("INSERT INTO audit_log VALUES (1,'event_archive','event_id=1')")
        self.refresh(self.db, 1, NOW)
        self.assertEqual('archived', self.status(1))
        self.db.execute("INSERT INTO audit_log VALUES (2,'event_unarchive','event_id=1')")
        self.refresh(self.db, 1, NOW)
        self.assertEqual('active', self.status(1))

    def test_overdue_task_keeps_event_active_until_done(self):
        self.db.execute("UPDATE item SET type='task'")
        self.refresh(self.db, 1, NOW)
        self.assertEqual('active', self.status(1))
        self.db.execute("UPDATE item SET done=1")
        self.refresh(self.db, 1, NOW)
        self.assertEqual('archived', self.status(1))
