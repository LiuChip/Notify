# Task 33: APK-installed CPython smoke test

This opt-in debug test launches the ARM64 CPython 3.14 interpreter from the APK-installed native library directory on API 35+ with target SDK 37. It copies only a pure-Python standard-library archive into private app storage and checks a `json` import and exact Unicode argument handling. This is a CPython feasibility check, not a Termux distribution or a production runner.

## Reproduce

From the project root, point `prefix` at the installed prefix of a trusted ARM64 Android CPython 3.14 build (the tested build was 3.14.4, Android API 24, NDK 28.2.13676358). Use the application's existing Android and Gradle environment and explicitly select the intended test device with `ANDROID_SERIAL`.

```sh
prefix="$PWD/.tooling/cpython-3.14.4-build/aarch64-linux-android/prefix"
stage="$PWD/.tooling/task33-cpython-spike"
mkdir -p "$stage/jniLibs/arm64-v8a" "$stage/assets"
cp "$prefix/bin/python3.14" "$stage/jniLibs/arm64-v8a/libtask33_python_spike.so"
cp "$prefix/lib/libpython3.14.so" "$stage/jniLibs/arm64-v8a/libpython3.14.so"
archive_dir=$(mktemp -d "$stage/stdlib.XXXXXXXX")
(cd "$prefix/lib/python3.14" && zip -0 -q -r "$archive_dir/task33-python314.zip" . \
  -i '*.py' -x 'test/*' 'site-packages/*' '*/tests/*')
unzip -tq "$archive_dir/task33-python314.zip"
cp "$archive_dir/task33-python314.zip" "$stage/assets/task33-python314.zip"
bash ./gradlew :app:connectedDebugAndroidTest -Ptask33CpythonSpike=true \
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.qqaihelper.spike.InstalledCpythonSpikeTest
```

## Observed result

- ARM64 API 35 emulator: a compressed archive initially failed at startup with `ModuleNotFoundError: No module named 'zlib'`. The probe packages no native extension modules, so use stored ZIP entries.
- The stored archive passed: one test, no failures. The APK contained the interpreter, `libpython3.14.so`, and the standard-library asset. The app launched the interpreter directly and received the expected Python version and single Unicode argument without a shell.
- Native extension loading, installation integrity, cancellation and resource limits, Organizer integration, and physical-device validation are not covered by this probe.
