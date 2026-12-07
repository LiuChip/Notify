# Batch 3 organizer acceptance review (partial)

## Scope and baseline

- Reviewed at HEAD `4856184ebe2c53137ff783ce962b7457ff876cce` in worktree `ai-schedule-rework`; branch reports 169 commits ahead of origin.
- Batch 3 authority: `/Users/liuchip/.hermes/projects/messageaihelper/DESIGN.md:2549-2553` requires organizer toolbox, transaction_id + diff preview + confirmation/cancel + rollback, schedule UI entry, and no fixed loop round cap (stop on no progress).
- Plan task 20–25: `docs/superpowers/plans/2026-11-29-ai-schedule-rework.md:223-280`.

## Contract findings

- Lifecycle tools are declared in `app/src/main/java/com/example/qqaihelper/agent/ToolCatalog.kt:47-53` (15 canonical names including `begin_transaction`, `commit_transaction`, `rollback_transaction`). `modelToolsForPrompt()` and `dispatch()` use PROPOSE, while `dispatchTrusted()` requires a trusted non-PROPOSE phase (`:24-45`).
- `app/src/main/java/com/example/qqaihelper/agent/AgentLoop.kt:51-55, 189-193` begins a transaction through the trusted `ProposalLifecycle`, filters lifecycle tools from model prompt, reserves transaction/phase args, and uses only no-progress stop threshold `MAX_IDLE_ROUNDS=3`; each round timeout is 60,000ms (`:65-80, 185-190`). There is no max-round cap.
- UI owner is `app/src/main/java/com/example/qqaihelper/ui/OrganizeController.kt:24-58, 103-129, 138-149`: proposal creates staging; explicit `cancel(review)` rolls back; explicit `apply(review)` obtains preview confirmation then applies; undo requires vault authorization. These APIs—not model-dispatched lifecycle tools—cross trusted boundary.
- Relevant coverage already exists: `app/src/test/java/com/example/qqaihelper/agent/ToolCatalogTest.kt:36-62` verifies PROPOSE cannot commit/rollback, trusted paths require matching phase; `app/src/androidTest/java/com/example/qqaihelper/agent/ChangeTransactionStoreTest.kt:40-49, 51-72, 132-153, 223-243` verifies invisible preview/cancel, authorized apply, replay invalidation and rollback safeguards. Organizer integration coverage is in `app/src/androidTest/java/com/example/qqaihelper/agent/OrganizeProductionIntegrationTest.kt:42-95` and Python boundaries at `:151-204, 367-415, 437-498`.
- Added `app/src/test/java/com/example/qqaihelper/agent/OrganizeLifecycleContractTest.kt`: the production organizer catalog omits all three lifecycle operations. `begin_transaction` is allowed in PROPOSE by the generic permission policy but unavailable in this catalog; model attempts to commit or roll back fail at the permission gate. A separate fixture verifies trusted dispatch requires the matching APPLY or ROLLBACK phase. Existing organizer integration covers preview/cancel/apply/undo and the Python route.

## Verification / device status

- The initial review could not run Gradle with the host cache. The lead reran `bash ./gradlew :app:testDebugUnitTest :app:lintDebug --offline --no-daemon --console=plain -Pkotlin.compiler.execution.strategy=in-process` with the worktree-local Gradle/Android state. JVM results: 287 tests, including both organizer lifecycle cases, with no failures, errors or skips. Android Lint passed. This does not verify the formal runtime or a physical device.
- No CPython probe was treated as acceptance. No physical device, emulator, Docker, or Termux was operated.
- Formal Termux and 40-item device acceptance remain outstanding; plan explicitly defers batch closure until batch 5 runtime and asks for 40-item logs/checksums (`docs/superpowers/plans/2026-11-29-ai-schedule-rework.md:275-280`).

## Follow-up audit after `efce795`

The Python lifecycle checkpoint passed 10 host Python tests, 292 JVM tests, Android test compilation, Lint, and the Debug APK build. With the experimental `termux-bootstrap-xlsx` payload, the focused `PackagedPythonIntegrationTest.appGraphBeginsAndRollsBackOrganizerTransactionsThroughPackagedPython` passed on the ARM64 Android 15 (API 35) emulator (1 test, 0 failures, 0 errors, 0 skips). It verified the AppGraph adapter's SQLite round trip, not the complete controller workflow or physical-device acceptance.

| Acceptance item | Evidence and remaining work |
| --- | --- |
| Model tool coverage | The 12 tools exposed by `OrganizeProposalTools` have Python paths when a payload is installed. Four tools run read-only SQLite queries in Python (`list_events`, `query_effective_items`, `list_items`, `get_similar_items`). The other eight validate proposed mutations in Python before Kotlin stages them. |
| Python SQL writes and transaction lifecycle | DESIGN.md lines 1483–1511 specify Python SQL for the toolbox. The packaged runtime now opens and discards Agent-loop proposals via fixed app-owned Python scripts that update SQLite; the host checks the persisted begin record. Explicit preview cancellation now shares the packaged Python rollback path. The ARM64 API 35 organizer integration suite passed all 19 cases with the experimental payload (no failures, errors or skips); the cancellation regression verifies the app-clock timestamp, no event write, and a stale result on repeat. Staged mutation writes, confirmation/commit and undo still have Kotlin paths. These remaining paths must preserve app-owned authorization and the confirmation boundary. |
| Model authority | `4a850c1` denies all three lifecycle operations in the model's proposal phase, including `begin_transaction` if registered accidentally. `efce795` adds an API 35 integration test that stages an event, rejects the model's commit attempt, confirms the transaction was rolled back and no event was written, then confirms a new proposal successfully. The focused run recorded one pass, zero failures, zero errors and zero skips. This supersedes the earlier finding about `begin_transaction` being allowed in PROPOSE. |
| Packaged interpreter | `3c693ab` exercised the production AppGraph against an experimental APK-packaged Termux on an ARM64 API 35 emulator. A scripted model saw all 40 effective rows, then exercised create, preview, confirm and undo. `d61d2fc` also exercised Chinese similarity ranking. |
| Remaining acceptance | Validate the full mixed-item workflow against the release-candidate payload on a physical ARM64 device. The existing emulator workflow does not cover the planned combined merge, create, attach, cancel, confirm and undo scenario. Capture the matching payload checksum and regression results as specified by task 25. |
