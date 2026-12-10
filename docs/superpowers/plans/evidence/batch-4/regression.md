# Batch 4 regression checkpoint (2026-12-06)

Tested source revision: `a1789c3` on `ai-schedule-rework`. This is a regression checkpoint, not a batch acceptance or push record.

## Commands and results

Using Microsoft JDK 17, the worktree-local Android SDK/Gradle state, and the headless ARM64 API 35 `schedule_test` emulator:

```sh
bash ./gradlew :app:testDebugUnitTest :app:connectedDebugAndroidTest \
  :app:lintDebug :app:assembleDebug --offline --console=plain \
  -Pkotlin.compiler.execution.strategy=in-process
```

- Gradle exit code 0; `lintDebug` and `assembleDebug` succeeded.
- JVM XML: 200 tests, 0 failures, 0 errors, 0 skipped.
- Connected Android XML: 171 tests, 0 failures, 0 errors, 0 skipped.
- Local command log: `.tooling/batch4-regression.log` (ignored).

## Notification pipeline coverage

`notificationBatchFiltersBeforeFullContextAnalysisAndWritesOnlyKeptItems` exercises the notification batch processor and shared analysis entry point against real Android SQLite, using fake model responses. It asserts rejection of unselected senders' apps, direct passage of keyword matches, association of reversed generic-filter results with their original notifications, conservative retention on errors or invalid output, and persisted per-app counts. The fake full-analysis model checks all 55 eligible seeded items plus earlier retained outputs and the 30 confirmed profile entries on every call; it never receives expired/done items or an unconfirmed fact. Separate appointments use nonconflicting dates so this test isolates filtering from conflict handling. This test does not synthesize OS notification delivery or call a real model provider.

The regression does not prove that the Android Python runtime loads or that the organizer completes with that runtime. Those acceptance checks remain open, as does independent Batch 4 design review at this checkpoint.

## Settings integration follow-up

At `4aefea6`, the capture-rule and profile Settings tests reset the shared application graph before and after each test. The preceding combined device run had 3 Settings failures and logged that `schedule.db` was unlinked while still open. The follow-up changes only test fixtures.

- API 35 ARM64 emulator: 175 tests, 0 failures, 0 errors, 0 skipped. Both capture-rule Settings tests and all three profile Settings tests passed.
- JVM: 215 tests, 0 failures, 0 errors, 0 skipped. Lint and debug APK assembly also passed.
- Local logs: `.tooling/settings-graph-regression.log` and `.tooling/settings-graph-host-regression.log` (ignored).

These results do not replace the physical-device notification workflow check or the Android Python organizer acceptance. No batch is marked accepted or pushed by this checkpoint.

## Combined regression at `bb20b16`

The Gradle command above completed successfully against the API 35 ARM64 emulator (`emulator-5554`) with Microsoft JDK 17 and the worktree-local SDK and Gradle cache. XML reports recorded 234 JVM tests and 194 connected Android tests, with no failures, errors, or skips. `lintDebug` and `assembleDebug` also succeeded.

- Organizer: all 12 `AgentLoopTest` cases and all 10 `OrganizeProductionIntegrationTest` cases passed. These cover the organizer loop and Android transaction behavior with scripted model responses, including preview isolation, cancellation, confirmation, and rollback.
- Notifications: the notification batch processor regression passed. This does not replace notification delivery from a real app on a physical device.
- Tool health: the periodic scheduling test passed. This confirms scheduling, not sample execution by the production Python runtime.

This is a regression checkpoint only. It does not qualify the production Termux runtime, physical-device workflows, or batch acceptance.

## Follow-up at `12743e0`

The same Gradle command exited 0 on the API 35 ARM64 emulator. Lint and debug APK assembly passed; XML reports show 250 JVM and 196 connected Android tests, all with zero failures, errors or skips. The new `filteredNotificationsReachFullAnalysisAndPersistRuleStats` test verified that the batch processor passes only retained notifications to the shared coordinator, that each analysis receives all 36 eligible items and 30 profiles, and that the rule counters persist in SQLite. It uses scripted model replies and does not exercise Android OS notification delivery. The ignored local log is `.tooling/batch4-followup-regression.log`.

## Combined regression at `5d14b3d`

The Gradle command above, with `ANDROID_SERIAL=emulator-5554`, completed successfully in 53 seconds on the ARM64 API 35 emulator. XML reports recorded 257 JVM tests and 197 connected Android tests, with no failures, errors or skips. Android Lint and debug APK assembly also passed. The ignored local log is `.tooling/round99-android-regression.log`.

ADB listed only the emulator. The selected Docker Desktop context could not connect to its daemon because the socket was absent. This run did not build the formal Termux payload, validate physical-device notification delivery, or qualify any additional batch for acceptance.

## Notification serialization follow-up (31A)

Before the fix, `NotificationSerializationTest.queuedNotificationSeesTheCommittedContainerAndAppendsToIt` failed on an ARM64 Android 15 emulator: while A was suspended awaiting a reply, B entered the model with zero effective items. The focused run reported 1 test, 1 failure, 0 errors and 0 skips. The local RED report is `.tooling/serial-notification-fifo-red.xml`. This demonstrates the old race, not that the new queue or stale-decision guard passes.

## Draft confirmation follow-up (2026-12-10)

Confirming a pending proposal opens the existing item editor with the proposed fields. Saving creates the item and any new event and marks the draft `applied` in one SQLite transaction. Canceling or failing validation preserves the pending draft.

`DraftInboxViewModelTest` (3 tests) and `ItemEditIntegrationTest` (22 tests) passed on the local worktree with zero failures, errors, or skips. The tests cover invalid proposals, the 180-day inferred deadline with the original wording retained, one application from two open editors, and rollback and retry after a forced item insertion failure. Independent review and physical-device acceptance remain open.

## Physical-device acceptance (not yet run)

Also run the [notification concurrency and stale-decision device checklist](<notification-device-acceptance.md>) on the delivered candidate. The original filter and counter scenario below remains a separate check.

1. On a physical Android device, install the candidate APK and record its source revision, Android version and device model. Use a test account, synthetic messages and a model endpoint approved for receiving the test data. Grant notification access, enable message listening, and verify the configured listening window is open.
2. In Settings > Rule management, enable capture for the test messaging app. Add the keyword `面试确认` and enable generic filtering with a rule to keep direct recruiter messages or specific career events and discard unrelated promotions. Note the initial per-app counters and use an otherwise quiet test app.
3. With the app in the background, send three distinct notifications from that messaging app: `面试确认：明天 14:00 视频面试`, `招聘会：下周五 10:00 校园礼堂`, and `限时优惠：全场五折`. Check that the first bypasses generic filtering, the second passes it and reaches analysis, and the third never reaches full analysis. Check the schedule, drafts and processing results; do not assume that reaching analysis always creates an item.
4. After processing settles, verify counter deltas of +3 captured, +1 keyword match, +2 generic decisions and +1 generic pass. Separately send a notification from an unselected app and verify it generates no analysis. Record the observed deltas and processing results without including credentials or real notification text.

This remains an acceptance checklist, not evidence of a completed physical-device run.
