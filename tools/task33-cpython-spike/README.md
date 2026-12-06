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
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.qqaihelper.spike.DocxCpythonSpikeTest
```

The PDF probe loads `pypdf` from private `site-packages` beside the standard-library ZIP and runs the APK's converter. It checks page order, Markdown escaping, an empty image list, and preview cleanup. Run only `DocxCpythonSpikeTest#previewsDeflatedDocxUsingInstalledInterpreter` when staging just the DOCX dependencies.
