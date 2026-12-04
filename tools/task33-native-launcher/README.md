# Task 33: ARM64 native launcher spike

Throwaway check for Tasks 32-34 and DESIGN.md:2189-2208. Can the app execute an Android NDK PIE installed by the package manager under `applicationInfo.nativeLibraryDir`, and does `ProcessBuilder` deliver the exact UTF-8 bytes and argument boundaries? No interpreter, script loading, downloads, shell invocation, or product integration. Existing `targetSdk = 37` and `useLegacyPackaging = true` stay unchanged. `libtask33_argv_probe.so` is named for APK `jniLibs` handling, but is a PIE executable, not a JNI shared library.

## Build and verify (coordinate Gradle and device use with lead)

From this spike worktree, set `ANDROID_HOME` to the shared SDK, with NDK `28.2.13676358` already installed. No network is needed for the native build.

```sh
bash tools/task33-native-launcher/build.sh "$ANDROID_HOME/ndk/28.2.13676358"
```

Check the ELF report for `AArch64`, `ET_DYN` PIE, `/system/bin/linker64`, and `LOAD` alignment of `0x4000` or greater. The ELF is generated under the ignored `.tooling/task33-native-launcher/jniLibs/arm64-v8a/` directory. Only an opt-in debug build includes the payload; the instrumentation source is also opt-in.

```sh
./gradlew -Ptask33NativeLauncherSpike=true :app:assembleDebug :app:assembleDebugAndroidTest
unzip -l app/build/outputs/apk/debug/app-debug.apk 'lib/arm64-v8a/libtask33_argv_probe.so'
```

On an isolated ARM64 API 35+ emulator and then an ARM64 physical device, use the same test. This installs the regular debug app ID, so do not run on a device with app state you need to preserve. Select the intended device explicitly via `ANDROID_SERIAL`.

```sh
./gradlew -Ptask33NativeLauncherSpike=true :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.qqaihelper.spike.NativeLauncherSpikeTest
adb logcat -d -s Task33NativeLauncher:I
```

Pass requires the installed file to be executable, direct launch without a shell or a copy into app-writable storage, zero exit, and a byte-for-byte match for four arguments: Chinese, an ASCII space-containing argument, a mixed Chinese argument with leading/interior/trailing spaces, and an empty argument. Capture the connected-test result and log line (installed path, API, ABI, target SDK) for each device. If a build or test fails, distinguish APK packaging/extraction from `ProcessBuilder.start()` failure or an argv mismatch and record the exact error.

## Verification results

- 2026-12-04, `schedule_test` ARM64 emulator, API 35, app target SDK 37. The debug APK contained `lib/arm64-v8a/libtask33_argv_probe.so`. The connected test passed and confirmed the launcher ran from the installed native-library directory and matched all four arguments byte for byte (31 bytes).
- Pending: repeat the probe on a physical ARM64 device. Python startup and native dependency loading also require separate verification.
