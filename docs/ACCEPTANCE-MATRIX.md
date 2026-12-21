# Notify acceptance matrix

This document defines repeatable release checks for the active GitHub Issues. Product requirements and priority remain in the linked Issues. Test evidence belongs in the relevant Issue or pull request. The matrix distinguishes automated host tests, emulator interaction, and checks that require a user-designated physical device.

## Test levels

| Level | Purpose | Evidence |
| --- | --- | --- |
| JVM / Robolectric | Deterministic contracts, parsing, repositories, migrations, security decisions, limits, and error handling | Gradle XML reports and the exact test task |
| Android emulator | Real Android component wiring, permissions, process recreation, navigation, and user-visible flows with synthetic data | Instrumentation report, API level, build variant, and checkpoints |
| Physical device | ROM-specific background behavior, actual notification delivery, restart, lock screen, network switching, permission revocation, and provider compatibility | Device model/Android version, explicit test cases, synthetic data, and pass/skip/fail per case |
| Release artifact | APK/AAB size, packaged resources, signing state, and installation/storage budget | Measured artifact bytes and installation/data breakdown |

Run only the tests affected by a change during normal development. Broader regression runs are reserved for a completed batch, a necessary integration check, or an explicit request. Never infer physical-device success from a JVM or emulator result. A physical device must be selected by the user when it is ready. Do not enumerate connected devices to find one.

POSIX subprocess fixtures use shell utilities and skip explicitly on Windows. Run those tests in the Linux CI environment or WSL when a Linux JDK is available. The packaged Android ELF interpreter check also skips on Windows because the host cannot execute it. A Windows full-suite report must list these as skipped, not failed or passed.

## Feature matrix

| Issue area | Host-level checks | Emulator checks | Physical-device checks |
| --- | --- | --- | --- |
| #3, #5, #12–#13 Core data and schedule UI | Domain invariants, date/time zones, migrations, recurrence, reminders, repository lifecycle, draft conversion, undo, navigation state, and Material 3 design-token/shared-style references | Create/edit/complete/delete/restore, draft confirmation, Today state changes, large text, and system-bar insets | Manufacturer font scaling, cutouts, gesture navigation, and reminder delivery |
| #7–#8 Agent runtime and recovery | Structured tool-call parsing, schema and permission rechecks, transcript ordering, run persistence, cancellation, idempotency, and restart recovery | Tool success/failure timeline, confirmation, process termination at recorded checkpoints, and resumed UI | Background kill during model/tool execution and post-reboot recovery |
| #9–#10, #15 Tool and attachment capabilities | Import/archive limits, package lifecycle, Python runner failures, URI snapshots, attachment limits, policy checks, and unavailable dependencies | Permission entry points, import review, attachment selection/removal, and tool disable/delete protections | Storage pressure, revoked document grants, and system picker behavior across OEM builds |
| #11 Composition boundaries | Independent construction of Data, Agent, Tool, Notification, and Core graphs; shared database identity; cold-start laziness | Launch, notification listener, reminder recovery, and tool page without unintended runtime initialization | Startup and background behavior under OEM process limits |
| #14, #25 Agent conversation and system sharing | Transcript presentation state, message edit/revoke safety, mixed attachment contracts, temporary URI failure, and selected-model routing | Send text with one or more images/files, cancel before send, switch sessions, rotate, and inspect tool results | Share intents from common source apps and large/unsupported file feedback |
| #16 Regression process | Stable commands, isolated fixtures, privacy checks, actionable failure locations, and explicit skip reasons | Cross-feature journeys and real click/accessibility interactions | Track required cases separately; mark untested conditions as pending |
| #21–#24 Notification processing and reminders | Queue state transitions, retries, idempotency, multi-candidate review, source history, reminder synchronization, and recurrence | Notification handling, partial candidate acceptance, retry, cancellation, and reminder status | Real notification payloads, reboot, network loss, and exact-alarm/notification permission behavior |
| #26–#30 Profile, model routing, usage, subtasks, and availability | Confirmed-profile filtering, binding invalidation, key redaction, usage accounting, subtask hierarchy/backup, interval math, and time-zone behavior | Edit profile/model bindings, inspect usage, confirm subtasks, and query availability without writing | Permission and time-zone changes during use; provider-specific capability behavior |
| #31–#35 Recovery, exchange, budget, and branding | Trash restore/expiry, backup integrity/rollback, iCalendar UID/DST, byte budget boundaries, app-ID migration contracts | Restore preview, conflict handling, file picker import/export, install/upgrade identity, and storage display | Export/import legacy installation data, re-enable permissions, verify signed upgrade path and actual disk use |

## Physical-device checklist

No physical device has been selected for this batch. Every row below remains pending until the maintainer designates a device. Emulator and host results do not change these states.

| Issue | Physical-device case | State |
| --- | --- | --- |
| #12 | Status-bar cutout, gesture navigation, and app content insets | Pending device selection |
| #12 | Large font scaling, narrow display, and TalkBack traversal of the five destinations | Pending device selection |
| #8 | Process/background kill during a model request, tool call, and pending approval | Pending device selection |
| #16 | Lock-screen transitions and network changes during model/tool work | Pending device selection |
| #21–#23 | Real notification payload expansion, grouping, retry, and partial candidate review | Pending device selection |
| #24 | Reminder delivery after reboot, time-zone change, and notification permission revocation/re-enable | Pending device selection |
| #9, #15 | Tool execution while backgrounded, permission revocation, and constrained storage/network | Pending device selection |
| #10, #25 | Share text, multiple images, and files from source apps, including expired URI access | Pending device selection |
| #33 | System document-picker import/export behavior across the device's file providers | Pending device selection |
| #34 | Installed storage breakdown and cleanup behavior under real device storage pressure | Pending device selection |
| #35 | Signed legacy-install export, new-ID import, data verification, and permission re-enable path | Pending signed device setup |

## Targeted command examples

From the repository root on Windows, use the wrapper and run only the affected class names. The JDK and Gradle cache should remain outside the repository.

```powershell
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.NotificationProcessingStoreTest'
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ApplicationBackupTest'
./gradlew.bat :localllm:testDebugUnitTest --tests 'com.example.qqaihelper.localllm.PluginManagerStorageBudgetTest'
```

Instrumentation tests should name the relevant class and an explicitly selected emulator serial. Never run destructive test fixtures against the user's normal application identity. For physical-device checks, wait for the user to designate a ready device and record only synthetic content.

## Release gate

- Required P0 host checks pass with no unexplained skips or failures.
- Relevant emulator journeys pass with real view interactions and database/run-state assertions.
- Physical-device cases are reported individually. Unavailable cases remain marked pending and are not counted as passed.
- Release APK and AAB are measured as individual files and each remains at or below 100,000,000 bytes.
- Installed application data and cache are measured under the agreed 300,000,000-byte budget. User tool packages and their dedicated dependencies are reported separately. Over-budget behavior preserves user data.
- Test fixtures use synthetic notifications, attachments, model responses, and credentials. Secrets and private user data must not enter screenshots, logs, artifacts, or issue comments.
