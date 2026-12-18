# Task 33: APK-installed CPython smoke test

This opt-in debug test launches the ARM64 CPython 3.14 interpreter from the APK-installed native library directory on API 35+ with target SDK 37. It copies only a pure-Python standard-library archive into private app storage. It checks a `json` import, exact Unicode argument handling, and a compression round trip through the APK-installed `zlib` extension. This is a CPython feasibility check, not a Termux distribution or a production runner.

## Reproduce

From the project root, point `prefix` at the installed prefix of a trusted ARM64 Android CPython 3.14 build (the tested build was 3.14.4, Android API 24, NDK 28.2.13676358). Use the application's existing Android and Gradle environment and explicitly select the intended test device with `ANDROID_SERIAL`.

```sh
prefix="$PWD/.tooling/cpython-3.14.4-build/aarch64-linux-android/prefix"
stage="$PWD/.tooling/task33-cpython-spike"
mkdir -p "$stage/jniLibs/arm64-v8a" "$stage/assets"
cp "$prefix/bin/python3.14" "$stage/jniLibs/arm64-v8a/libtask33_python_spike.so"
cp "$prefix/lib/libpython3.14.so" "$stage/jniLibs/arm64-v8a/libpython3.14.so"
cp "$prefix/lib/python3.14/lib-dynload/zlib.cpython-314-aarch64-linux-android.so" \
  "$stage/jniLibs/arm64-v8a/libtask33_zlib_spike.so"
archive_dir=$(mktemp -d "$stage/stdlib.XXXXXXXX")
(cd "$prefix/lib/python3.14" && zip -0 -q -r "$archive_dir/task33-python314.zip" . \
  -i '*.py' -x 'test/*' 'site-packages/*' '*/tests/*')
unzip -tq "$archive_dir/task33-python314.zip"
cp "$archive_dir/task33-python314.zip" "$stage/assets/task33-python314.zip"
bash ./gradlew :app:connectedDebugAndroidTest -Ptask33CpythonSpike=true \
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.qqaihelper.spike.InstalledCpythonSpikeTest
```

## Observed result

- ARM64 API 35 emulator: a compressed archive initially failed at startup with `ModuleNotFoundError: No module named 'zlib'`. Keep stored ZIP entries: the probe loads the extension explicitly after interpreter startup.
- With the stored archive but without the packaged extension, the Unicode test passed and the extension test failed at `dlopen` because the installed file was missing.
- With the extension included, both tests passed. The app launched the interpreter without a shell, received the expected Python version and exact Unicode argument, and loaded `zlib` from the installed native library directory for a lossless compression round trip.
- This smoke test does not validate a production Termux payload, Organizer integration, or physical devices.

## DOCX adapter probe

Use the same staging steps above, then package the additional modules required by the DOCX converter:

```sh
for name in binascii _struct pyexpat math; do
  cp "$prefix/lib/python3.14/lib-dynload/$name.cpython-314-aarch64-linux-android.so" \
    "$stage/jniLibs/arm64-v8a/libtask33_${name}_spike.so" || exit 1
done
bash ./gradlew :app:connectedDebugAndroidTest -Ptask33CpythonSpike=true \
  '-Pandroid.testInstrumentationRunnerArguments.class=com.example.qqaihelper.spike.DocxCpythonSpikeTest#previewsDeflatedDocxUsingInstalledInterpreter'
```

The instrumentation APK takes the converter directly from the application source tree. The test uses symlinks to the installed native libraries to resolve CPython's module names without extracting ELF files into writable storage. On the ARM64 API 35 emulator, the converter initially failed with `ModuleNotFoundError: No module named 'math'`. With `math` in place, the real converter read a deflated DOCX, returned the expected Chinese paragraph, and the adapter removed the preview workspace on close (1 test, 0 failures). This covers the Android adapter and converter, not the input screen, image rendering, or the production runtime.

## PDF adapter probe

After staging the DOCX probe, use a host Python environment with `pypdf==7.1.0` installed. Stage the remaining APK extensions and generate the two-page fixture and dependency archive from that environment:

