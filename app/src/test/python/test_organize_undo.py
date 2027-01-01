from contextlib import closing
import hashlib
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
from tools.organize_undo import undo_applied

APPLIED = '2035-01-02T00:00:00.000Z'
UNDONE = '2035-01-03T00:00:00.000Z'
TOKEN = 'organizer-token-撤销'
TOKEN_HASH = hashlib.sha256(TOKEN.encode()).hexdigest()


class OrganizerUndoTest(unittest.TestCase):
    def setUp(self):
        helper = SRC / 'java/com/example/qqaihelper/data/ScheduleDbHelper.kt'
        self.db = sqlite3.connect(':memory:', isolation_level=None)
        self.addCleanup(self.db.close)
        self.db.execute('PRAGMA foreign_keys=ON')
        self.db.executescript(';'.join(re.findall(
            r'CREATE TABLE (?:event|item|reminder|audit_log|change_transaction|change_operation) \(\n.*?\n\s*\)',
            re.sub(r'\$\{if \(version >= 3\) .*?\}', ', kind TEXT NOT NULL, undo_token_hash TEXT, lifecycle_id TEXT',
                   helper.read_text()), re.S)))
        self.db.execute("INSERT INTO event(id,title,created_at) VALUES(1,'old event',?)", (APPLIED,))
        self.db.execute("INSERT INTO item(id,event_id,title,type,due,due_at,created_at) VALUES(2,1,'task','task',?1,?1,?)", (UNDONE, APPLIED))
        self.db.execute("INSERT INTO change_transaction(id,kind,lifecycle_id,status,created_at) VALUES('tx','organizer','owner','proposed',?)", (APPLIED,))

    def row(self, table, row_id):
        cursor = self.db.execute(f'SELECT * FROM {table} WHERE id=?', (row_id,))
        row = cursor.fetchone()
        return None if row is None else dict(zip((column[0] for column in cursor.description), row))

    def stage(self, *operations):
        encoded = [json.dumps(operation) for operation in operations]
        self.db.executemany("INSERT INTO change_operation(transaction_id,seq,forward_args,forward_sql,inverse_sql) VALUES('tx',?,?,'','')",
                            enumerate(encoded, 1))
        return encoded

    def commit(self, *operations):
        rows = {f'{table}:{row_id}': self.row(table, row_id)
                for table in ('event', 'item')
                for (row_id,) in self.db.execute(f'SELECT id FROM {table}')}
        rows.update({f'children:{event_id}': [row[0] for row in self.db.execute(
            'SELECT id FROM item WHERE event_id=? ORDER BY id', (event_id,))]
                     for (event_id,) in self.db.execute('SELECT id FROM event')})
        return commit_proposal(self.db, 'tx', 'owner', self.stage(*operations), rows, APPLIED, TOKEN_HASH)

    def transaction(self):
        return self.db.execute("SELECT status, rolled_back_at, undo_token_hash FROM change_transaction WHERE id='tx'").fetchone()

    def undo(self, token=TOKEN):
        return undo_applied(self.db, 'tx', token, UNDONE)

    def test_selected_move_compacts_refs_and_only_undoes_the_confirmed_rows(self):
        self.db.execute("INSERT INTO item(id,title,type,due,created_at) VALUES(3,'other','task',?1,?1)", (UNDONE,))
        operations = self.stage(
            {'kind': 'CreateEvent', 'title': 'unused', 'createdAt': APPLIED},
            {'kind': 'Attach', 'itemId': 3, 'eventRef': 'tx:1'},
            {'kind': 'CreateEvent', 'title': '课程设计', 'createdAt': APPLIED},
            {'kind': 'Attach', 'itemId': 2, 'eventRef': 'tx:3'},
            {'kind': 'CreateItem', 'title': '答辩', 'eventRef': 'tx:3', 'createdAt': APPLIED, 'due': UNDONE},
        )
        rows = {'item:2': self.row('item', 2), 'event:1': self.row('event', 1)}
        self.db.execute('UPDATE item SET updated_at=? WHERE id=2', (APPLIED,))
        self.db.execute('UPDATE event SET updated_at=? WHERE id=1', (APPLIED,))
        before = self.row('item', 2)
        affected = commit_proposal(self.db, 'tx', 'owner', operations, rows, APPLIED, TOKEN_HASH,
                                   selected_indices=[3, 4, 5])
        self.assertEqual({2, 4}, affected)
        self.assertIsNone(rows['item:2']['updated_at'])
        self.assertEqual([(1, 'old event'), (2, '课程设计')],
                         self.db.execute('SELECT id,title FROM event ORDER BY id').fetchall())
        self.assertEqual([(2, 2), (3, None), (4, 2)],
                         self.db.execute('SELECT id,event_id FROM item ORDER BY id').fetchall())
        log = [(seq, json.loads(raw).get('eventRef'), json.loads(inverse))
               for seq, raw, inverse in self.db.execute(
                   'SELECT seq,forward_args,inverse_args FROM change_operation ORDER BY seq')]
        self.assertEqual([(1, None), (2, 'tx:1'), (3, 'tx:1')], [(seq, ref) for seq, ref, _ in log])
        self.assertEqual(APPLIED, log[0][2]['eventUndo']['1']['before']['updated_at'])
        self.assertEqual(before, log[1][2]['beforeItem'])
        self.db.execute("UPDATE item SET title='another conversation' WHERE id=3")
        self.assertEqual({2, 4}, self.undo())
        self.assertEqual(before, self.row('item', 2))
        self.assertEqual('another conversation', self.row('item', 3)['title'])
        self.assertIsNone(self.row('item', 4))
        self.assertIsNone(self.row('event', 2))
        self.assertIsNone(self.undo())

    def test_selected_undo_cannot_overwrite_a_later_edit(self):
        operations = self.stage({'kind': 'RenameEvent', 'eventId': 1, 'title': 'skipped'},
                                {'kind': 'Attach', 'itemId': 2, 'eventRef': None})
        rows = {'item:2': self.row('item', 2), 'event:1': self.row('event', 1)}
        commit_proposal(self.db, 'tx', 'owner', operations, rows, APPLIED, TOKEN_HASH, selected_indices=[2])
        self.db.execute("UPDATE item SET title='edited after approval' WHERE id=2")
        self.assertIsNone(self.undo())
        self.assertEqual('applied', self.transaction()[0])
        self.assertEqual('edited after approval', self.row('item', 2)['title'])
        self.assertIsNone(self.row('item', 2)['event_id'])
        self.assertEqual('old event', self.row('event', 1)['title'])

    def test_cli_uses_private_request_and_reports_applied_and_stale(self):
        self.commit({'kind': 'RenameEvent', 'eventId': 1, 'title': 'new title'})
        with tempfile.TemporaryDirectory() as root:
            database = Path(root) / 'schedule.db'
            with closing(sqlite3.connect(database)) as copy:
                self.db.backup(copy)
            request = Path(root) / 'request.json'
            request.write_text(json.dumps(dict(transaction_id='tx', token=TOKEN, now=UNDONE)), encoding='utf-8')
            args = [sys.executable, '-B', str(SRC / 'python/tools/organize_undo.py'), str(database), str(request)]
            result = subprocess.run(args, capture_output=True, text=True, timeout=5, check=True)
            self.assertEqual({'item_ids': [2]}, json.loads(result.stdout))
            result = subprocess.run(args, capture_output=True, text=True, timeout=5, check=True)
            self.assertEqual({'item_ids': None}, json.loads(result.stdout))

    def test_undo_restores_event_and_atomically_requeues_its_tasks(self):
        before = self.row('event', 1)
        self.commit({'kind': 'RenameEvent', 'eventId': 1, 'title': 'new title'})
        generation, = self.db.execute('SELECT generation FROM reminder_recovery WHERE item_id=2').fetchone()

        self.assertEqual({2}, self.undo())
        self.assertEqual(before, self.row('event', 1))
        self.assertEqual(('rolled_back', UNDONE, None), self.transaction())
        new_generation, = self.db.execute('SELECT generation FROM reminder_recovery WHERE item_id=2').fetchone()
        self.assertNotEqual(generation, new_generation)
        self.assertFalse(self.db.in_transaction)

    def test_undo_attach_keeps_reopened_task_visible(self):
        self.db.execute("UPDATE event SET status='archived' WHERE id=1")
        self.db.execute("UPDATE item SET done=1 WHERE id=2")
        self.db.execute("INSERT INTO item(id,title,type,due,due_at,created_at) VALUES(3,'incoming','task',?1,?1,?)", (UNDONE, APPLIED))
        self.commit({'kind': 'Attach', 'itemId': 3, 'eventRef': '1'})
        self.assertEqual('active', self.row('event', 1)['status'])
        # Reopening an untouched child leaves the already-active event row unchanged.
        self.db.execute("UPDATE item SET done=0, updated_at=? WHERE id=2", (UNDONE,))
        reopened = self.row('item', 2)
        generation, = self.db.execute('SELECT generation FROM reminder_recovery WHERE item_id=2').fetchone()

        self.assertEqual({2, 3}, self.undo())
        self.assertEqual('active', self.row('event', 1)['status'])
        self.assertEqual(reopened, self.row('item', 2))
        self.assertIsNone(self.row('item', 3)['event_id'])
        new_generation, = self.db.execute('SELECT generation FROM reminder_recovery WHERE item_id=2').fetchone()
        self.assertNotEqual(generation, new_generation)

    def test_undo_recreates_restored_reminders_using_undo_timestamp(self):
        self.db.execute('UPDATE item SET event_id=NULL WHERE id=2')
        self.db.execute("INSERT INTO item(id,title,type,due,due_at,created_at) VALUES(3,'overdue','task',?1,?1,?)", (APPLIED, APPLIED))
        self.commit({'kind': 'SoftDelete', 'itemId': 2, 'deletedAt': APPLIED},
                    {'kind': 'SoftDelete', 'itemId': 3, 'deletedAt': APPLIED})

        self.assertEqual({2, 3}, self.undo())
        self.assertEqual([(2, UNDONE, 2, 'scheduled')], self.db.execute(
            'SELECT item_id, trigger_at, request_code, status FROM reminder').fetchall())
        self.assertEqual([(2,), (3,)], self.db.execute('SELECT item_id FROM reminder_recovery ORDER BY item_id').fetchall())

    def test_undo_keeps_event_with_overdue_task_active(self):
        self.db.execute('UPDATE item SET due=?1, due_at=?1 WHERE id=2', (APPLIED,))
        self.commit({'kind': 'RenameEvent', 'eventId': 1, 'title': 'new title'})
        self.assertEqual({2}, self.undo())
        self.assertEqual('active', self.row('event', 1)['status'])

    def test_undo_recomputes_archive_for_finished_schedule_at_undo_time(self):
        self.db.execute("UPDATE item SET type='schedule', due=?1, due_at=?1 WHERE id=2", (APPLIED,))
        self.commit({'kind': 'RenameEvent', 'eventId': 1, 'title': 'new title'})
        self.assertEqual('active', self.row('event', 1)['status'])

        # The schedule became ineligible. Cancel its old alarm as part of recovery.
        self.assertEqual({2}, self.undo())
        self.assertEqual([], self.db.execute("SELECT id FROM reminder WHERE item_id=2").fetchall())
        self.assertEqual('old event', self.row('event', 1)['title'])
        self.assertEqual('archived', self.row('event', 1)['status'])

    def test_undo_preserves_manual_archive_of_event_with_effective_task(self):
        self.db.execute("UPDATE event SET status='archived', updated_at=? WHERE id=1", (APPLIED,))
        self.db.execute("INSERT INTO audit_log(action,reason,created_at) VALUES('event_archive','event_id=1',?)", (APPLIED,))
        self.commit({'kind': 'RenameEvent', 'eventId': 1, 'title': 'new title'})

        self.assertEqual({2}, self.undo())
        self.assertEqual('old event', self.row('event', 1)['title'])
        self.assertEqual('archived', self.row('event', 1)['status'])

    def test_undo_reverses_staged_creation_and_repeated_item_edits(self):
        before_event = self.row('event', 1)
        before_item = self.row('item', 2)
        self.commit({'kind': 'CreateEvent', 'title': 'new event', 'createdAt': APPLIED},
                    {'kind': 'CreateItem', 'title': 'new task', 'eventRef': 'tx:1', 'due': APPLIED, 'createdAt': APPLIED},
                    {'kind': 'Attach', 'itemId': 2, 'eventRef': 'tx:1'},
                    {'kind': 'SoftDelete', 'itemId': 2, 'deletedAt': APPLIED})

        self.assertEqual({2, 3}, self.undo())
        self.assertEqual(before_event, self.row('event', 1))
        self.assertEqual(before_item, self.row('item', 2))
        self.assertIsNone(self.row('event', 2))
        self.assertIsNone(self.row('item', 3))
        self.assertEqual([(2,), (3,)], self.db.execute('SELECT item_id FROM reminder_recovery ORDER BY item_id').fetchall())

    def test_undo_merge_item_restores_sources_and_requeues_each_id(self):
        self.db.execute("INSERT INTO item(id,title,type,due,created_at) VALUES(3,'memo','memo',?,?)", (APPLIED, APPLIED))
        before = {item_id: self.row('item', item_id) for item_id in (2, 3)}
        self.commit({'kind': 'MergeItem', 'sourceIds': [2, 3, 2], 'title': 'merged', 'due': APPLIED, 'createdAt': APPLIED})

        self.assertEqual({2, 3, 4}, self.undo())
        self.assertEqual(before, {item_id: self.row('item', item_id) for item_id in before})
        self.assertIsNone(self.row('item', 4))
        self.assertEqual([(2,), (3,), (4,)], self.db.execute('SELECT item_id FROM reminder_recovery ORDER BY item_id').fetchall())

    def test_undo_merge_event_restores_source_membership(self):
        self.db.execute("INSERT INTO event(id,title,created_at) VALUES(3,'second event',?)", (APPLIED,))
        self.db.execute("INSERT INTO item(id,event_id,title,type,due,due_at,created_at) VALUES(5,3,'second task','task',?1,?1,?)", (UNDONE, APPLIED))
        before_events = {event_id: self.row('event', event_id) for event_id in (1, 3)}
        before_items = {item_id: self.row('item', item_id) for item_id in (2, 5)}
        self.commit({'kind': 'MergeEvent', 'sourceIds': [1, 3], 'title': 'merged event', 'createdAt': APPLIED})

        self.assertEqual({2, 5}, self.undo())
        self.assertIsNone(self.row('event', 4))
        self.assertEqual(before_events, {event_id: self.row('event', event_id) for event_id in before_events})
        self.assertEqual(before_items, {item_id: self.row('item', item_id) for item_id in before_items})

    def test_undo_split_restores_merged_event_membership(self):
        self.db.execute("INSERT INTO event(id,title,created_at) VALUES(3,'second event',?)", (APPLIED,))
        self.db.execute("INSERT INTO item(id,event_id,title,type,due,due_at,created_at) VALUES(5,3,'second task','task',?1,?1,?)", (APPLIED, APPLIED))
        self.commit({'kind': 'MergeEvent', 'sourceIds': [1, 3], 'title': 'merged event', 'createdAt': APPLIED})
        self.db.execute("DELETE FROM change_operation WHERE transaction_id='tx'")
        self.db.execute("UPDATE change_transaction SET status='proposed' WHERE id='tx'")
        before_events = {event_id: self.row('event', event_id) for event_id in (1, 3, 4)}
        before_items = {item_id: self.row('item', item_id) for item_id in (2, 5)}
        self.commit({'kind': 'SplitEvent', 'eventId': 4})

        self.assertEqual({2, 5}, self.undo())
        self.assertEqual(before_events, {event_id: self.row('event', event_id) for event_id in before_events})
        self.assertEqual(before_items, {item_id: self.row('item', item_id) for item_id in before_items})

    def test_missing_event_undo_refuses_to_restore_item(self):
        self.commit({'kind': 'SoftDelete', 'itemId': 2, 'deletedAt': APPLIED})
        inverse, = self.db.execute('SELECT inverse_args FROM change_operation').fetchone()
        inverse = json.loads(inverse)
        del inverse['eventUndo']
        self.db.execute('UPDATE change_operation SET inverse_args=?', (json.dumps(inverse),))
        outbox = self.db.execute('SELECT * FROM reminder_recovery').fetchall()
        applied = self.row('item', 2)

        self.assertIsNone(self.undo())
        self.assert_unchanged(applied, outbox)

    def test_undo_repeated_attach_validates_intermediate_destination(self):
        self.db.execute("INSERT INTO event(id,title,created_at) VALUES(3,'intermediate',?)", (APPLIED,))
        self.commit({'kind': 'Attach', 'itemId': 2, 'eventRef': '3'},
                    {'kind': 'Attach', 'itemId': 2, 'eventRef': None})

        self.assertEqual({2}, self.undo())
        self.assertEqual(1, self.row('item', 2)['event_id'])

    def test_inconsistent_before_membership_rolls_back_restores(self):
        self.commit({'kind': 'Attach', 'itemId': 2, 'eventRef': None})
        inverse, = self.db.execute('SELECT inverse_args FROM change_operation').fetchone()
        inverse = json.loads(inverse)
        inverse['eventUndo']['1']['beforeChildren'] = []
        self.db.execute('UPDATE change_operation SET inverse_args=?', (json.dumps(inverse),))
        applied = self.row('item', 2)
        outbox = self.db.execute('SELECT * FROM reminder_recovery').fetchall()

        self.assertIsNone(self.undo())
        self.assert_unchanged(applied, outbox)

    def assert_unchanged(self, applied, outbox):
        self.assertEqual(applied, self.row('item', 2))
        self.assertEqual(('applied', None, TOKEN_HASH), self.transaction())
        self.assertEqual(outbox, self.db.execute('SELECT * FROM reminder_recovery').fetchall())
        self.assertFalse(self.db.in_transaction)

    def test_created_event_cannot_keep_a_child_after_reverse_actions(self):
        self.commit({'kind': 'CreateEvent', 'title': 'new event', 'createdAt': APPLIED},
                    {'kind': 'Attach', 'itemId': 2, 'eventRef': 'tx:1'})
        inverse, = self.db.execute('SELECT inverse_args FROM change_operation WHERE seq=2').fetchone()
        inverse = json.loads(inverse)
        inverse['beforeItem']['event_id'] = 2
        self.db.execute('UPDATE change_operation SET inverse_args=? WHERE seq=2', (json.dumps(inverse),))
        # Adjust remaining inverse metadata to simulate consistent-looking corrupt snapshots.
        inverse, = self.db.execute('SELECT inverse_args FROM change_operation WHERE seq=1').fetchone()
        inverse = json.loads(inverse)
        del inverse['eventUndo']['1']
        self.db.execute('UPDATE change_operation SET inverse_args=? WHERE seq=1', (json.dumps(inverse),))
        applied = self.row('item', 2)
        outbox = self.db.execute('SELECT * FROM reminder_recovery').fetchall()
        self.assertIsNone(self.undo())
        self.assertIsNotNone(self.row('event', 2))
        self.assert_unchanged(applied, outbox)

    def test_json_null_inverse_is_stale(self):
        self.commit({'kind': 'SoftDelete', 'itemId': 2, 'deletedAt': APPLIED})
        self.db.execute("UPDATE change_operation SET inverse_args='null'")
        applied = self.row('item', 2)
        outbox = self.db.execute('SELECT * FROM reminder_recovery').fetchall()
        self.assertIsNone(self.undo())
        self.assert_unchanged(applied, outbox)

    def test_wrong_token_is_stale_and_valid_token_is_single_use(self):
        self.commit({'kind': 'SoftDelete', 'itemId': 2, 'deletedAt': APPLIED})
        applied = self.row('item', 2)
        outbox = self.db.execute('SELECT * FROM reminder_recovery').fetchall()
        self.assertIsNone(self.undo(TOKEN_HASH))
        self.assert_unchanged(applied, outbox)
        self.assertEqual({2}, self.undo())
        restored_outbox = self.db.execute('SELECT * FROM reminder_recovery').fetchall()
        self.assertIsNone(self.undo())
        self.assertEqual(restored_outbox, self.db.execute('SELECT * FROM reminder_recovery').fetchall())

    def test_live_membership_change_blocks_entire_undo(self):
        self.commit({'kind': 'CreateEvent', 'title': 'new event', 'createdAt': APPLIED},
                    {'kind': 'Attach', 'itemId': 2, 'eventRef': 'tx:1'})
        self.db.execute("INSERT INTO item(id,event_id,title,type,due,due_at,created_at) VALUES(5,2,'later','task',?1,?1,?)", (APPLIED, APPLIED))
        applied = self.row('item', 2)
        outbox = self.db.execute('SELECT * FROM reminder_recovery').fetchall()
        self.assertIsNone(self.undo())
        self.assertEqual(2, self.row('item', 5)['event_id'])
        self.assertIsNotNone(self.row('event', 2))
        self.assert_unchanged(applied, outbox)

    def test_one_changed_item_blocks_undo_of_other_items(self):
        self.commit({'kind': 'SoftDelete', 'itemId': 2, 'deletedAt': APPLIED},
                    {'kind': 'CreateItem', 'title': 'new task', 'due': APPLIED, 'createdAt': APPLIED})
        self.db.execute("UPDATE item SET title='later edit' WHERE id=3")
        applied = self.row('item', 2)
        outbox = self.db.execute('SELECT * FROM reminder_recovery').fetchall()
        self.assertIsNone(self.undo())
        self.assertEqual('later edit', self.row('item', 3)['title'])
        self.assert_unchanged(applied, outbox)

    def test_outbox_error_rolls_back_inverse_and_preserves_authorization(self):
        self.commit({'kind': 'SoftDelete', 'itemId': 2, 'deletedAt': APPLIED})
        applied = self.row('item', 2)
        applied_event = self.row('event', 1)
        outbox = self.db.execute('SELECT * FROM reminder_recovery').fetchall()
        self.db.execute("CREATE TRIGGER reject_recovery BEFORE INSERT ON reminder_recovery "
                        "BEGIN SELECT RAISE(ABORT, 'outbox write failed'); END")
        with self.assertRaisesRegex(sqlite3.IntegrityError, 'outbox write failed'):
            self.undo()
        self.assertEqual(applied_event, self.row('event', 1))
        self.assertEqual([], self.db.execute('SELECT * FROM reminder').fetchall())
        self.assert_unchanged(applied, outbox)

    def test_undo_reads_kotlin_apply_inverse_without_python_commit(self):
        before_event, before_item = self.row('event', 1), self.row('item', 2)
        self.stage({'kind': 'Attach', 'itemId': 2}, {'kind': 'RenameEvent', 'eventId': 1, 'title': 'renamed'})
        self.db.execute('UPDATE item SET event_id=NULL WHERE id=2')
        self.db.execute("UPDATE event SET title='renamed' WHERE id=1")
        after_event = self.row('event', 1)
        attach = {'beforeItem': before_item, 'afterItem': self.row('item', 2), 'afterEventId': None,
                  'eventUndo': {'1': {'before': before_event, 'after': after_event,
                                      'beforeChildren': [2], 'afterChildren': []}}}
        # Kotlin embeds the same fields in a different order and omits the null eventRef.
        rename = {'beforeEvent': before_event, 'afterEvent': after_event, 'afterChildren': []}
        self.db.executemany('UPDATE change_operation SET inverse_args=? WHERE seq=?',
                            [(json.dumps(attach, sort_keys=True), 1), (json.dumps(rename), 2)])
        self.db.execute("UPDATE change_transaction SET status='applied', applied_at=?, undo_token_hash=?", (APPLIED, TOKEN_HASH))

        self.assertEqual({2}, self.undo())
        self.assertEqual(before_event, self.row('event', 1))
        self.assertEqual(before_item, self.row('item', 2))
        self.assertEqual([(2,)], self.db.execute('SELECT item_id FROM reminder_recovery').fetchall())
