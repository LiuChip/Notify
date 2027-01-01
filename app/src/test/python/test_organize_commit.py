from contextlib import closing
import json
from pathlib import Path
import re
import sqlite3
import subprocess
import sys
import tempfile
import unittest

SRC = Path(__file__).resolve().parents[2] / 'main'
sys.path.insert(0, str(SRC / 'python'))

from tools.organize_commit import commit_proposal

NOW = '2035-01-02T00:00:00.000Z'
HASH = 'a' * 64


class OrganizerCommitTest(unittest.TestCase):
    def setUp(self):
        helper = SRC / 'java/com/example/qqaihelper/data/ScheduleDbHelper.kt'
        self.db = sqlite3.connect(':memory:', isolation_level=None)
        self.addCleanup(self.db.close)
        self.db.execute('PRAGMA foreign_keys=ON')
        self.db.executescript(';'.join(re.findall(
            r'CREATE TABLE (?:event|item|reminder|audit_log|change_transaction|change_operation) \(\n.*?\n\s*\)',
            re.sub(r'\$\{if \(version >= 3\) .*?\}', ', kind TEXT NOT NULL, undo_token_hash TEXT, lifecycle_id TEXT',
                   helper.read_text()), re.S)))
        self.db.execute("INSERT INTO event(id,title,created_at) VALUES(1,'old',?)", (NOW,))
        self.db.execute("INSERT INTO item(id,event_id,title,type,due,due_at,created_at) VALUES(2,1,'task','task',?1,?1,?)", (NOW, NOW))
        self.db.execute("INSERT INTO change_transaction(id,kind,lifecycle_id,status,created_at) VALUES('tx','organizer','owner','proposed',?)", (NOW,))
        self.rows = {'event:1': self.row('event', 1), 'item:2': self.row('item', 2)}

    def row(self, table, row_id):
        result = self.db.execute(f'SELECT * FROM {table} WHERE id=?', (row_id,))
        return dict(zip((column[0] for column in result.description), result.fetchone()))

    def stage(self, *operations):
        encoded = [json.dumps(operation) for operation in operations]
        self.db.executemany('INSERT INTO change_operation(transaction_id,seq,forward_args,forward_sql,inverse_sql) VALUES(?,?,?,\'\',\'\')',
                            [('tx', seq, value) for seq, value in enumerate(encoded, 1)])
        return encoded

    def transaction(self):
        return self.db.execute("SELECT status, applied_at, undo_token_hash FROM change_transaction WHERE id='tx'").fetchone()

    def test_commits_repeated_edits_with_final_inverse_and_reminder_outbox(self):
        operations = self.stage({'kind': 'RenameEvent', 'eventId': 1, 'title': 'middle'},
                                {'kind': 'RenameEvent', 'eventId': 1, 'title': 'final'},
                                {'kind': 'SoftDelete', 'itemId': 2, 'deletedAt': NOW})
        self.assertEqual({2}, commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH))
        self.assertEqual(('applied', NOW, HASH), self.transaction())
        event = self.row('event', 1)
        self.assertEqual(('final', 'archived'), (event['title'], event['status']))
        inverses = [json.loads(row[0]) for row in self.db.execute('SELECT inverse_args FROM change_operation ORDER BY seq')]
        for inverse in inverses[:2]:
            self.assertEqual(self.rows['event:1'], inverse['beforeEvent'])
            self.assertEqual(event, inverse['afterEvent'])
            self.assertEqual([2], inverse['afterChildren'])
        self.assertEqual(event, inverses[0]['eventUndo']['1']['after'])
        self.assertEqual(self.rows['item:2'], inverses[2]['beforeItem'])
        self.assertEqual(NOW, inverses[2]['afterItem']['deleted_at'])
        self.assertEqual([(2,)], self.db.execute('SELECT item_id FROM reminder_recovery').fetchall())

    def test_commit_records_newly_eligible_reminder_before_queueing(self):
        self.db.execute("UPDATE event SET status='archived' WHERE id=1")
        self.rows['event:1'] = self.row('event', 1)
        self.db.execute('CREATE TABLE reminder_recovery(item_id INTEGER PRIMARY KEY, generation TEXT NOT NULL)')
        self.db.execute(f"""
            CREATE TRIGGER require_reminder BEFORE INSERT ON reminder_recovery
            WHEN NEW.item_id = 2 AND NOT EXISTS (
                SELECT 1 FROM reminder WHERE item_id=2 AND trigger_at='{NOW}' AND status='scheduled'
            ) BEGIN SELECT RAISE(IGNORE); END
        """)
        operations = self.stage({'kind': 'Attach', 'itemId': 2, 'eventRef': None})

        self.assertEqual({2}, commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH))
        self.assertEqual([(2, NOW, 2, 'scheduled')], self.db.execute(
            'SELECT item_id, trigger_at, request_code, status FROM reminder').fetchall())
        self.assertEqual([(2,)], self.db.execute('SELECT item_id FROM reminder_recovery').fetchall())

    def test_staged_event_membership_is_captured_for_undo(self):
        operations = self.stage({'kind': 'CreateEvent', 'title': 'new event', 'createdAt': NOW},
                                {'kind': 'CreateItem', 'title': 'new task', 'eventRef': 'tx:1', 'createdAt': NOW, 'due': NOW},
                                {'kind': 'Attach', 'itemId': 2, 'eventRef': 'tx:1'})
        affected = commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH)
        inverses = [json.loads(row[0]) for row in self.db.execute('SELECT inverse_args FROM change_operation ORDER BY seq')]
        dest = inverses[0]['createdEventId']
        new_item = inverses[1]['createdItemId']
        self.assertEqual({2, new_item}, affected)
        self.assertEqual([2, new_item], inverses[0]['afterChildren'])
        self.assertEqual(dest, self.row('item', new_item)['event_id'])
        self.assertEqual([], inverses[0]['eventUndo']['1']['afterChildren'])
        self.assertEqual(1, inverses[2]['beforeItem']['event_id'])

    def test_failed_second_operation_rolls_back_first_edit(self):
        operations = self.stage({'kind': 'RenameEvent', 'eventId': 1, 'title': 'changed'},
                                {'kind': 'SoftDelete', 'itemId': 99, 'deletedAt': NOW})
        with self.assertRaises(ValueError):
            commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH)
        self.assertEqual(('proposed', None, None), self.transaction())
        self.assertEqual('old', self.row('event', 1)['title'])
        self.assertEqual([(None,), (None,)], self.db.execute('SELECT inverse_args FROM change_operation ORDER BY seq').fetchall())
        self.assertFalse(self.db.in_transaction)

    def test_cli_commits_app_owned_request_file(self):
        operations = self.stage({'kind': 'RenameEvent', 'eventId': 1, 'title': 'new'})
        with tempfile.TemporaryDirectory() as root:
            database = Path(root) / 'schedule.db'
            with closing(sqlite3.connect(database)) as copy:
                self.db.backup(copy)
            request = Path(root) / 'request.json'
            request.write_text(json.dumps(dict(transaction_id='tx', lifecycle_id='owner',
                                              operations=operations, rows=self.rows, now=NOW, undo_hash=HASH)),
                               encoding='utf-8')
            args = [sys.executable, '-B', str(SRC / 'python/tools/organize_commit.py'), str(database), str(request)]
            result = subprocess.run(args, capture_output=True, text=True, timeout=5)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual({'item_ids': [2]}, json.loads(result.stdout))
            with closing(sqlite3.connect(database)) as copy:
                self.assertEqual(('new',), copy.execute('SELECT title FROM event').fetchone())
            missing = Path(root) / 'missing.db'
            denied = subprocess.run([*args[:3], str(missing), str(request)], capture_output=True, timeout=5)
            self.assertNotEqual(0, denied.returncode)
            self.assertFalse(missing.exists())

    def test_merge_requires_confirmed_membership_of_each_source(self):
        self.db.execute("INSERT INTO event(id,title,created_at) VALUES(3,'second',?)", (NOW,))
        self.rows['event:3'] = self.row('event', 3)
        operations = self.stage({'kind': 'MergeEvent', 'sourceIds': [1, 3], 'title': 'merged', 'createdAt': NOW})
        with self.assertRaises(ValueError):
            commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH)
        self.assertEqual('proposed', self.transaction()[0])
        self.assertEqual(1, self.row('item', 2)['event_id'])
        self.rows.update({'children:1': [2], 'children:3': []})
        self.assertEqual({2}, commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH))

    def test_missing_item_snapshot_cannot_target_id_allocated_by_earlier_operation(self):
        operations = self.stage({'kind': 'CreateItem', 'title': 'new task', 'createdAt': NOW, 'due': NOW},
                                {'kind': 'SoftDelete', 'itemId': 3, 'deletedAt': NOW})
        self.rows['item:3'] = None
        with self.assertRaises(ValueError):
            commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH)
        self.assertEqual('proposed', self.transaction()[0])
        self.assertEqual([(2,)], self.db.execute('SELECT id FROM item').fetchall())

    def test_changed_snapshot_refuses_to_write(self):
        operations = self.stage({'kind': 'RenameEvent', 'eventId': 1, 'title': 'new'})
        self.db.execute("UPDATE event SET title='user edited' WHERE id=1")
        with self.assertRaises(ValueError):
            commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH)
        self.assertEqual('user edited', self.row('event', 1)['title'])
        self.assertEqual(('proposed', None, None), self.transaction())