```sh
for name in _bisect _random unicodedata _md5 _sha1 _sha2 _sha3 _blake2 _posixsubprocess select; do
  cp "$prefix/lib/python3.14/lib-dynload/$name.cpython-314-aarch64-linux-android.so" \
    "$stage/jniLibs/arm64-v8a/libtask33_${name}_spike.so" || exit 1
done
python - "$stage/assets" <<'PY'
from pathlib import Path
import runpy
import sys
import zipfile
import pypdf

assert pypdf.__version__ == '7.1.0'
assets = Path(sys.argv[1])
make_pdf = runpy.run_path('app/src/test/python/test_pdf_to_markdown.py')['make_pdf']
make_pdf(assets / 'task33-two-pages.pdf', ['First *meeting*', 'Second reminder'])
package = Path(pypdf.__file__).parent
with zipfile.ZipFile(assets / 'task33-pypdf.zip', 'w') as archive:
    for source in sorted(package.rglob('*.py')):
        archive.write(source, source.relative_to(package.parent).as_posix())
PY
bash ./gradlew :app:connectedDebugAndroidTest -Ptask33CpythonSpike=true \
  '-Pandroid.testInstrumentationRunnerArguments.class=com.example.qqaihelper.spike.DocxCpythonSpikeTest#previewsPdfWithPackagedDependency'
```

The PDF probe loads `pypdf` from private `site-packages` beside the standard-library ZIP and runs the APK's converter. It checks page order, Markdown escaping, an empty image list, and preview cleanup. Run only `DocxCpythonSpikeTest#previewsDeflatedDocxUsingInstalledInterpreter` when staging just the DOCX dependencies.

## XLSX adapter probe

After staging PDF, use a host Python environment with `openpyxl==3.1.5`, `et_xmlfile==2.0.0`, and `defusedxml==0.7.1` to stage the spreadsheet fixture and dependencies:

```sh
for name in _csv _decimal array; do
  cp "$prefix/lib/python3.14/lib-dynload/$name.cpython-314-aarch64-linux-android.so" \
    "$stage/jniLibs/arm64-v8a/libtask33_${name}_spike.so" || exit 1
done
python - "$stage/assets" <<'PY'
from datetime import date
from importlib.metadata import version
from pathlib import Path
import sys
from zipfile import ZipFile
import defusedxml, et_xmlfile, openpyxl

assert [version(name) for name in ('openpyxl', 'et_xmlfile', 'defusedxml')] == ['3.1.5', '2.0.0', '0.7.1']
assets = Path(sys.argv[1])
book = openpyxl.Workbook()
sheet = book.active
sheet.title = 'Plan | Week'
sheet.append(['Due', 'Task', 'Owner'])
sheet.append([date(2027, 1, 8), 'Review | notes', None])
sheet.merge_cells('B2:C2')
book.create_sheet('Follow up').append(['Send report'])
book.save(assets / 'task33-schedule.xlsx')
with ZipFile(assets / 'task33-xlsx-packages.zip', 'w') as archive:
    for module in (openpyxl, et_xmlfile, defusedxml):
        package = Path(module.__file__).parent
        for source in sorted(package.rglob('*.py')):
            archive.write(source, source.relative_to(package.parent).as_posix())
PY
bash ./gradlew :app:connectedDebugAndroidTest -Ptask33CpythonSpike=true \
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.qqaihelper.spike.DocxCpythonSpikeTest
```

The class runs all three document probes. XLSX checks worksheet order, the date, the merged-cell anchor, Markdown escaping, and preview cleanup. These tests do not validate the production Termux runtime or physical devices.

## SQLite persistence probe

In addition to the base interpreter and standard library, stage `math` as shown above and copy the SQLite extension and its linked library from the same trusted CPython prefix:

```sh
cp "$prefix/lib/libsqlite3_python.so" "$stage/jniLibs/arm64-v8a/"
cp "$prefix/lib/python3.14/lib-dynload/_sqlite3.cpython-314-aarch64-linux-android.so" \
  "$stage/jniLibs/arm64-v8a/libtask33__sqlite3_spike.so"
```

The probes load the extension from the APK's native library directory. The persistence probe commits a Unicode value in a temporary app-private database and reads it back after reopening the connection. Before staging, it failed with an `ImportError` for the missing native extension.

The shared WAL probe keeps an Android SQLite connection open while a separate CPython process reads the committed Android row and commits its own row. The original Android connection then reads the Python row. The probe checks that Python sees WAL mode. Neither probe uses the app's schedule database, and the WAL probe does not test simultaneous writes or the organizer workflow.

