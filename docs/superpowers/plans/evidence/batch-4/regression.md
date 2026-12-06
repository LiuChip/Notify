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
