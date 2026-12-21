import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[2] / 'main/python/tools/organize_stage_operation.py'
TX = '37788b8c-1744-4084-b0eb-e205c4e604d9'
OWNER = '4c350992-2926-4d55-834c-d38edbe2bf31'


class StageOperationTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name) / ('schedule #1%3F.db' if sys.platform == 'win32' else 'schedule #1?.db')
        self.db = sqlite3.connect(self.path)
        self.addCleanup(self.db.close)
        self.db.executescript('''
            CREATE TABLE change_transaction(id TEXT PRIMARY KEY, lifecycle_id TEXT, status TEXT, kind TEXT);
            CREATE TABLE change_operation(transaction_id TEXT, seq INTEGER, forward_sql TEXT,
                inverse_sql TEXT, forward_args TEXT, inverse_args TEXT, PRIMARY KEY(transaction_id, seq));
        ''')
        self.db.execute('INSERT INTO change_transaction VALUES (?, ?, ?, ?)', (TX, OWNER, 'proposed', 'organizer'))
        self.db.commit()

    def stage(self, seq=1, operation=None, owner=OWNER):
        if operation is None:
            operation = {'kind': 'CreateEvent', 'title': '亲子活动', 'createdAt': '2035-01-02T03:04:05.000Z'}
        return subprocess.run([sys.executable, str(SCRIPT), str(self.path), TX, owner, str(seq),
                               json.dumps(operation, ensure_ascii=False)], capture_output=True, text=True, timeout=10)

    def rows(self):
        return self.db.execute('SELECT seq, forward_sql, inverse_sql, forward_args, inverse_args FROM change_operation ORDER BY seq').fetchall()

    def test_records_only_staged_arguments_and_refuses_a_stale_sequence(self):
        result = self.stage()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({'seq': 1}, json.loads(result.stdout))
        self.assertNotEqual(0, self.stage().returncode)
        [(seq, forward, inverse, raw, undo)] = self.rows()
        self.assertEqual((1, '', '', None), (seq, forward, inverse, undo))
        self.assertEqual('亲子活动', json.loads(raw)['title'])
        second = self.stage(2, {'kind': 'Attach', 'itemId': 4, 'eventRef': TX + ':1'})
        self.assertEqual(0, second.returncode, second.stderr)
        self.assertEqual([1, 2], [r[0] for r in self.rows()])

    def test_rejects_noncurrent_or_nonproposed_transactions(self):
        self.assertNotEqual(0, self.stage(owner=TX).returncode)
        self.db.execute("UPDATE change_transaction SET status='applied'")
        self.db.commit()
        self.assertNotEqual(0, self.stage().returncode)
        self.assertEqual([], self.rows())

    def test_merge_and_split_must_stand_alone(self):
        merge = {'kind': 'MergeEvent', 'sourceIds': [1, 2], 'title': 'Combined', 'createdAt': '2035-01-02T03:04:05.000Z'}
        self.assertEqual(0, self.stage(operation=merge).returncode)
        self.assertNotEqual(0, self.stage(2).returncode)
        self.assertEqual(1, len(self.rows()))

    def test_unknown_operation_cannot_write(self):
        self.assertNotEqual(0, self.stage(operation={'kind': 'RunSql'}).returncode)
        self.assertEqual([], self.rows())
