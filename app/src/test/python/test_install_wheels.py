import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'main/python/tools'))
import install_wheels as installer


class WheelPolicyTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def wheel(self, name, path, data=b'print(1)'):
        wheel = self.root / f'{name}-1.0-py3-none-any.whl'
        with zipfile.ZipFile(wheel, 'w') as archive:
            archive.writestr(path, data)
        return wheel

    def test_refuses_unsafe_or_shadowing_files(self):
        for path in ('/a', 'foo/../a', 'a\\b', 'foo.pth', 'pkg/lib.so', 'foo.pyc',
                     'pip/__init__.py', 'json.py', 'openpyxl/a.py', 'x.data/scripts/a'):
            with self.subTest(path=path), self.assertRaises(installer.Rejected):
                installer.inspect_files([self.wheel('demo', path)])
        with self.assertRaises(installer.Rejected):
            installer.inspect_files([self.wheel('demo', 'module', b'\x7fELF')])

    def test_no_file_collisions_across_wheels(self):
        a = self.wheel('demo', 'shared/a.py')
        b = self.wheel('second', 'shared/b.py')
        installer.inspect_files([a, b])
        with self.assertRaises(installer.Rejected):
            installer.inspect_files([a, self.wheel('second', 'shared/a.py')])

    def test_caps_expansion_before_install(self):
        with self.assertRaises(installer.Rejected):
            installer.inspect_files([self.wheel('demo', 'one.py', b'abcd')], max_bytes=3)

    def test_only_official_https_hosts(self):
        for bad in ('http://pypi.org/simple/', 'https://pypi.org@evil.com/',
                    'file:///a', 'https://evil.pypi.org', 'https://files.pythonhosted.org:80/a'):
            self.assertFalse(installer.allowed_url(bad))
        self.assertTrue(installer.allowed_url('https://files.pythonhosted.org/packages/example.whl'))
        self.assertTrue(installer.allowed_url('https://pypi.org/simple/demo/'))
