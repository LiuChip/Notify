#!/usr/bin/env python3
"""Fixture tests for Task32 packager; fixtures are not CPython artifacts."""
import hashlib, os, pathlib, subprocess, tempfile, unittest, zipfile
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
        (self.stage/'lib/python3/python314.zip').write_text('# fixture\n')
        records = ['# fixture provenance; not CPython']
        for name in ('bin/python3', 'lib/python3/python314.zip'):
            digest = hashlib.sha256((self.stage/name).read_bytes()).hexdigest()
            records.append(f'{digest}  {name}')
        (self.stage/'MANIFEST.sha256').write_text('\n'.join(records) + '\n')

    def test_manifest_requires_exact_staged_inputs(self):
        manifest = self.stage/'MANIFEST.sha256'
        original = manifest.read_text()
        first = original.splitlines()[1]
        for contents in ('', '# metadata only\n', original + first + '\n',
                         original + first.replace('bin/python3', 'bin/missing') + '\n',
                         original.replace(first[:64], '0'*64), original.replace('  bin/', ' bin/')):
            with self.subTest(contents=contents):
                manifest.write_text(contents)
                result = self.run_pack()
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('MANIFEST.sha256', result.stderr)
                self.assertFalse((self.base/'out/bootstrap-arm64-v8a.zip').exists())

    def test_manifest_rejects_changed_or_unlisted_python_data(self):
        for name in ('new.py', 'python314.zip'):
            with self.subTest(name=name):
                entry = self.stage/'lib/python3'/name
                entry.write_bytes(b'changed')
                result = self.run_pack()
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('MANIFEST.sha256', result.stderr)
                self.assertFalse((self.base/'out/bootstrap-arm64-v8a.zip').exists())
                entry.unlink()

    def run_pack(self):
        return subprocess.run(['bash',str(SCRIPT),str(self.ndk),str(self.stage),str(self.base/'out')],capture_output=True,text=True)
    def test_plain_data_is_packaged_and_native_is_excluded(self):
        r=self.run_pack(); self.assertEqual(r.returncode,0,r.stderr)
        with zipfile.ZipFile(self.base/'out/bootstrap-arm64-v8a.zip') as z:
            self.assertEqual(set(z.namelist()),{'MANIFEST.sha256','lib/python3/python314.zip'})
    def test_repeat_build_is_byte_identical(self):
        self.assertEqual(self.run_pack().returncode,0)
        first=(self.base/'out/bootstrap-arm64-v8a.zip').read_bytes()
        self.assertEqual(self.run_pack().returncode,0)
        self.assertEqual(first,(self.base/'out/bootstrap-arm64-v8a.zip').read_bytes())
    def test_packager_rejects_library_without_runtime_archive(self):
        (self.stage/'lib/python3/python314.zip').unlink()
        (self.stage/'lib/python3/os.py').write_text('# loose library module\n')
        result = self.run_pack()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('missing runtime standard-library archive', result.stderr)
        self.assertFalse((self.base/'out/bootstrap-arm64-v8a.zip').exists())

    def test_verifier_rejects_library_without_runtime_archive(self):
        self.assertEqual(self.run_pack().returncode, 0)
        archive = self.base/'out/bootstrap-arm64-v8a.zip'
        with zipfile.ZipFile(archive, 'w') as z:
            z.writestr('MANIFEST.sha256', 'fixture\n')
            z.writestr('lib/python3/os.py', '# loose library module\n')
        digest = hashlib.sha256(archive.read_bytes()).hexdigest()
        archive.with_suffix('.zip.sha256').write_text(f'{digest}  {archive.name}\n')
        result = self.run_verify('  LOAD 0x4000\n')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('missing runtime standard-library archive', result.stderr)

    def test_empty_standard_library_is_rejected_before_publishing(self):
        (self.stage/'lib/python3/python314.zip').unlink()
        r=self.run_pack(); self.assertNotEqual(r.returncode,0)
        self.assertIn('missing standard-library data',r.stderr)
        self.assertFalse((self.base/'out/bootstrap-arm64-v8a.zip').exists())
        self.assertFalse((self.base/'out/jniLibs/arm64-v8a/libpython3.so').exists())

    def test_verifier_rejects_zip_with_only_library_directories(self):
        self.assertEqual(self.run_pack().returncode, 0)
        out = self.base/'out'
        archive = out/'bootstrap-arm64-v8a.zip'
        with zipfile.ZipFile(archive, 'w') as z:
            z.writestr('MANIFEST.sha256', 'fixture provenance; not CPython\n')
            z.writestr('lib/python3/', '')
        digest = hashlib.sha256(archive.read_bytes()).hexdigest()
        (out/'bootstrap-arm64-v8a.zip.sha256').write_text(f'{digest}  {archive.name}\n')
        result = self.run_verify('  LOAD 0x4000\n')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('ZIP missing standard-library data', result.stderr)

    def run_verify(self, segments='  LOAD 0x4000\n', interpreter='/system/bin/linker64',
                   *, libraries=None):
        # Simulate llvm-readelf output for each input path using plain fixture files.
        readelf = self.base/'llvm-readelf'
        readelf.write_text('#!/bin/sh\nfor artifact do :; done\n'
                           'cat "$FIXTURE_ELF_REPORTS/${artifact##*/}.txt"\n')
        readelf.chmod(0o755)
        reports = self.base/'elf-reports'
        reports.mkdir(exist_ok=True)
        loader = (f'  INTERP 0x0\n      [Requesting program interpreter: {interpreter}]\n'
                  if interpreter else '')
        (reports/'libpython3.so.txt').write_text('Machine: AArch64\nType: DYN (PIE)\n'+segments+loader)
        for name, report in (libraries or {}).items():
            (reports/f'{name}.txt').write_text(report)
        env = dict(os.environ, PATH=f'{self.base}{os.pathsep}{os.environ["PATH"]}',
                   FIXTURE_ELF_REPORTS=str(reports))
        verifier = SCRIPT.with_name('verify_bootstrap.sh')
        return subprocess.run(['bash', str(verifier), str(self.base/'out')],
                              env=env, capture_output=True, text=True)

    def test_verifier_rejects_invalid_elf_in_unreferenced_module(self):
        self.assertEqual(self.run_pack().returncode, 0)
        name = 'libmodule.so'
        native = self.base/'out/jniLibs/arm64-v8a'
        (native/name).write_bytes(b'fixture module')
        for report, error in (
            ('Machine: AMD x86-64\nType: DYN\n  LOAD 0x4000\n  AArch64 fixture note\n',
             'ELF is not AArch64'),
            ('Machine: AArch64\nType: EXEC\n  LOAD 0x4000\n  DYNAMIC 0x4000\n',
             'ELF is not ET_DYN'),
            ('Machine: AArch64\nType: DYN\n', 'ELF has no LOAD segments'),
            ('Machine: AArch64\nType: DYN\n  LOAD 0x4000\n  LOAD 0x1000\n',
             'Invalid LOAD segment alignment'),
            ('Machine: AArch64\nType: DYN\n  LOAD 0x4000\n  INTERP 0x0\n'
             '      [Requesting program interpreter: /system/bin/linker64]\n',
             'Unexpected program interpreter'),
        ):
            with self.subTest(error=error):
                result = self.run_verify(libraries={name: report})
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(name, result.stderr)
                self.assertIn(error, result.stderr)

    def test_verifier_rejects_invalid_packaged_paths(self):
        self.assertEqual(self.run_pack().returncode, 0)
        out = self.base/'out'
        jni = out/'jniLibs'
        native = jni/'arm64-v8a'
        outside = self.base/'outside.so'
        outside.write_bytes(b'fixture outside library')
        for entry, kind in (
            (native/'liblinked.so', 'link'),
            (native/'libdangling.so', 'dangling link'),
            (native/'libversioned.so.1', 'file'),
            (native/'libmodule with spaces.so', 'file'),
            (native/'nested', 'directory'),
            (jni/'armeabi-v7a', 'directory'),
            (jni/'stray.txt', 'file'),
        ):
            with self.subTest(entry=entry):
                if kind.endswith('link'):
                    entry.symlink_to(outside if kind == 'link' else self.base/'missing.so')
                elif kind == 'directory':
                    entry.mkdir()
                else:
                    entry.write_bytes(b'fixture extra entry')
                try:
                    result = self.run_verify()
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(f'Unsupported native payload path: {entry.relative_to(out)}',
                                  result.stderr)
                finally:
                    if kind == 'directory':
                        entry.rmdir()
                    else:
                        entry.unlink()

    def test_verifier_rejects_linked_packaged_directories(self):
        self.assertEqual(self.run_pack().returncode, 0)
        out = self.base/'out'
        for relative in ('jniLibs', 'jniLibs/arm64-v8a'):
            with self.subTest(relative=relative):
                entry = out/relative
                outside = self.base/'outside-directory'
                entry.rename(outside)
                entry.symlink_to(outside, target_is_directory=True)
                try:
                    result = self.run_verify()
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(f'Unsupported native payload path: {relative}', result.stderr)
                finally:
                    entry.unlink()
                    outside.rename(entry)

    def test_verifier_rejects_unbundled_launcher_dependency(self):
        self.assertEqual(self.run_pack().returncode, 0)
        needed = '  LOAD 0x4000\n  0x1 (NEEDED) Shared library: [libpython3.14.so]\n'
        result = self.run_verify(needed)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Missing launcher dependency: libpython3.14.so', result.stderr)

    def test_verifier_accepts_system_and_bundled_launcher_dependencies(self):
        self.assertEqual(self.run_pack().returncode, 0)
        native = self.base/'out/jniLibs/arm64-v8a'
        (native/'libpython3.14.so').write_bytes(b'fixture dependency')
        needed = ('  LOAD 0x4000\n'
                  '  0x1 (NEEDED) Shared library: [libc.so]\n'
                  '  0x1 (NEEDED) Shared library: [libpython3.14.so]\n')
        library = 'Machine: AArch64\nType: DYN (Shared object file)\n  LOAD 0x8000\n'
        result = self.run_verify(needed, libraries={'libpython3.14.so': library})
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_verifier_requires_dependency_closure_for_all_packaged_elfs(self):
        self.assertEqual(self.run_pack().returncode, 0)
        out = self.base/'out'
        native = out/'jniLibs/arm64-v8a'
        launcher_segments = '  LOAD 0x4000\n  0x1 (NEEDED) Shared library: [libcore.so]\n'
        library_header = 'Machine: AArch64\nType: DYN (Shared object file)\n  LOAD 0x4000\n'
        library_reports = {'libcore.so': library_header, 'libmodule.so': library_header}
        for name in library_reports:
            (native/name).write_bytes(b'fixture library')
        missing = 'libother.so'
        for name in library_reports:
            with self.subTest(name=name):
                reports = dict(library_reports)
                reports[name] += f'  0x1 (NEEDED) Shared library: [{missing}]\n'
                result = self.run_verify(launcher_segments, libraries=reports)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(name, result.stderr)
                self.assertIn(f'Missing dependency: {missing}', result.stderr)

        library_reports['libcore.so'] += '  0x1 (NEEDED) Shared library: [libmodule.so]\n'
        library_reports['libmodule.so'] += '  0x1 (NEEDED) Shared library: [libm.so]\n'
        result = self.run_verify(launcher_segments, libraries=library_reports)
        self.assertEqual(result.returncode, 0, result.stderr)
        expected_report = (self.base/'elf-reports/libpython3.so.txt').read_bytes()
        self.assertEqual((out/'elf-report.txt').read_bytes(), expected_report)

    def test_verifier_requires_android_64_bit_program_interpreter(self):
        self.assertEqual(self.run_pack().returncode, 0)
        for interpreter in (None, '/system/bin/linker', '/lib/ld-linux-aarch64.so.1'):
            with self.subTest(interpreter=interpreter):
                result = self.run_verify('  LOAD 0x4000\n', interpreter)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('ELF missing Android 64-bit program interpreter', result.stderr)

    def test_verifier_requires_checksum_for_the_actual_bootstrap_archive(self):
        self.assertEqual(self.run_pack().returncode, 0)
        out = self.base/'out'
        archive = out/'bootstrap-arm64-v8a.zip'
        decoy = out/'other.zip'
        decoy.write_bytes(archive.read_bytes())
        digest = hashlib.sha256(decoy.read_bytes()).hexdigest()
        (out/'bootstrap-arm64-v8a.zip.sha256').write_text(f'{digest}  {decoy.name}\n')
        with zipfile.ZipFile(archive, 'a') as z:
            z.writestr('lib/python3/extra.py', '# changed after hashing\n')
        result = self.run_verify('  LOAD 0x4000\n')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Invalid bootstrap checksum manifest', result.stderr)

    def test_verifier_rejects_noncanonical_and_duplicate_members(self):
        self.assertEqual(self.run_pack().returncode, 0)
        archive = self.base/'out/bootstrap-arm64-v8a.zip'
        for names in (('lib/python3/./bad.py',), ('lib/python3/module\\bad.py',),
                      ('lib/python3/conflict', 'lib/python3/conflict/'),
                      ('MANIFEST.sha256/',)):
            with self.subTest(names=names):
                with zipfile.ZipFile(archive, 'w') as z:
                    z.writestr('MANIFEST.sha256', 'fixture\n')
                    z.writestr('lib/python3/python314.zip', '# fixture\n')
                    for name in names:
                        z.writestr(name, '')
                digest = hashlib.sha256(archive.read_bytes()).hexdigest()
                archive.with_suffix('.zip.sha256').write_text(f'{digest}  {archive.name}\n')
                result = self.run_verify('  LOAD 0x4000\n')
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('Unsupported bootstrap entry', result.stderr)

    def test_verifier_rejects_more_entries_than_android_installer(self):
        self.assertEqual(self.run_pack().returncode, 0)
        archive = self.base/'out/bootstrap-arm64-v8a.zip'
        with zipfile.ZipFile(archive, 'w') as z:
            z.writestr('MANIFEST.sha256', 'fixture\n')
            for index in range(30_000):
                z.writestr(f'lib/python3/module_{index}.py', '')
        digest = hashlib.sha256(archive.read_bytes()).hexdigest()
        archive.with_suffix('.zip.sha256').write_text(f'{digest}  {archive.name}\n')
        result = self.run_verify('  LOAD 0x4000\n')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Too many bootstrap entries', result.stderr)

    def test_verifier_rejects_archive_over_android_limit(self):
        self.assertEqual(self.run_pack().returncode, 0)
        archive = self.base/'out/bootstrap-arm64-v8a.zip'
        with archive.open('wb') as output:
            output.seek(128 * 1024 * 1024)
            with zipfile.ZipFile(output, 'w') as z:
                z.writestr('MANIFEST.sha256', 'fixture\n')
                z.writestr('lib/python3/python314.zip', '# fixture\n')
        digest = hashlib.sha256()
        with archive.open('rb') as source:
            for block in iter(lambda: source.read(1024 * 1024), b''):
                digest.update(block)
        archive.with_suffix('.zip.sha256').write_text(f'{digest.hexdigest()}  {archive.name}\n')
        result = self.run_verify('  LOAD 0x4000\n')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Bootstrap archive exceeds size limit', result.stderr)

    def test_verifier_rejects_expanded_data_over_android_limit(self):
        self.assertEqual(self.run_pack().returncode, 0)
        archive = self.base/'out/bootstrap-arm64-v8a.zip'
        with zipfile.ZipFile(archive, 'w', compression=zipfile.ZIP_DEFLATED) as z:
            z.writestr('MANIFEST.sha256', 'fixture\n')
            with z.open('lib/python3/data.txt', 'w') as member:
                block = b'x' * (1024 * 1024)
                for _ in range(256):
                    member.write(block)
        digest = hashlib.sha256(archive.read_bytes()).hexdigest()
        archive.with_suffix('.zip.sha256').write_text(f'{digest}  {archive.name}\n')
        result = self.run_verify('  LOAD 0x4000\n')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Bootstrap expanded data exceeds size limit', result.stderr)

    def test_verifier_rejects_corrupt_library_member_after_prefix(self):
        self.assertEqual(self.run_pack().returncode, 0)
        archive = self.base/'out/bootstrap-arm64-v8a.zip'
        marker = b'unique fixture trailer'
        with zipfile.ZipFile(archive, 'w') as z:
            z.writestr('MANIFEST.sha256', 'fixture\n')
            z.writestr('lib/python3/python314.zip', b'x' * 8192 + marker)
        corrupted = archive.read_bytes().replace(marker, b'X' * len(marker), 1)
        archive.write_bytes(corrupted)
        digest = hashlib.sha256(corrupted).hexdigest()
        archive.with_suffix('.zip.sha256').write_text(f'{digest}  {archive.name}\n')
        result = self.run_verify('  LOAD 0x4000\n')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Corrupt bootstrap ZIP member', result.stderr)

    def test_verifier_requires_load_segments(self):
        self.assertEqual(self.run_pack().returncode, 0)
        result = self.run_verify('  NOTE 0x4\n')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('ELF has no LOAD segments', result.stderr)

    def test_verifier_checks_each_load_alignment_numerically(self):
        self.assertEqual(self.run_pack().returncode, 0)
        for alignment in ('0x4000', '0x8000', '0x10000'):
            with self.subTest(alignment=alignment):
                result = self.run_verify(f'  LOAD 0x4000\n  LOAD {alignment}\n')
                self.assertEqual(result.returncode, 0, result.stderr)
        for alignment in ('0x1000', '0x6000'):
            with self.subTest(alignment=alignment):
                result = self.run_verify(f'  LOAD 0x4000\n  LOAD {alignment}\n')
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('Invalid LOAD segment alignment', result.stderr)

    def test_reject_links_in_staged_inputs(self):
        for relative in ('MANIFEST.sha256', 'bin/python3', 'lib/python3', 'lib/python3/python314.zip'):
            with self.subTest(relative=relative):
                entry = self.stage/relative
                outside = self.base/'outside'
                entry.rename(outside)
                entry.symlink_to(outside, target_is_directory=outside.is_dir())
                try:
                    result = self.run_pack()
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn('unsupported staged entry', result.stderr)
                finally:
                    entry.unlink()
                    outside.rename(entry)

    def test_reject_elf_disguised_as_stdlib_data(self):
        (self.stage/'lib/python3/bad.py').write_bytes(b'\x7fELFfixture')
        r=self.run_pack(); self.assertNotEqual(r.returncode,0)
        self.assertIn('native ELF',r.stderr)
if __name__=='__main__': unittest.main()
