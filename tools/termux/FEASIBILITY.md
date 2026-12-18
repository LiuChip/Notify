# Android runtime feasibility checkpoint

Status: source and builder metadata inspected; no Termux or Android CPython artifact built in this checkpoint. The existing ARM64 APK launcher probe verifies argv execution from `nativeLibraryDir` on API 35, not interpreter startup, extension loading, package installs or app integration. Do not treat either the probe or the fixture packaging tests as runtime acceptance.

## Selected approach: app-specific Termux build

- Candidate source inspected: [`termux/termux-packages` at `ee0f661dc396036e091e0c2b46d6bf7f0923c8e1`](https://github.com/termux/termux-packages/tree/ee0f661dc396036e091e0c2b46d6bf7f0923c8e1). Its `packages/python/build.sh` specifies CPython 3.14.10, pinned source archives and dependencies including SQLite, libffi and OpenSSL. Its `scripts/properties.sh` defaults to NDK 30 and `com.termux`, so this revision does not match the project's current packaging gate (NDK 28.2.13676358) or application ID (`com.example.qqaihelper`). Resolve the NDK mismatch with a compatible source/image pair or explicitly re-qualify the build and update the packaging contract. Do not silently override the SDK/NDK fields and assume the result is supported.
- NDK r28c comparison candidate: [`1632e9353cc6c994feaafa16598ad3be6903ab8a`](https://github.com/termux/termux-packages/tree/1632e9353cc6c994feaafa16598ad3be6903ab8a), tagged `bootstrap-2025.09.28-r1+apt.android-7`, declares r28c and Python 3.12.11 (source SHA-256 `c30bb24b7f1e9a19b11b55a546434f74e739bb4c271a3e3a80ff4380d49f7adb`). This is a toolchain comparison point, not a release recommendation: a fresh security/patch review and a matching builder image are still required.
- `scripts/build-bootstraps.sh` builds packages from source (rather than consuming the stock archive) and advertises `--architectures aarch64` and `--add python`. Review the package-ID/prefix changes in `scripts/properties.sh` and pin those changes and all dependencies before executing the builder. The published builder `ghcr.io/termux/package-builder:latest` resolved at inspection to index `sha256:a57cb23864419a08c2968af1a3d833d56ce3d5a40c10662710823dad5a13c4be`, with one runnable manifest, Linux/amd64 `sha256:8ccc8295d548427a202f81e798badf4a2b55193f91887c0cfa06ef5542da80aa`. This confirms availability, not correspondence to the chosen source commit. The Darwin arm64 host has the Docker CLI, but `docker version` currently fails because `/Users/liuchip/.docker/run/docker.sock` does not exist. No build was attempted using that image.
- Changing the app ID resolves a prefix mismatch only. Keep the executable and native libraries in APK-managed locations; keep stdlib data, scripts and pure-Python packages in app-private writable data. A successful interpreter launch does not prove that `pkg` can install executable packages or that compiled `pip` packages can be used. Test both separately with target SDK 37 on Android. Do not lower target SDK, execute binaries from writable app data or claim arbitrary native dependency installation on the basis of a pure-Python smoke test.

## Comparison only: upstream CPython for Android

- [`v3.14.4` (`23116f998f6789d8c2fbe5ed5b8146854c8c2a4f`)](https://github.com/python/cpython/tree/23116f998f6789d8c2fbe5ed5b8146854c8c2a4f/Android) documents a macOS/Linux cross-build via `Android/android.py build aarch64-linux-android`. This revision defaults to NDK 27.3.13750724 and API 24; `android-env.sh` uses 16 KiB segment alignment, and `android.py` configures a shared Python build and fetches versioned dependency bundles. No upstream build was run. This could isolate interpreter-loading problems, but is not a substitute for the selected Termux bootstrap or its package-management acceptance criteria.

## Follow-up: real ARM64 CPython packaging check

At verifier revision `00e322b`, the upstream CPython 3.14.4 Android probe (API 24, NDK 28.2.13676358) was staged as `bin/python3`, with the probe's stored Python archive under `lib/python3/` and a manifest explicitly marked as probe-only. The NDK's actual `llvm-readelf` reported ELF64 AArch64, an Android `/system/bin/linker64` interpreter, and three `LOAD` segments with alignment `0x4000`.

Two packaging runs from the same staged input into fresh output directories passed `verify_bootstrap.sh`. Both ZIPs and both interpreter copies compared byte-for-byte equal with `cmp`:

| Probe artifact | SHA-256 |
| --- | --- |
| Data ZIP | `c39be45163267dcb0ac08233f02d6e5bf0afbf6baca60bb41be888ef25080b1b` |
| APK-native interpreter copy | `ab4e48dde5643bf60195972148bb0d7b8d2086b0a03821cb3e96b17a8b4dde49` |

This verifies repeat packaging and validation of a real Android ELF, not independent source-build reproducibility. The staged interpreter is not a standalone runtime: the probe APK supplies native dependencies separately. Neither the output nor these hashes are release assets or proof of Termux provenance, app integration, or physical-device acceptance.

## Packaging revalidation at `84660f1`

Using the same probe stage and the actual NDK r28c `llvm-readelf`, two fresh packaging runs with `SOURCE_DATE_EPOCH=0` passed the updated verifier. The ZIP and executable copies each matched byte-for-byte across the two runs and reproduced the SHA-256 values above. All 10 fixture tests also passed. This revalidates packaging after the checksum, staged-symlink, and archive-path checks; it is not a fresh CPython source build or a Termux build.

Neither the `desktop-linux` nor the `default` Docker context had a reachable daemon during this revalidation. No formal runtime was built or added to the app.

## Installer limits revalidation at `8b164eb`

Rechecked the two existing probe payloads with the actual NDK r28c `llvm-readelf` and the offline verifier after it gained the Android installer's three limits: 30,000 ZIP entries, 128 MiB archive size and 256 MiB declared expanded file data. Both payloads passed, the ZIP and executable copies still matched byte-for-byte, and their hashes matched the table above. The 14 packaging fixtures passed at this revision, including one rejection case for each limit. This rechecked existing artifacts; it did not rebuild CPython or verify a production Termux payload.

## ZIP member integrity revalidation at `597f11b`

Rechecked both existing ARM64 CPython probe payloads using NDK r28c `llvm-readelf` and the updated verifier. Both passed full ZIP member reads and CRC checks. `cmp` confirmed identical ZIPs and identical interpreter copies, and the SHA-256 values still match the table above. The 15 packaging fixtures passed, including a corrupted library member with an updated outer SHA-256 that the old verifier incorrectly accepted. This was verification of existing probe outputs, not a new source build or a formal Termux artifact.

## Required proof before acceptance

1. Record reviewed source/image/toolchain digests, app-prefix patch, dependency hashes and license notices. Build in an isolated Linux environment and verify reproducibility and executable/data separation.
2. Install the target-37 APK and run Python from the package's native library directory on ARM64. Record `sys.version`, app-private startup, `import sqlite3, ssl, zlib`, and SQLite round-trip against an isolated test database.
3. Run the packaged DOCX converter and a Python organizer operation through app code. Check preview, confirmation, cancellation and rollback. Validate runtime package installation separately; document what remains unsupported.
