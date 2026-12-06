#!/usr/bin/env python3
"""Fixture tests for Task32 packager; fixtures are not CPython artifacts."""
import os, pathlib, subprocess, tempfile, unittest, zipfile
ROOT=pathlib.Path(__file__).resolve().parents[2]
SCRIPT=ROOT/'tools/termux/build_bootstrap.sh'
class PackagingFixtures(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.addCleanup(self.tmp.cleanup)
        self.base=pathlib.Path(self.tmp.name); self.ndk=self.base/'ndk'; self.ndk.mkdir()
        (self.ndk/'source.properties').write_text('Pkg.Revision = 28.2.13676358\n')
        self.stage=self.base/'stage'; (self.stage/'bin').mkdir(parents=True)
        (self.stage/'lib/python3').mkdir(parents=True)
        (self.stage/'bin/python3').write_bytes(b'fixture-not-cpython')
        (self.stage/'lib/python3/os.py').write_text('# fixture\n')
        (self.stage/'MANIFEST.sha256').write_text('fixture provenance; not CPython\n')
    def run_pack(self):
        return subprocess.run(['bash',str(SCRIPT),str(self.ndk),str(self.stage),str(self.base/'out')],capture_output=True,text=True)
    def test_plain_data_is_packaged_and_native_is_excluded(self):
        r=self.run_pack(); self.assertEqual(r.returncode,0,r.stderr)
        with zipfile.ZipFile(self.base/'out/bootstrap-arm64-v8a.zip') as z:
            self.assertEqual(set(z.namelist()),{'MANIFEST.sha256','lib/python3/os.py'})
    def test_repeat_build_is_byte_identical(self):
        self.assertEqual(self.run_pack().returncode,0)
        first=(self.base/'out/bootstrap-arm64-v8a.zip').read_bytes()
        self.assertEqual(self.run_pack().returncode,0)
        self.assertEqual(first,(self.base/'out/bootstrap-arm64-v8a.zip').read_bytes())
    def test_empty_standard_library_is_rejected_before_publishing(self):
        (self.stage/'lib/python3/os.py').unlink()
        r=self.run_pack(); self.assertNotEqual(r.returncode,0)
        self.assertIn('missing standard-library data',r.stderr)
        self.assertFalse((self.base/'out/bootstrap-arm64-v8a.zip').exists())
        self.assertFalse((self.base/'out/jniLibs/arm64-v8a/libpython3.so').exists())

    def test_reject_elf_disguised_as_stdlib_data(self):
        (self.stage/'lib/python3/bad.py').write_bytes(b'\x7fELFfixture')
        r=self.run_pack(); self.assertNotEqual(r.returncode,0)
        self.assertIn('native ELF',r.stderr)
if __name__=='__main__': unittest.main()
