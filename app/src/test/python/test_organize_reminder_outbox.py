import importlib.util
from pathlib import Path
import re
import sqlite3
import unittest

SRC = Path(__file__).resolve().parents[2] / 'main'
SCRIPT = SRC / 'python/tools/organize_reminder_outbox.py'
NOW = '2035-01-02T00:00:00.000Z'
PAST = '2035-01-01T00:00:00.000Z'


class OrganizerReminderOutboxTest(unittest.TestCase):
    def setUp(self):
        spec = importlib.util.spec_from_file_location('organize_reminder_outbox', SCRIPT)
        self.outbox = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.outbox)
        self.db = sqlite3.connect(':memory:', isolation_level=None)
        self.addCleanup(self.db.close)
        helper = SRC / 'java/com/example/qqaihelper/data/ScheduleDbHelper.kt'
        self.db.execute('PRAGMA foreign_keys=ON')
        self.db.executescript(';'.join(re.findall(
            r'CREATE TABLE (?:event|item|reminder) \(\n.*?\n\s*\)', helper.read_text(), re.S)))

    def test_preserves_unchanged_pending_alarm_after_trigger_time(self):
        self.db.execute("INSERT INTO item(id,title,type,due,due_at,created_at) VALUES(4,'task','task',?1,?1,?)", (PAST, PAST))
        self.db.execute('BEGIN IMMEDIATE')
        self.outbox.record_reminder_recovery(self.db, {4}, PAST)
        self.outbox.record_reminder_recovery(self.db, {4}, NOW)
        self.assertEqual([(4, PAST, 4, 'scheduled')], self.db.execute(
            'SELECT item_id, trigger_at, request_code, status FROM reminder').fetchall())

    def test_grouping_preserves_the_replacement_and_cancelled_deadline(self):
        self.db.execute("INSERT INTO item(id,title,type,due,due_at,created_at) VALUES(4,'class','schedule',?,?,?)",
                        (NOW, NOW, PAST))
        self.db.execute("INSERT INTO reminder(item_id,trigger_at,request_code,status) VALUES(4,?,4,'canceled')", (NOW,))
        self.db.execute("INSERT INTO reminder(item_id,trigger_at,request_code,label,explicit) VALUES(4,?,5,'Prep',1)",
                        (PAST,))
        before = self.db.execute("SELECT * FROM reminder ORDER BY id").fetchall()
        self.db.execute('BEGIN IMMEDIATE')
        self.outbox.record_reminder_recovery(self.db, {4}, NOW)
        self.assertEqual(before, self.db.execute("SELECT * FROM reminder ORDER BY id").fetchall())

    def test_request_code_collision_does_not_replace_another_items_alarm(self):
        self.db.executemany("INSERT INTO item(id,title,type,due,due_at,created_at) VALUES(?,'x','task',?,?,?)",
                            [(i, NOW, NOW, PAST) for i in (4, 5)])
        self.db.execute("INSERT INTO reminder(item_id,trigger_at,request_code,explicit) VALUES(4,?,5,1)", (NOW,))
        self.db.execute('BEGIN IMMEDIATE')
        self.outbox.record_reminder_recovery(self.db, {5}, NOW)
        self.assertEqual([(4, 1), (5, 0)], self.db.execute(
            "SELECT item_id, explicit FROM reminder ORDER BY item_id").fetchall())

    def test_undated_task_never_gets_an_automatic_alarm_at_its_legacy_anchor(self):
        self.db.execute("INSERT INTO item(id,title,type,due,created_at) VALUES(4,'task','task',?,?)", (NOW, PAST))
        self.db.execute('BEGIN IMMEDIATE')
        self.outbox.record_reminder_recovery(self.db, {4}, PAST)
        self.assertEqual([], self.db.execute('SELECT * FROM reminder').fetchall())

    def test_request_code_uses_signed_kotlin_long_hash(self):
        item_ids_and_codes = [(0x100000002, 3), (0x180000000, -2147483647), (-0x100000002, 0)]
        self.db.executemany("INSERT INTO item(id,title,type,due,due_at,created_at) VALUES(?,'task','task',?2,?2,?)",
                            [(item_id, NOW, NOW) for item_id, _ in item_ids_and_codes])
        self.db.execute('BEGIN IMMEDIATE')
        self.outbox.record_reminder_recovery(self.db, {item_id for item_id, _ in item_ids_and_codes}, NOW)
        self.assertEqual(dict(item_ids_and_codes), dict(self.db.execute('SELECT item_id, request_code FROM reminder')))

    def test_changed_trigger_uses_next_occurrence_and_clears_stale_alarm(self):
        self.db.execute("INSERT INTO item(id,title,type,due,due_at,next_occurrence,created_at) VALUES(4,'task','task',?1,?1,?,?)",
                        (NOW, PAST, PAST))
        self.db.execute('BEGIN IMMEDIATE')
        self.outbox.record_reminder_recovery(self.db, {4}, PAST)
        self.assertEqual([(PAST,)], self.db.execute('SELECT trigger_at FROM reminder').fetchall())
        self.db.execute('UPDATE item SET next_occurrence=NULL WHERE id=4')
        self.outbox.record_reminder_recovery(self.db, {4}, NOW)
        self.assertEqual([(NOW,)], self.db.execute('SELECT trigger_at FROM reminder').fetchall())

    def test_pending_alarm_is_removed_when_task_becomes_ineligible(self):
        self.db.execute("INSERT INTO item(id,title,type,due,due_at,created_at) VALUES(4,'task','task',?1,?1,?)", (PAST, PAST))
        self.db.execute('BEGIN IMMEDIATE')
        self.outbox.record_reminder_recovery(self.db, {4}, PAST)
        self.db.execute('UPDATE item SET done=1 WHERE id=4')
        self.outbox.record_reminder_recovery(self.db, {4}, NOW)
        self.assertEqual([], self.db.execute('SELECT * FROM reminder').fetchall())
        self.assertEqual([(4,)], self.db.execute('SELECT item_id FROM reminder_recovery').fetchall())

    def test_outbox_is_atomic_with_organizer_writes(self):
        self.db.execute('BEGIN IMMEDIATE')
        self.outbox.record_reminder_recovery(self.db, {4, 9}, NOW)
        self.assertEqual([(4,), (9,)], self.db.execute('SELECT item_id FROM reminder_recovery ORDER BY item_id').fetchall())
        self.db.rollback()
        self.assertIsNone(self.db.execute("SELECT 1 FROM sqlite_master WHERE name='reminder_recovery'").fetchone())

    def test_new_generation_replaces_only_affected_jobs(self):
        self.db.execute('BEGIN IMMEDIATE')
        self.outbox.record_reminder_recovery(self.db, {4, 9}, NOW)
        original = dict(self.db.execute('SELECT item_id, generation FROM reminder_recovery'))
        self.outbox.record_reminder_recovery(self.db, {9}, NOW)
        current = dict(self.db.execute('SELECT item_id, generation FROM reminder_recovery'))
        self.assertEqual(original[4], current[4])
        self.assertNotEqual(original[9], current[9])

    def test_refuses_to_write_outside_transaction(self):
        with self.assertRaises(ValueError):
            self.outbox.record_reminder_recovery(self.db, {4}, NOW)
