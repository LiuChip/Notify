import importlib.util
from pathlib import Path
import sqlite3
import unittest

SCRIPT = Path(__file__).resolve().parents[2] / 'main/python/tools/organize_commit_guard.py'
TX = '37788b8c-1744-4084-b0eb-e205c4e604d9'
OWNER = '4c350992-2926-4d55-834c-d38edbe2bf31'
OP = '{"kind":"RenameEvent","eventId":1,"title":"新标题"}'


class CommitGuardTest(unittest.TestCase):
    def setUp(self):
        spec = importlib.util.spec_from_file_location('organize_commit_guard', SCRIPT)
        self.guard = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.guard)
        self.db = sqlite3.connect(':memory:', isolation_level=None)
        self.addCleanup(self.db.close)
        self.db.row_factory = sqlite3.Row
        self.db.executescript('''
            CREATE TABLE change_transaction(id TEXT, lifecycle_id TEXT, status TEXT, kind TEXT);
            CREATE TABLE change_operation(transaction_id TEXT, seq INTEGER, forward_args TEXT);
            CREATE TABLE event(id INTEGER, title TEXT);
            CREATE TABLE item(id INTEGER, event_id INTEGER, title TEXT);
            INSERT INTO event VALUES (1,'旧标题');
            INSERT INTO item VALUES (4,1,NULL), (2,1,'memo');
        ''')
        self.db.execute('INSERT INTO change_transaction VALUES (?,?,?,?)', (TX, OWNER, 'proposed', 'organizer'))
        self.db.execute('INSERT INTO change_operation VALUES (?,?,?)', (TX, 1, OP))
        self.rows = {'event:1': {'id': 1, 'title': '旧标题'}, 'item:4': {'id': 4, 'event_id': 1, 'title': None},
                     'children:1': [2, 4], 'event:9': None}
        self.db.execute('BEGIN IMMEDIATE')

    def check_guard(self, operations=None):
        self.guard.require_confirmed_snapshot(self.db, TX, OWNER, [OP] if operations is None else operations, self.rows)

    def test_exact_snapshot_is_accepted_without_schedule_mutation(self):
        self.check_guard()
        self.assertEqual('旧标题', self.db.execute('SELECT title FROM event WHERE id=1').fetchone()[0])

    def test_explicit_selection_cannot_fall_back_to_the_whole_proposal(self):
        operations = [{'kind': 'SoftDelete'}, {'kind': 'CreateItem'}]
        for invalid in (None, [], True, [True], [1.0], ['1'], [0], [-1], [3], [1, 1], [2, 1]):
            with self.subTest(selection=invalid), self.assertRaises(ValueError):
                self.guard.selected_operations(TX, operations, invalid)
        self.assertEqual([operations[1]], self.guard.selected_operations(TX, operations, [2]))

    def test_selection_rejects_missing_aliased_and_orphaned_group_dependencies(self):
        operations = [{'kind': 'CreateEvent'}, {'kind': 'CreateEvent'},
                      {'kind': 'Attach', 'eventRef': f'{TX}:1'},
                      {'kind': 'CreateItem', 'eventRef': f'{TX}:2'}]
        for invalid in ([1], [1, 2, 3], [3], [2, 3, 4]):
            with self.subTest(selection=invalid), self.assertRaises(ValueError):
                self.guard.selected_operations(TX, operations, invalid)
        self.assertEqual([operations[1], {'kind': 'CreateItem', 'eventRef': f'{TX}:1'}],
                         self.guard.selected_operations(TX, operations, [2, 4]))
        self.assertEqual(f'{TX}:2', operations[3]['eventRef'])
        self.assertEqual([operations[0]], self.guard.selected_operations(TX, operations[:1], [1]))

    def test_selection_cannot_bypass_standalone_merge_or_split(self):
        for kind in ('MergeEvent', 'SplitEvent'):
            with self.subTest(kind=kind), self.assertRaises(ValueError):
                self.guard.selected_operations(TX, [{'kind': kind}, {'kind': 'SoftDelete'}], [1])

    def test_optional_reminder_snapshot_accepts_an_absent_table_only_as_empty(self):
        self.rows['reminders:4'] = []
        self.guard.require_confirmed_snapshot(self.db, TX, OWNER, [OP], self.rows, selection=True)
        self.check_guard()
        self.rows['reminders:4'] = [[1, '2035-01-01', None, None, None]]
        with self.assertRaises(ValueError):
            self.check_guard()
        with self.assertRaises(ValueError):
            self.guard.require_confirmed_snapshot(self.db, TX, OWNER, [OP], self.rows, selection=True)

    def test_rejects_changed_operation_or_sequence(self):
        with self.assertRaises(ValueError):
            self.check_guard([OP.replace('新标题', 'other')])
        self.db.execute('UPDATE change_operation SET seq=2')
        with self.assertRaises(ValueError):
            self.check_guard()

    def test_rejects_changed_row_or_children(self):
        self.db.execute("UPDATE event SET title='changed' WHERE id=1")
        with self.assertRaises(ValueError):
            self.check_guard()
        self.db.execute("UPDATE event SET title='旧标题' WHERE id=1")
        self.db.execute('INSERT INTO item VALUES (9,1,NULL)')
        with self.assertRaises(ValueError):
            self.check_guard()

    def test_rejects_wrong_owner_unknown_target_kind_and_no_transaction(self):
        with self.assertRaises(ValueError):
            self.guard.require_confirmed_snapshot(self.db, TX, TX, [OP], self.rows)
        self.rows['sqlite_master:1'] = None
        with self.assertRaises(ValueError):
            self.check_guard()
        del self.rows['sqlite_master:1']
        self.db.rollback()
        with self.assertRaises(ValueError):
            self.check_guard()
