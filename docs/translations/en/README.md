# Notify

[简体中文](../../../README.md) · **English** · [日本語](../ja/README.md) · [한국어](../ko/README.md) · [Español](../es/README.md)

Notify is a lightweight Android assistant centered on notifications. It keeps schedules, tasks, notes, and conversations on the device by default, and uses an AI model selected by the user to help organize information.

## Project scope

- User data is stored on the device by default. Cloud model requests and tool actions require user configuration and authorization.
- The app focuses on notification capture, schedule and task management, reminders, and AI-assisted organization. It is not intended to become a general project-management or automation platform.
- The display name is `Notify` and the Android `applicationId` is `com.github.liuchip.notify`. The Kotlin source package remains `com.example.qqaihelper` to avoid unrelated package-path changes.
- Notify’s first official release is **1.0** (Android `versionCode` `10`). See the [changelog](CHANGELOG.md) for versioning and changes.
- Each Release APK and AAB must stay at or below 100,000,000 bytes. App, model, database, attachment, runtime, and cache storage has a hard limit of 300,000,000 bytes. User tool packages and their dedicated dependencies are measured separately.

## Features

### Notifications and schedules

- Capture notifications from apps selected by the user, with filtering, processing history, and safe retry.
- Organize a notification into one or more schedule, task, or note candidates for individual review.
- Use shared data rules for schedules, tasks, and notes, with source history, change history, reminders, subtasks, and recycle-bin recovery.
- The five tabs are **Today**, **Schedule**, **AI Chat**, **Tools**, and **Settings**. Tasks without a due date require a one-time or recurring reminder.
- Today lists unfinished plans for the day first and expands tomorrow’s preview when the list is clear. Overdue tasks from earlier days appear separately. Evening and weekly reviews count tasks due and events ending today and over the last seven days, using local dates.
- Schedule includes drafts, search, and date range filters. In both Today and Schedule, open item details, check off tasks, and undo deletions. You can also restore items later from the recycle bin in Settings.
- Import and export standard iCalendar files. The app database remains the source of truth.

### AI chat and input

- Use OpenAI-compatible model endpoints, local conversations, and optional per-task model bindings.
- Review capabilities reported by `/models` in cloud model settings. Adjust tool calling, streaming, protocol format, and context and output limits. Confirm image and file support separately before sending attachments.
- The Agent uses native model tool calls for schedule, reminder, query, and tool actions. The app rechecks permissions and tool state before execution.
- Share text, images, and files from Android apps, then review attachments before sending.
- View model call counts and token usage. Token values are marked accurate only when a provider returns them.
- The optional `localllm` module provides local-model support. Model weights are not bundled in the main APK by default. Model downloads and extraction count toward the 300 MB total. A listed model may exceed the remaining budget.

### Tools and data protection

- Import, review, enable, disable, and delete user tool packages. Third-party code runs with app permissions and is not an operating-system sandbox.
- Use controlled Python and document-processing entry points. Python runtimes and large models initialize on demand.
- Preview and restore full backups, recover deleted items, and migrate data between devices. API keys, endpoint secrets, and third-party authorization are excluded from ordinary backup migration.
- File and storage operations follow the 300 MB app-data budget. When over budget, cleanable cache is handled first and user data is preserved.

## Migrate existing data

- The old app (`com.example.qqaihelper`) can coexist with Notify. Export a backup from the old app. In Notify, go to **Settings → App backup and transfer → Preview and restore** and choose to merge. Keep the old app and backup until you have checked data and reminders, granted permissions again, and reconfigured keys.
- For memos alone, use **Settings → Import legacy memos** and choose `memo_list.txt` when available. Older ZIP archives may contain keys. Keep them private.
- If the old app lacks an export option or you have a Debug build with the same app ID and a different signature, first read [section 8 of the migration guide](DEVELOPMENT.md). Verify your backup before uninstalling or clearing data.

## Privacy and permissions

Notification access, notification display, exact alarms, microphone access, app queries, and Agent tools may require user enablement or confirmation. Requirements depend on the feature and Android version.

Never put API keys, endpoint secrets, or personal app data in source code, test fixtures, logs, or public Issues. Backups, attachments, notifications, and tool workspaces may contain sensitive information. See [SECURITY.md](SECURITY.md) for reporting and data boundaries.

## Build from source

The current toolchain uses JDK 21, the Gradle Wrapper, Android API 37, NDK 27.2.12479018, and CMake 3.22.1. See [DEVELOPMENT.md](DEVELOPMENT.md) for setup, signing, and test guidance on a clean development machine.

```bash
./gradlew --version
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

Run tests affected by a change during normal development. Broader regression runs are for completed release batches, necessary integration checks, or explicit requests. A developer must designate a physical device for device checks. Emulator results do not cover manufacturer-specific background policies.

## Repository layout

```text
app/src/main/java/com/example/qqaihelper/
├── agent/       # Agent runs, tool protocol, and Python interfaces
├── ai/          # Model providers, parsing, and decisions
├── data/        # Capability graphs, SQLite, repositories, and migrations
├── input/       # Audio, image, and file input
├── reminder/    # Reminder scheduling and recovery
├── tools/       # Tool packages, import review, and document adapters
└── ui/          # Activities, fragments, ViewModels, and interactions
localllm/        # Optional local-model module
tools/           # Reproducible check and build-support scripts
docs/            # Stable acceptance matrix and primary document translations
```

## Project documents

| Document | Purpose |
| --- | --- |
| [DEVELOPMENT.md](DEVELOPMENT.md) | Toolchain, builds, and release preparation |
| [CONTRIBUTING.md](CONTRIBUTING.md) | Contribution process and code requirements |
| [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) | Community discussion and collaboration standards |
| [SECURITY.md](SECURITY.md) | Security boundaries and vulnerability reporting |
| [CHANGELOG.md](CHANGELOG.md) | User-facing release history |
| [docs/ARCHITECTURE.md](../../../docs/ARCHITECTURE.md) | Responsibilities of AppGraph and capability graphs |
| [Acceptance matrix](../../../docs/ACCEPTANCE-MATRIX.md) | Host, emulator, physical-device, and release acceptance |
| [GitHub Issues](https://github.com/LiuChip/Notify/issues) | Product requirements and task status |

Implementation plans, temporary debug logs, device screenshots, host-specific paths, and private handoff notes are not public product documentation and should not be committed.

## License

Notify is licensed under [GPL-3.0](../../../LICENSE). See the corresponding source and bundled license files for third-party components and runtimes.
