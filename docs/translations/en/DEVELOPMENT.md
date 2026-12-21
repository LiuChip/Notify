# Development guide

[README](README.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)

This guide describes the current repository toolchain. GitHub Issues define product requirements and priorities.

## Toolchain

| Component | Version |
| --- | --- |
| JDK | 21 |
| Gradle Wrapper | 9.6.0 |
| Android Gradle Plugin | 9.4.1 |
| Android SDK | API 37, minSdk 26 |
| Android NDK | 27.2.12479018 |
| CMake | 3.22.1 |

Clone the Notify repository and inspect the branch and worktree before editing.

```bash
git clone https://github.com/LiuChip/Notify.git
cd Notify
git status --short --branch
```

The `local.properties` file is machine-specific and ignored by Git. Do not commit SDK paths, signing files, API keys, or endpoint secrets.

## Build and test

```bash
./gradlew --version
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease :app:bundleRelease
```

Run only tests affected by a change during normal development. Broader regression runs are for completed release batches, necessary integration checks, or explicit requests. The [acceptance matrix](../../../docs/ACCEPTANCE-MATRIX.md) defines test levels and release gates.

If Python 3 is installed, the repository's small packaging and OCR checks can be run separately.

```bash
python3 -B -m unittest discover -s tools/termux -p 'test_packaging.py'
python3 -B -m unittest discover -s tools -p 'test_check_no_bundled_ocr.py'
```

Ordinary Debug builds need no device, Docker image, local-model weights, or CPython payload. Optional Python payload builds require the files and Gradle property documented by `app/build.gradle.kts`.

## Release and device checks

Release signing is optional for local compilation. Signing material belongs in protected local configuration or CI secrets.

Each Release APK and AAB must be at or below 100,000,000 bytes. Installed app, model, database, attachment, runtime, and cache storage must stay within 300,000,000 bytes. User tool packages and their dedicated dependencies are measured separately.

Use a user-designated emulator or physical device for device checks. Do not enumerate devices to choose a target. Emulator checks do not establish OEM background behavior. Report physical-device cases that were not run as pending.

## Application identity migration

The display name is `Notify`, and the Android application ID is `com.github.liuchip.notify`. The Kotlin namespace remains `com.example.qqaihelper`. Android does not automatically transfer data between the old and new application IDs. Export from the old installation, import and verify in the new one, and keep the old app until verification is complete. API keys, endpoint secrets, and third-party authorization need separate setup or review. See [Issue #35](https://github.com/LiuChip/Notify/issues/35).
