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

## Recommended next steps

1. Add organizer-named test(s) within allowed organizer-specific contract test scope that try model-issued begin/commit/rollback dispatch and assert denial/no正式库 mutation, plus successful transaction creation only via workflow and separate user confirmation.
2. Run targeted Gradle organizer JVM/instrumented contract tests on the intended host/device only when authorized; preserve logs under this evidence directory. Do not claim connected acceptance absent a connected device.
3. Coordinate any production change with lead; no production files, shared Gradle configuration, AppGraph, termux, ingestion code, or commits were changed here.