With both SQLite libraries staged, the combined command below ran ten tests on the ARM64 API 35 emulator with no failures, errors, or skips.

## Organizer read parity probe

After staging the SQLite, DOCX, and PDF native modules above, add the `_socket` extension from the same CPython prefix. The `Path.as_uri()` implementation in this build imports `urllib.request`, which needs `_struct` and `_socket` even for these local, read-only queries.

```sh
cp "$prefix/lib/python3.14/lib-dynload/_socket.cpython-314-aarch64-linux-android.so" \
  "$stage/jniLibs/arm64-v8a/libtask33__socket_spike.so"
bash ./gradlew :app:connectedDebugAndroidTest -Ptask33CpythonSpike=true \
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.qqaihelper.spike.OrganizerReadCpythonSpikeTest \
  --offline --console=plain -Pkotlin.compiler.execution.strategy=in-process
```

Passed on an ARM64 Android 15 emulator (one test, no failures or skips). The test runs the three bundled read scripts against SQLite fixtures while Android keeps the database open. It checks field and row-order parity with the Kotlin dispatcher for event summaries, filtered visible history, and effective items, including the exact cutoff, recurring items, and archived, completed, deleted, and merged items. It uses the opt-in CPython payload, not the production Termux distribution.

## Combined probe regression at `1021a2d`

With all of the extensions and assets staged as above, the following command ran on the ARM64 API 35 emulator (`ANDROID_SERIAL=emulator-5554`):

```sh
bash ./gradlew :app:connectedDebugAndroidTest -Ptask33CpythonSpike=true \
  -Pandroid.testInstrumentationRunnerArguments.package=com.example.qqaihelper.spike \
  --offline --console=plain -Pkotlin.compiler.execution.strategy=in-process
```

The report lists eight probe tests with no failures, errors, or skips: two interpreter and native extension checks, three bounded runner checks (private library and dependency loading, timeout, and combined output limit), and three document converter checks (DOCX, PDF, and XLSX). This run used the existing staged CPython probe, not a reproducible production Termux build or a physical device.

## Default APK isolation check

With the probe files still staged, build without `-Ptask33CpythonSpike=true` and inspect the resulting archive:

```sh
set -e
bash ./gradlew :app:assembleDebug :app:lintDebug --offline --console=plain \
  -Pkotlin.compiler.execution.strategy=in-process
apk=app/build/outputs/apk/debug/app-debug.apk
unzip -tq "$apk"
entries=$(unzip -Z1 "$apk")
if printf '%s\n' "$entries" | grep -E '(^|/)(libtask33[^/]*|task33-[^/]*|libsqlite3_python\.so)$'; then
  exit 1
fi
```

Verified at `5a79b3e`: build and lint succeeded; the APK passed the archive integrity check and contained none of the staged probe entries. This is a packaging isolation check, not a production runtime test.

## Isolated device QA payload (2026-12-14)

`build_qa_payload.py` takes the CPython 3.14.4 Android ARM64 release tarball from Python.org and a **new** output directory. It verifies SHA-256 `410fff96f47d818136f91f79c8f83202e1364aeaab2022d00fa70e53007ebde1` before reading the archive, keeps the CPython license beside the output, maps the APK extensions used by `TermuxPythonRunner`, and invokes the bootstrap verifier. The tested NDK was 27.2.12479018 with its LLVM `bin` directory on `PATH`. Use Python 3.9+.

```sh
python3 tools/task33-cpython-spike/build_qa_payload.py "$CPYTHON_TARBALL" .tooling/device-qa
bash gradlew -PacceptanceTarget=automation -PtermuxPayloadDir=.tooling/device-qa \
  :app:assembleDebug :app:assembleDebugAndroidTest
```

Use `-PacceptanceTarget=manual` with `:app:assembleDebug` for the separate interactive QA build. Keep this runtime local to debug verification. The Gradle payload property also affects Release when supplied, so omit it from ordinary builds. The QA archive reproduced SHA-256 `d56ed7a1334d9bfbee20d1cd63c4d1350eae08b3d05ea833c368d2ce2bdf8ed6` on the test host. The release Termux toolchain, provenance and distribution notices have separate gates in [BUILD.md](../termux/BUILD.md).
