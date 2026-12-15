"""Build the pinned, local ARM64 Android QA runtime from the CPython 3.14.4 release."""

import argparse
import hashlib
import io
from pathlib import Path
import re
import subprocess
import tarfile
import zipfile


ARCHIVE_SHA256 = '410fff96f47d818136f91f79c8f83202e1364aeaab2022d00fa70e53007ebde1'
ROOT = Path(__file__).resolve().parents[2]
RUNNER = ROOT / 'app/src/main/java/com/example/qqaihelper/agent/TermuxPythonRunner.kt'
LIB = 'prefix/lib/'
STDLIB = LIB + 'python3.14/'


def build(archive, output):
    data = archive.read_bytes()
    if hashlib.sha256(data).hexdigest() != ARCHIVE_SHA256:
        raise ValueError('Expected the pinned CPython 3.14.4 Android ARM64 archive')
    output.mkdir()
    native = output / 'jniLibs/arm64-v8a'
    native.mkdir(parents=True)
    # Read only regular files from the verified input. Never extract tar paths to disk.
    with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as source:
        files = {entry.name.removeprefix('./'): entry for entry in source if entry.isfile()}

        def read(name):
            with source.extractfile(files[name]) as member:
                return member.read()

        (output / 'LICENSE-CPython.txt').write_bytes(read(STDLIB + 'LICENSE.txt'))
        for name in ('libpython3.14.so', 'libcrypto_python.so', 'libssl_python.so', 'libsqlite3_python.so'):
            (native / name).write_bytes(read(LIB + name))
        extensions = re.findall(r"'([a-z0-9_]+)': '(libpython_ext_[a-z0-9_]+\.so)'", RUNNER.read_text())
        if not {'_ssl', '_sqlite3', 'zlib'} <= dict(extensions).keys():
            raise ValueError('Missing required extension mappings in TermuxPythonRunner')
        for module, filename in extensions:
            name = f'{STDLIB}lib-dynload/{module}.cpython-314-aarch64-linux-android.so'
            (native / filename).write_bytes(read(name))
        # Retain the entire bundled wheel, including pip and vendored third-party licenses.
        pip = read(STDLIB + 'ensurepip/_bundled/pip-26.0.1-py3-none-any.whl')
        if hashlib.sha256(pip).hexdigest() != 'bdb1b08f4274833d62c1aa29e20907365a2ceb950410df15fc9521bad440122b':
            raise ValueError('Unexpected ensurepip wheel')
        library = io.BytesIO()
        with zipfile.ZipFile(library, 'w') as target:
            for name in sorted(files, key=Path):
                if name.startswith(STDLIB) and name.endswith('.py'):
                    relative = name[len(STDLIB):]
                    if not {'test', 'tests', 'site-packages'}.intersection(Path(relative).parts):
                        target.writestr(zipfile.ZipInfo(relative), read(name))

    subprocess.run([
        'aarch64-linux-android26-clang', '-x', 'c', '-', '-o', str(native / 'libpython3.so'),
        '-L' + str(native), '-lpython3.14', '-Wl,-z,max-page-size=16384',
    ], input=b'extern int Py_BytesMain(int,char**);int main(int argc,char**argv){return Py_BytesMain(argc,argv);}',
        check=True)
    bootstrap = output / 'bootstrap-arm64-v8a.zip'
    payload = library.getvalue()
    with zipfile.ZipFile(bootstrap, 'w') as target:
        manifest = []
        for entry, content in [('lib/python3/python314.zip', payload), ('lib/python3/pip.whl', pip)]:
            target.writestr(zipfile.ZipInfo(entry), content, zipfile.ZIP_DEFLATED)
            manifest.append(f'{hashlib.sha256(content).hexdigest()}  {entry}\n')
        target.writestr(zipfile.ZipInfo('MANIFEST.sha256'), ''.join(manifest))
    digest = hashlib.sha256(bootstrap.read_bytes()).hexdigest()
    bootstrap.with_suffix('.zip.sha256').write_text(f'{digest}  {bootstrap.name}\n')
    subprocess.run(['bash', str(ROOT / 'tools/termux/verify_bootstrap.sh'), str(output.resolve())], check=True)
    print(digest, bootstrap.name)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive', type=Path)
    parser.add_argument('new_output_directory', type=Path)
    args = parser.parse_args()
    build(args.archive, args.new_output_directory)
