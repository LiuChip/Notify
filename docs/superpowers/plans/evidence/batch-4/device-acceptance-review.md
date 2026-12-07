# Batch 4 acceptance evidence review (2026-12-07)

Scope: independent review of the final Batch 4 requirements in `/Users/liuchip/.hermes/projects/messageaihelper/DESIGN.md` (items ⑲–㉒ at lines 2555–2559), existing regression evidence, and targeted test coverage. No shared application code or existing tests were edited. No Gradle command was run in this review.

## Device availability and safety

Command run:

```sh
adb devices -l
```

Result: `List of devices attached` with no attached devices. No emulator was started. No notifications, accounts, real profile facts, app settings, or private data were accessed or changed. Synthetic OS-delivered notification validation is therefore **NOT VERIFIED**.

## Requirements-to-evidence map

| Design requirement | Available evidence reviewed | Remaining acceptance gap |
|---|---|---|
| Application capture + keyword filters (pure code) | `CaptureRulesSettingsIntegrationTest` exercises persistence/editing of disabled rule filters and toggling while preserving current filters. `NotificationBatchProcessorTest` checks keyword direct-pass and generic route. | No real Android OS notification delivery/device permission workflow observed. |
| Generic prompt, batched decisions, conservative fallback | `NotificationBatchProcessorTest` checks reversed indexed result association, excluded keyword match from generic batch, and retained kept entries. `regression.md` records broad coordinator test: all eligible seeded items and confirmed profiles injected, while expired/done items and unconfirmed facts are excluded. | Provider/network behavior and live notifications are intentionally not exercised by those scripted tests. Generic-filter exception/malformed-output behavior is only covered to the extent present in the existing tests; do not infer device behavior. |
| Rule hit statistics | Batch processor test asserts per-decision deltas; `regression.md` records persistence of captured/keyword/generic counters and earlier end-to-end coordinator-path coverage. | Verify counter deltas on device against the documented synthetic sequence. |
| Profile management, LRU and max 30 | `ProfileSettingsIntegrationTest` covers confirmation/deletion affecting prompt eligibility, expired-fact review without injection, and Settings entry. Existing `ProfileRepositoryTest` and `AnalysisCoordinatorTest` cover active top-30 selection/order and prompt injection. | LRU behavior and cap are automated coverage, not a physical-device workflow; do not use personal profile data for manual checks. |

## Safe next device acceptance

Only when a device is explicitly designated for testing and contains no personal test target data: use a synthetic test app/account, a model endpoint explicitly approved for synthetic text, and an initially empty test profile. Follow the synthetic three-notification and counter-delta procedure in `regression.md` lines 56–63. Record only build/source revision, Android version/model, aggregate counter deltas and pass/fail outcomes; omit message bodies, credentials, and profile contents. If the device is not explicitly designated, do not change settings or enable notification access.

## Reverification

Per task constraint, this subagent did not run Gradle because the parent agent owns shared Gradle state. After the parent authorizes a serialized run, use the regression checkpoint command from `regression.md`:

```sh
bash ./gradlew :app:testDebugUnitTest :app:connectedDebugAndroidTest \
  :app:lintDebug :app:assembleDebug --offline --console=plain \
  -Pkotlin.compiler.execution.strategy=in-process
```

This is a suggested rerun, not a result produced by this review. Physical-device acceptance remains pending even if this command passes.
