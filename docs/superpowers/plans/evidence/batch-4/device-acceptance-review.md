# Batch 4 acceptance evidence review (2026-12-07)

Scope: independent review of the final Batch 4 requirements in the [project-local DESIGN.md](../../../../../.handoff/DESIGN.md) (items ⑲–㉒ at lines 2555–2559), existing regression evidence, and targeted test coverage. No shared application code or existing tests were edited. No Gradle command was run in this review.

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

## Focused acceptance checklist (read-only follow-up)

Use this as the fastest evidence route; do not wait on Gradle/emulator for device-only claims.

1. **Queued notifications / visible draft:** Existing code-level proof is `NotificationSerializationTest` (Android SQLite + scripted model): FIFO A→B sees A's committed container (lines 54–100); stale item edits retry and stale twice creates exactly one pending, untargeted draft (lines 138–167); profile edits refresh prompt (169–186); failed/canceled work does not stop the queue (227–301). This proves database behavior, not that users can see/review drafts: `DraftRepository.listPending()` exposes rows (source lines 47–54), but no pending-notification-draft screen/entry point was found. Therefore physical UI acceptance for “row-visible pending draft” is **not met by this app**; do not mark it passed by checking schedule UI. If persistence alone is requested, on synthetic test data only, export backup and verify exactly one corresponding `draft` row with `status='pending'` (existing method in `notification-device-acceptance.md`, line 22).
2. **Profile facts / prompt insertion:** `ProfileRepositoryTest` covers pending confirmation, edits/deletion, expiry boundaries, active top-30, and management behavior. `AnalysisCoordinatorTest` lines 105–168 and 332–363 asserts only kept notifications enter full analysis, exactly 30 active confirmed facts enter the model prompt, expired/inactive facts do not, and exposure counters update. `NotificationSerializationTest` lines 169–220 proves a profile edit refreshes a stale prompt while usage-only counter changes do not retry. Fastest command after serialized approval: `bash ./gradlew :app:connectedDebugAndroidTest --tests 'com.example.qqaihelper.ai.NotificationSerializationTest' --tests 'com.example.qqaihelper.ai.AnalysisCoordinatorTest' --tests 'com.example.qqaihelper.data.ProfileRepositoryTest' --offline --console=plain -Pkotlin.compiler.execution.strategy=in-process`. Device UI smoke: add synthetic fact in Profile, run analysis and verify expected fact appears in prompt only by fake/test endpoint logs (never real facts); confirm pending fact remains excluded until user confirmation; expire/delete and verify no later injection.
3. **OS reminders:** Existing automated evidence checks reminder DB eligibility, scheduled PendingIntent receiver/trigger, stale-trigger rejection and notification posting under Robolectric/instrumented Android tests (`app/src/test/java/com/example/qqaihelper/data/ItemEditIntegrationTest.kt:325-377`). Implementation selects exact alarm when allowed, otherwise inexact alarm and exposes fallback notice (`app/src/main/java/com/example/qqaihelper/reminder/ReminderScheduler.kt:22-41,61-67`); manifest declares `SCHEDULE_EXACT_ALARM` and `POST_NOTIFICATIONS` (`app/src/main/AndroidManifest.xml:16-23`). No automated test proves actual delivery in Doze, OEM background restrictions, permission UX, or Android 12+ exact-alarm special access on physical hardware. Device gate: create a synthetic future task (few minutes ahead), enable notifications and grant exact-alarm access if offered; observe one reminder at due time while app backgrounded/locked; repeat with exact-alarm access denied and verify inexact-warning disclosure/persisted fallback, then cancel/change task and verify no stale alert. Record API/device, permissions, trigger/result; do not use personal task/profile content. Suggested focused command: `bash ./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest' --offline --console=plain -Pkotlin.compiler.execution.strategy=in-process`.

**Acceptance boundary:** code/tests establish queue serialization, stale-write protection, profile selection/invalidation, and alarm/receiver logic; only a designated physical Android device can establish OS notification capture and reminder delivery. Current repository evidence records no physical device acceptance (`notification-device-acceptance.md:3,8,24`). Do not claim row-visible draft review: it is an explicit product/UI gap, not a device-only gate.

## Reverification

Per task constraint, this subagent did not run Gradle because the parent agent owns shared Gradle state. After the parent authorizes a serialized run, use the regression checkpoint command from `regression.md`:

```sh
bash ./gradlew :app:testDebugUnitTest :app:connectedDebugAndroidTest \
  :app:lintDebug :app:assembleDebug --offline --console=plain \
  -Pkotlin.compiler.execution.strategy=in-process
```

This is a suggested rerun, not a result produced by this review. Physical-device acceptance remains pending even if this command passes.
