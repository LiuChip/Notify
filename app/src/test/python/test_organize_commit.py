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

    def test_only_final_move_and_rename_enter_the_compacted_operation_log(self):
        operations = self.stage(
            {'kind': 'CreateEvent', 'title': 'skipped', 'createdAt': NOW},
            {'kind': 'Attach', 'itemId': 2, 'eventRef': 'tx:1'},
            {'kind': 'RenameEvent', 'eventId': 1, 'title': 'intermediate'},
            {'kind': 'CreateEvent', 'title': 'final', 'createdAt': NOW},
            {'kind': 'Attach', 'itemId': 2, 'eventRef': 'tx:4'},
            {'kind': 'RenameEvent', 'eventId': 1, 'title': 'renamed'},
        )
        for selection in ([1, 2], [3], [1, 2, 4, 5], [3, 6], [1, 4, 5]):
            with self.subTest(selection=selection), self.assertRaises(ValueError):
                commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH, selected_indices=selection)
            self.assertEqual(('proposed', None, None), self.transaction())
        commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH, selected_indices=[4, 5, 6])
        self.assertEqual([(1, 'renamed'), (2, 'final')], self.db.execute('SELECT id,title FROM event ORDER BY id').fetchall())
        self.assertEqual(2, self.row('item', 2)['event_id'])
        records = [json.loads(row[0]) for row in self.db.execute('SELECT forward_args FROM change_operation ORDER BY seq')]
        self.assertEqual(3, len(records))
        self.assertEqual('tx:1', records[1]['eventRef'])

    def test_hidden_no_op_move_and_rename_cannot_be_applied(self):
        operations = self.stage({'kind': 'Attach', 'itemId': 2, 'eventRef': '1'},
                                {'kind': 'RenameEvent', 'eventId': 1, 'title': 'old'})
        for selection in ([1], [2]):
            with self.subTest(selection=selection), self.assertRaises(ValueError):
                commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH, selected_indices=selection)
        self.assertEqual(('proposed', None, None), self.transaction())

    def test_manual_archive_stops_both_moves_and_new_items_but_auto_archive_can_reopen(self):
        self.db.execute("INSERT INTO event(id,title,status,created_at) VALUES(3,'target','archived',?)", (NOW,))
        self.rows['event:3'] = self.row('event', 3)
        operations = self.stage({'kind': 'CreateItem', 'title': 'new', 'eventRef': '3', 'createdAt': NOW, 'due': NOW},
                                {'kind': 'Attach', 'itemId': 2, 'eventRef': '3'})
        audit = "INSERT INTO audit_log(action,reason,created_at) VALUES(?,'event_id=3',?)"
        self.db.execute(audit, ('event_archive', NOW))
        for selection in ([1], [2]):
            with self.subTest(selection=selection), self.assertRaises(ValueError):
                commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH, selected_indices=selection)
        self.assertEqual(('proposed', None, None), self.transaction())
        self.assertEqual([(2, 1)], self.db.execute("SELECT id,event_id FROM item").fetchall())
        self.db.execute(audit, ('event_unarchive', NOW))
        commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH, selected_indices=[1, 2])
        self.assertEqual('active', self.row('event', 3)['status'])

    def test_new_subtask_after_preview_prevents_moving_parent_even_if_parent_snapshot_matches(self):
        operations = self.stage({'kind': 'CreateEvent', 'title': 'new', 'createdAt': NOW},
                                {'kind': 'Attach', 'itemId': 2, 'eventRef': 'tx:1'})
        self.db.execute("INSERT INTO item(id,event_id,parent_id,title,type,due,created_at) "
                        "VALUES(3,1,2,'subtask','task',?1,?1)", (NOW,))
        with self.assertRaisesRegex(ValueError, 'parent'):
            commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH, selected_indices=[1, 2])
        self.assertEqual(('proposed', None, None), self.transaction())
        self.assertEqual([(1,)], self.db.execute("SELECT id FROM event").fetchall())
        self.assertEqual(1, self.row('item', 2)['event_id'])

    def test_calendar_start_and_end_stay_attached_to_their_source(self):
        self.db.execute("UPDATE event SET start_at=?, end_at='2035-01-03T00:00:00.000Z'", (NOW,))
        self.db.execute("UPDATE item SET source_app='iCalendar', type='schedule', due_at='2035-01-03T00:00:00.000Z'")
        self.rows.update({'item:2': self.row('item', 2), 'event:1': self.row('event', 1)})
        operations = self.stage({'kind': 'Attach', 'itemId': 2},
                                {'kind': 'RenameEvent', 'eventId': 1, 'title': 'valid edit'})
        with self.assertRaisesRegex(ValueError, 'calendar interval'):
            commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH, selected_indices=[1, 2])
        self.assertEqual(('proposed', None, None), self.transaction())
        commit_proposal(self.db, 'tx', 'owner', operations, {'event:1': self.rows['event:1']}, NOW, HASH,
                        selected_indices=[2])
        self.assertEqual(self.rows['item:2'], self.row('item', 2))
        self.assertEqual('valid edit', self.row('event', 1)['title'])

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

    def test_selection_verifies_all_staging_and_only_selected_schedule_rows(self):
        self.db.execute("INSERT INTO event(id,title,created_at) VALUES(3,'new group',?)", (NOW,))
        self.db.execute("INSERT INTO item(id,title,type,due,created_at) VALUES(4,'unselected','task',?1,?1)", (NOW,))
        operations = self.stage({'kind': 'SoftDelete', 'itemId': 4, 'deletedAt': NOW},
                                {'kind': 'Attach', 'itemId': 2, 'eventRef': '3'})
        self.rows['event:3'] = self.row('event', 3)
        all_rows = {**self.rows, 'item:4': self.row('item', 4)}
        self.db.execute("UPDATE item SET title='edited elsewhere' WHERE id=4")

        def commit(rows, indices):
            return commit_proposal(self.db, 'tx', 'owner', operations, rows, NOW, HASH, selected_indices=indices)

        with self.assertRaises(ValueError):
            commit(all_rows, [1, 2])
        for omitted in self.rows:
            with self.subTest(omitted=omitted), self.assertRaises(ValueError):
                commit({key: value for key, value in self.rows.items() if key != omitted}, [2])
        self.db.execute("UPDATE event SET title='changed target' WHERE id=3")
        with self.assertRaises(ValueError):
            commit(self.rows, [2])
        self.db.execute("UPDATE event SET title='new group' WHERE id=3")
        self.db.execute("UPDATE change_operation SET forward_args='{}' WHERE seq=1")
        with self.assertRaises(ValueError):
            commit(self.rows, [2])
        self.db.execute("UPDATE change_operation SET forward_args=? WHERE seq=1", (operations[0],))
        self.assertEqual(('proposed', None, None), self.transaction())
        self.assertEqual(1, self.row('item', 2)['event_id'])
        self.assertEqual({2}, commit(self.rows, [2]))
        self.assertEqual(3, self.row('item', 2)['event_id'])
        self.assertEqual('edited elsewhere', self.row('item', 4)['title'])
        self.assertIsNone(self.row('item', 4)['deleted_at'])
        with self.assertRaises(ValueError):
            commit(self.rows, [2])

    def test_late_failure_rolls_back_selected_writes_and_compaction(self):
        operations = self.stage({'kind': 'RenameEvent', 'eventId': 1, 'title': 'skipped'},
                                {'kind': 'CreateEvent', 'title': 'new', 'createdAt': NOW},
                                {'kind': 'Attach', 'itemId': 2, 'eventRef': 'tx:2'})
        self.db.execute("""CREATE TRIGGER reject_commit BEFORE UPDATE OF status ON change_transaction
                           BEGIN SELECT RAISE(ABORT,'late failure'); END""")
        with self.assertRaises(sqlite3.IntegrityError):
            commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH, selected_indices=[2, 3])
        self.assertFalse(self.db.in_transaction)
        self.assertEqual(('proposed', None, None), self.transaction())
        self.assertEqual(1, self.row('item', 2)['event_id'])
        self.assertEqual([(1, 'old')], self.db.execute('SELECT id,title FROM event').fetchall())
        self.assertEqual([(i, raw, None) for i, raw in enumerate(operations, 1)],
                         self.db.execute('SELECT seq,forward_args,inverse_args FROM change_operation ORDER BY seq').fetchall())

    def test_explicit_null_is_rejected_and_legacy_call_remains_strict(self):
        operations = self.stage({'kind': 'RenameEvent', 'eventId': 1, 'title': 'new'})
        with self.assertRaises(ValueError):
            commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH, selected_indices=None)
        self.db.execute("UPDATE event SET updated_at=? WHERE id=1", (NOW,))
        with self.assertRaises(ValueError):
            commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH)
        self.assertEqual(('proposed', None, None), self.transaction())

    def test_changed_independent_reminders_block_delete_until_selection_is_revised(self):
        self.db.executemany(
            "INSERT INTO reminder(id,item_id,trigger_at,request_code,status,explicit,label) VALUES(?,2,?,?,?,?,?)",
            [(7, NOW, 7, 'scheduled', 1, 'materials'), (8, NOW, 8, 'scheduled', 0, None),
             (9, NOW, 9, 'canceled', 1, 'canceled')],
        )
        operations = self.stage({'kind': 'Attach', 'itemId': 2},
                                {'kind': 'SoftDelete', 'itemId': 2, 'deletedAt': NOW})
        rows = {**self.rows, 'reminders:2': [[7, NOW, 'materials', None, None]]}
        self.db.execute("UPDATE reminder SET label='changed' WHERE id=7")
        with self.assertRaises(ValueError):
            commit_proposal(self.db, 'tx', 'owner', operations, rows, NOW, HASH, selected_indices=[1, 2])
        self.assertEqual(('proposed', None, None), self.transaction())
        self.assertIsNone(self.row('item', 2)['deleted_at'])
        self.assertEqual({2}, commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH,
                                              selected_indices=[1]))
        self.assertEqual('changed', self.row('reminder', 7)['label'])
        self.assertEqual('scheduled', self.row('reminder', 7)['status'])

    def test_delete_snapshot_excludes_automatic_and_canceled_reminders(self):
        self.db.executemany(
            "INSERT INTO reminder(id,item_id,trigger_at,request_code,status,explicit) VALUES(?,2,?,?,?,?)",
            [(7, NOW, 7, 'scheduled', 1), (8, NOW, 8, 'scheduled', 0), (9, NOW, 9, 'canceled', 1)],
        )
        operations = self.stage({'kind': 'SoftDelete', 'itemId': 2, 'deletedAt': NOW})
        self.rows['reminders:2'] = [[7, NOW, None, None, None]]
        commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH, selected_indices=[1])
        self.assertEqual(NOW, self.row('item', 2)['deleted_at'])
        self.assertEqual('paused', self.row('reminder', 7)['status'])

    def test_incomplete_selected_undo_log_prevents_commit(self):
        self.rows['reminders:2'] = []
        operations = self.stage({'kind': 'RenameEvent', 'eventId': 1, 'title': 'skipped'},
                                {'kind': 'SoftDelete', 'itemId': 2, 'deletedAt': NOW})
        for operation in ('INSERT', 'UPDATE OF inverse_args'):
            with self.subTest(operation=operation):
                self.db.execute(f"""CREATE TRIGGER skip_row BEFORE {operation} ON change_operation
                                   BEGIN SELECT RAISE(IGNORE); END""")
                with self.assertRaises(ValueError):
                    commit_proposal(self.db, 'tx', 'owner', operations, self.rows, NOW, HASH, selected_indices=[2])
                self.assertEqual(('proposed', None, None), self.transaction())
                self.assertIsNone(self.row('item', 2)['deleted_at'])
                self.assertEqual(operations, [r[0] for r in self.db.execute(
                    'SELECT forward_args FROM change_operation ORDER BY seq')])
                self.db.execute('DROP TRIGGER skip_row')

    def test_selected_delete_or_merge_cannot_omit_the_confirmation_reminder_snapshot(self):
        self.db.execute("INSERT INTO item(id,title,type,due,created_at) VALUES(3,'second','memo',?1,?1)", (NOW,))
        operations = self.stage({'kind': 'SoftDelete', 'itemId': 2, 'deletedAt': NOW},
                                {'kind': 'MergeItem', 'sourceIds': [2, 3], 'title': 'merged', 'due': NOW, 'createdAt': NOW})
        rows = {**self.rows, 'item:3': self.row('item', 3), 'reminders:3': []}
        for index in (1, 2):
            with self.subTest(index=index), self.assertRaisesRegex(ValueError, 'confirmed reminders'):
                commit_proposal(self.db, 'tx', 'owner', operations, rows, NOW, HASH, selected_indices=[index])
        self.assertEqual(('proposed', None, None), self.transaction())
        self.assertEqual(self.rows['item:2'], self.row('item', 2))
