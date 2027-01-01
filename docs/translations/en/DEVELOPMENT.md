# Development guide

[README](README.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)

This guide describes how to build the repository from a clean development machine. It records the toolchain currently configured in the repository and used by CI. Update it when the Gradle configuration or CI changes. GitHub Issues define product direction and feature priorities.

## 1. Current build baseline

The current Android application uses the repository-configured versions below.

| Component | Current requirement |
| --- | --- |
| JDK | 21, matching `.github/workflows/android-ci.yml` |
| Gradle | Wrapper 9.6.0, pinned in `gradle/wrapper/gradle-wrapper.properties` |
| Android Gradle Plugin | 9.4.1, pinned in `gradle/libs.versions.toml` |
| Android SDK Platform | API 37 for `compileSdk` and `targetSdk` |
| Android NDK | 27.2.12479018, pinned in `app/build.gradle.kts` |
| CMake | 3.22.1, pinned in `app/build.gradle.kts` |
| Python 3 | Needed for a small number of packaging and check tests. It is not an Android APK build runtime dependency. |

The app has a `minSdk` of 26. These values describe the current source and are not a guarantee for future tool versions. Prefer Android Studio SDK Manager to install the required SDK Platform, NDK, and CMake. Do not lower `compileSdk`, `targetSdk`, NDK, or Gradle to work around a build error.

An ordinary Debug build needs no phone or emulator, Docker image, Termux payload, local-model weights, or API key. `localllm` is an optional local-model module. Do not download or copy model weights for an ordinary build.

## 2. Get the source and configure the machine

```bash
git clone --branch dev https://github.com/LiuChip/Notify.git
cd Notify
git status --short --branch
```

When continuing from an existing development branch, inspect the branch and worktree first, then switch to or create a branch as directed by the GitHub Issue. Do not copy another machine's caches, SDK, emulator images, or private handoff files into the repository.

Before the first build, install Git, JDK 21, Android SDK Platform API 37, NDK 27.2.12479018, and CMake 3.22.1. Use Android Studio or an existing Android SDK. The Gradle Wrapper downloads Gradle 9.6.0 and Maven dependencies as configured by the repository. The first build needs network access and additional disk space.

The Android Gradle Plugin locates the Android SDK through SDK Manager or Android Studio. If the IDE has not written the SDK path, create a machine-local `local.properties` file at the repository root. Git ignores this file.

```properties
sdk.dir=/path/to/Android/Sdk
```

The path is only an example. Replace it with the actual path on the current machine. Do not commit `local.properties`.

## 3. Common builds and checks

Run these commands from the repository root.

```bash
# Check the Java and Gradle runtime
java -version
./gradlew --version

# Kotlin/JVM tests affected by the change
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'

# Android static analysis
./gradlew :app:lintDebug

# Debug APK
./gradlew :app:assembleDebug

# Release APK and AAB, each checked against the 100 MB limit
./gradlew :app:assembleRelease :app:bundleRelease
```

For pushes and pull requests to `dev` and `master`, CI runs these checks and scans the Debug and unsigned Release APKs. If Python 3 is installed, reproduce the small checks with the commands below.

```bash
python3 -B -m unittest discover -s tools/termux -p 'test_packaging.py'
python3 -B -m unittest discover -s tools -p 'test_check_no_bundled_ocr.py'
python3 tools/check_no_bundled_ocr.py app/build/outputs/apk/debug/app-debug.apk
python3 tools/check_no_bundled_ocr.py app/build/outputs/apk/release/app-release-unsigned.apk
```

For a signed build, replace the Release scan path with the actual APK path. When a check fails, record the full command and sanitized error details. Do not publicly submit logs containing machine paths, notifications, keys, or user data.

The Debug APK is normally at `app/build/outputs/apk/debug/app-debug.apk`. Installing it on a personal test device is optional. The developer must select the device and ensure the package identity is expected. Emulator and automated tests do not replace physical-device checks for notification permission, background limits, system-settings links, restart recovery, or manufacturer power-management behavior. Mark checks that were not run as not accepted.

## 4. Versioning and Release signing

Notify’s first official release has `versionName` `1.0` and Android `versionCode` `10`. Increase the integer `versionCode` for each subsequent upgrade.

- The first two components identify the release series, currently `1.1`. The third counts development batches from 1 in each series.
- Rebuilding the same batch keeps its version. Batch 10 is `1.1.10`, and the next batch is `1.1.11`.

Set the series with `notifyMajor` and `notifyMinor` in `app/build.gradle.kts`. Update `notifyBatch` once per batch. Android `versionCode` is `notifyMajor * 100000 + notifyMinor * 1000 + notifyBatch`, so `1.1.10` maps to `101010`. The legacy exporter keeps its existing version.

Release signing is not required for an ordinary Debug build. Build scripts create a Release signing configuration only when complete values are present in the local `local.properties`. Otherwise, the generated Release artifact is not a formally signed package for distribution. The configuration keys are:

- `RELEASE_STORE_FILE`
- `RELEASE_STORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

Provide signing files and passwords only through secure local configuration or protected CI secrets. Do not commit keys, signing files, API keys, or private endpoints to source, Issues, logs, test fixtures, or screenshots. Do not reuse an example path in this guide as a real configuration.

Use a compatible signing identity for subsequent releases. Check the app ID, version, and signing certificate before distribution. Sign the legacy exporter in section 8 separately.

## 5. Optional Termux/CPython payload

An ordinary `assembleDebug` does not require `termuxPayloadDir`. Only when explicitly verifying or building a variant that includes a CPython runtime payload should you prepare a separately validated payload with the files required by `app/build.gradle.kts`:

- `bootstrap-arm64-v8a.zip`
- `bootstrap-arm64-v8a.zip.sha256`
- `jniLibs/arm64-v8a/libpython3.so`

Then set the local Gradle property `-PtermuxPayloadDir=<payload-directory>`. Build the payload from source or obtain it securely according to the related Issue or tool instructions. Do not include runtime payloads, Docker images, build caches, or experimental directories in ordinary source commits. `task33CpythonSpike` and `task33NativeLauncherSpike` are experimental switches and are not part of the regular development or release process.

## 6. Physical-device acceptance boundaries

Device checks are needed only when a change affects device behavior. Distinguish these levels:

- **Automated/unit tests** cover pure logic, repositories, protocols, and state machines.
- **Emulator acceptance** covers UI layout, ordinary interactions, permission flows, and reproducible scenarios.
- **Physical-device acceptance** covers real notification sources, notification access, background survival or freezing, app restart, reminder delivery, and manufacturer-specific behavior.

Before connecting to a physical device, installing or uninstalling an app, clearing app data, or changing system settings, confirm the target device and scope of the operation. Do not assume root access. Do not delete user files or unrelated app data. Record whether frozen-app allowlists, lock-screen state, network, permissions, or other environment conditions affected a result, but do not record sensitive content.

## 7. Artifacts, caches, and data hygiene

The following are local or generated data and must not be committed:

- `local.properties`, signing material, API keys, and endpoint credentials.
- Android SDK/NDK, emulator images, and Gradle/Maven caches.
- `build/`, `.gradle/`, `.cxx/`, `.externalNativeBuild/`, APK/AAB files, and test reports.
- Device logs, notification or attachment samples, test screenshots, and user databases.

Build artifacts and caches normally live in ignored repository or user directories. If disk space is low, inspect actual usage first, then use Android Studio/SDK Manager, Gradle, or system-provided management tools to clean. Do not run broad deletion commands with unclear scope or mistake user data for cache. Cleaning caches does not change source code or test conclusions.

## 8. Notify identity and app-data migration

The display name is `Notify` and the Android `applicationId` is `com.github.liuchip.notify`. The Kotlin `namespace` and source package remain `com.example.qqaihelper` to avoid an unnecessary directory migration. The repository is at `https://github.com/LiuChip/Notify`.

### Migrate from the old app

The old app (`com.example.qqaihelper`) and Notify have different app IDs. They can coexist, and Android keeps their data separate. See [Issue #35](https://github.com/LiuChip/Notify/issues/35).

1. Create a backup in the old app and select the categories you need. Prefer an encrypted backup saved outside the app’s private directory. If no export option is available, read the next section first.
2. In Notify, open **Settings → App backup and transfer → Preview and restore**. Select the file and choose **Merge and keep local data**. Enter the password for an encrypted backup. Select the corresponding conversations when restoring attachments or workspaces. Review additions, conflicts, and skipped items before confirming.
3. Check schedules, tasks, notes, drafts, profiles, filters, conversations, and attachments against the categories you exported. Check reminders. Legacy format 1 excludes conversations and attachments. Reconfigure API keys and endpoint secrets, review tools again, and grant the necessary permissions. Keep the old app and backup until verification is complete. If migration fails, leave the old installation and data intact.

### Old app without an export option

Run this command explicitly at the repository root to build the transition APK.

```powershell
./gradlew.bat :app:assembleRelease -PlegacyExport=true
```

This command produces only the unsigned `app/build/legacy-export/outputs/apk/release/app-release-unsigned.apk`. It skips Notify’s signing configuration. Sign it separately with the private key matching the installed app’s certificate. Verify the app ID, certificate, and version code are suitable for an update. **Without the matching legacy signing key, an in-place update is impossible.** Keep the old installation and use an existing backup or the memo importer below.

**Installing this update retains the old data and replaces all old app features with an export-only screen.** It exports schedules, tasks, notes, drafts, profiles, filters, and portable scheduling preferences from a copy of the database and settings. If there is no schedule database, it looks for legacy memos in the app’s private directory.

The exporter excludes conversations and attachments by default. To include them, check “同时导出 AI 对话和附件” (include AI chats and attachments). It excludes tools, workspaces, authorizations, and keys. Enter and confirm a backup password of at least 8 characters. You cannot restore the backup without this password. After export, follow the preview, merge, and verification steps above in Notify.

### Import legacy memos only

Use **Settings → Import legacy memos** and choose `memo_list.txt` when available. This importer merges only memos and skips settings in older ZIP archives. Those archives may contain keys. Keep the originals private and do not upload or share them.

### Debug build with the same app ID

A Debug build using `com.github.liuchip.notify` and a different signing certificate blocks an in-place update to Release. Back up the data outside the app directory first. Verify that the backup opens, the password works, and all required categories are present. Try restoring on another test device if needed. Only after verifying recovery should you uninstall Debug, install Release, and import the backup.

## 9. Targeted tests and acceptance

During ordinary development, run only the test classes affected by the change. For example:

```powershell
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.NotificationProcessingStoreTest'
./gradlew.bat :localllm:testDebugUnitTest --tests 'com.example.qqaihelper.localllm.PluginManagerStorageBudgetTest'
```

When changing labels, actions, or screens covered by Quick start, update `QuickStartSheet.kt` and `values*/quick_start.xml` together. Use `SettingsLink` for settings shortcuts and read current tab labels from the bottom navigation. Run `QuickStartDeviceTest` on the automation build with `-e guideLanguage zh` and again with `-e guideLanguage en`. Include a narrow screen with large text and verify each destination.

See [docs/ACCEPTANCE-MATRIX.md](../../../docs/ACCEPTANCE-MATRIX.md) for acceptance levels and release gates. Physical-device tests should wait until the maintainer designates a device. Do not select a target by automatically enumerating devices. Keep checks that have not actually been run marked as pending acceptance.
