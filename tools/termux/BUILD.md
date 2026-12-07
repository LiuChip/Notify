# Task 32 bootstrap payload

This directory defines a reproducible, offline packaging boundary for Android ARM64 CPython. It does **not** fetch or execute Termux scripts. Build a reviewed Termux/CPython checkout separately, pinning the `termux-packages` commit, container image digest, NDK `28.2.13676358`, SDK platform 35+, CPython version, and local patches; record those values in the staged `MANIFEST.sha256` and review them before running the packager.

## Layout contract

`build_bootstrap.sh NDK STAGE [OUT]` expects (OUT is resolved to an absolute path):

```
STAGE/bin/python3       # AArch64 PIE executable, installed as APK native payload
STAGE/lib/python3/python314.zip    # required CPython 3.14 standard-library archive
STAGE/lib/python3/site-packages/** # optional reviewed pure-Python wheels
STAGE/MANIFEST.sha256   # hashes and pinned source metadata
```

Output is `OUT/jniLibs/arm64-v8a/libpython3.so` (a PIE executable despite the Android `jniLibs` naming convention) and `OUT/bootstrap-arm64-v8a.zip` containing only data. The APK-installed executable must be launched from `applicationInfo.nativeLibraryDir`; writable `filesDir/termux` contains ZIP data, scripts, and pure-Python packages only. No runtime native loading from writable storage is supported.

The data ZIP is deterministic and has a sibling SHA-256 file. Do not create or commit a checksum until a real payload is built. `verify_bootstrap.sh` checks the data ZIP, launcher ELF type and alignment, and the presence of any directly linked libraries outside its baseline Android system-library allowlist. Stage those libraries beside the launcher in `OUT/jniLibs/arm64-v8a/` before verification. This check does not validate transitive dependencies or replace a launch test.

## Include a verified payload in an APK

Run the verifier with the pinned NDK's `llvm-readelf` on `PATH`. Then pass the same output directory to Gradle:

```sh
bash tools/termux/verify_bootstrap.sh "$OUT"
bash ./gradlew :app:assembleDebug -PtermuxPayloadDir="$OUT"
```

Gradle checks that the expected files exist and verifies the ZIP's SHA-256 before staging it. This integrity check does not replace the offline verifier's ZIP structure and native executable checks. It packages the ZIP and its digest as assets, and native files from `OUT/jniLibs` as APK native libraries. Omit the property for a build without the runtime. Do not combine it with either Task 33 probe option.

## Verify startup on Android

With an ARM64 Android test device or emulator attached, run the opt-in startup check against the same verified payload:

```sh
bash ./gradlew :app:connectedDebugAndroidTest \
  -PtermuxPayloadDir="$OUT" \
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.qqaihelper.agent.PackagedPythonIntegrationTest \
  -Pandroid.testInstrumentationRunnerArguments.packagedPython=true
```

Confirm that the report shows one passing test and zero skips. The test opens the digest and archive from the installed APK, starts its interpreter with the app's normal loader and runner, and checks the output of a fixed Python script. It does not verify Python extension modules, organizer queries or writes, or Termux build provenance. A passing run with a standalone CPython fixture verifies startup only; repeat it with the formal Termux payload before release.

## Reproducibility and safety

- No Docker daemon is required by these scripts; if using a container, pin its digest and execute only reviewed build instructions.
- Use NDK clang with `-fPIE -pie -Wl,-z,max-page-size=16384`; preserve app `targetSdk = 37` and legacy JNI packaging.
- Keep GPL and third-party notices under `tools/termux/licenses/` and list each source/license/hash in `MANIFEST.sha256`.
- Build twice from clean trees and compare ZIP/ELF SHA-256. Record APK size, install size/time, and API 35+ ARM64 test evidence. A missing or untrusted payload is a build failure, not a placeholder success.

## Current status

No payload is checked in yet. `build_bootstrap.sh` intentionally fails until an independently reviewed, pinned STAGE exists. A real NDK build can be performed once the source/patch pins and license bundle are approved.

### Upstream builder extraction probe

The experimental upstream checkout `ee0f661dc396036e091e0c2b46d6bf7f0923c8e1` uses NDK r30 and is not a replacement for the release pins above. In the disposable `linux/amd64` builder pinned to `sha256:8ccc8295d548427a202f81e798badf4a2b55193f91887c0cfa06ef5542da80aa`, the upstream build downloaded `libandroid-support_29-1_aarch64.deb` but failed before compilation: GNU tar reported `Cannot mkdir: Function not implemented` for `./data/data` while extracting the dependency.

A synthetic XZ tar archive with a `./data/data/probe` member reproduced the same error with GNU tar using the upstream extraction flags (exit 2). In the same container, `bsdtar -xf` unpacked the archive into a separate temporary directory (exit 0), and `cmp` confirmed that the extracted file matched the original. This isolates a difference in the extraction path; it does not prove a kernel root cause or establish that bsdtar preserves the dependency installation semantics. A follow-up in the same pinned image extracted the real `libandroid-support_29-1_aarch64.deb` (SHA-256 `f2f145d6135ad4843ac9670153be3e3944dc1e6f1736d46d2306c28f2b86f517`) with `bsdtar --no-same-owner -xf` into a temporary destination. The extracted `data/data/com.termux/files/usr/lib/libandroid-support.so` matched the archive member byte for byte; a preexisting `data/data` directory kept mode `0700` and its marker file. The real package contained no links, so a separate synthetic archive verified a relative symlink, a hard link, and their target contents.

These probes did not execute package code, extract into the container root, or compare metadata preservation across the complete dependency set. Before using a replacement extractor in a full build, verify its behavior at the actual dependency install location and document the exact patch and dependency pins. No Termux payload was produced.
