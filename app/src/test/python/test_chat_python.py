import contextlib
import importlib.util
import io
from pathlib import Path
import unittest


path = Path(__file__).resolve().parents[2] / 'main/python/tools/chat_python.py'
spec = importlib.util.spec_from_file_location('chat_python', path)
chat = importlib.util.module_from_spec(spec)
spec.loader.exec_module(chat)


class ChatPythonTest(unittest.TestCase):
    def output(self, code, data=''):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            chat.run({'code': code, 'data': data})
        return out.getvalue().strip()

    def test_math_and_generator(self):
        self.assertEqual('338350 12.0', self.output(
            'import math\nprint(sum(n*n for n in range(1,101)), math.sqrt(144))'))

    def test_file_text_is_only_data(self):
        self.assertEqual('14', self.output('''import json
items = json.loads(data)
total = 0
for item in items:
    if item['valid']:
        total += item['amount']
print(total)''', '[{"valid":true,"amount":14},{"valid":false,"amount":99}]'))

    def test_rejects_non_calculation_operations(self):
        for statement in ('import os', 'import sys', 'open("other.txt")', 'exec(data)',
                          'print(data.__class__)', 'while True: pass', 'def f(): pass'):
            with self.subTest(statement=statement):
                with self.assertRaises((chat.Unsupported, KeyError)):
                    self.output(statement)

    def test_limits_work_before_expansion(self):
        for statement in ('print(2**100000)', 'print("a" * 1000000)',
                          'print(list(range(1000000000)))', 'print("%100000000s" % "x")',
                          'for x in range(1000):\n    for y in range(1000):\n        a = 1'):
            with self.subTest(statement=statement):
                with self.assertRaises(chat.Unsupported):
                    self.output(statement)
