# Task 41 Tool Recovery Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** Close the production gap between a failed tool, its removal from execution, and explicit user recovery or irreversible deletion.

**Architecture:** `FormatRouter` is the only production selection boundary and returns one `normal` tool or no tool. `AppGraph` installs debug-only built-in fixtures before routing, constructs `DocxDocumentAdapter` from the selected persisted source and gives it a third-party execution ledger. `ToolsFragment` exposes the existing relearning agent and manual-repair flow plus whole-lineage physical deletion for stale third-party tools.

**Tech Stack:** Kotlin, Android XML/MDC, SQLiteOpenHelper, JUnit4, Robolectric 4.16.1, OkHttp-backed existing `RelearnToolAgent`.

**Authoritative spec:** [Task 41 design](../specs/2026-12-13-task41-tool-recovery-design.md). Existing plan: [batch 0–7 plan](2026-11-29-ai-schedule-rework.md), Task 41 at lines 451–460.

---

### Task 1: Route only an unambiguous normal tool

**Files:**
- Create: `app/src/main/java/com/example/qqaihelper/tools/FormatRouter.kt`
- Create: `app/src/test/java/com/example/qqaihelper/tools/FormatRouterTest.kt`
- Modify: `app/src/main/java/com/example/qqaihelper/tools/DocxDocumentAdapter.kt`

- [x] **Write the failing tests.** Use real Robolectric SQLite and `ToolRepository`. Create normal/pending/stale third-party tools with `docx`, `txt`, `csv`, and `xlsx`. Assert `FormatRouter(repository, includeBuiltins = false).route("docx")` returns only the normal tool, case/dots normalize, pending/stale/unknown return null, and duplicate normal candidates throw `IllegalStateException`. Assert a normal built-in is excluded unless `includeBuiltins = true`.

```kotlin
val normal = repository.create("reader", listOf("docx"), "Read documents", "source", false)
repository.setStatus(normal.id, ToolRepository.STATUS_NORMAL)
val routed = FormatRouter(repository, includeBuiltins = false).route(".DOCX")
assertEquals(normal.id, routed?.id)
assertNull(FormatRouter(repository, false).route("unknown"))
```

- [x] **Run RED.** Run `:app:testDebugUnitTest --tests '*FormatRouterTest'`; expected unresolved `FormatRouter`.
- [x] **Implement the smallest router.** Normalize the extension without accepting path/URI input, query normal rows, include builtins only in debug routing, return null for no match, and throw on multiple normal matches. Do not run a script or call a model.

```kotlin
class FormatRouter(
    private val repository: ToolRepository,
    private val includeBuiltins: Boolean,
) {
    fun route(extension: String): ToolRepository.Tool? {
        val normalized = extension.trim().removePrefix(".").lowercase()
        val candidates = repository.listByLru().filter {
            it.status == ToolRepository.STATUS_NORMAL &&
                (includeBuiltins || !it.builtin) && normalized in it.extensions
        }
        check(candidates.size <= 1) { "Multiple normal tools for .$normalized" }
        return candidates.singleOrNull()
    }
}
```

- [x] **Add adapter ledger seam tests.** Extend `DocxDocumentAdapterTest` with a fake runner returning success/nonzero/invalid output. A `toolId` plus `ToolRecovery` records success or `EXECUTION_FAILED`; no tool ID (built-in health fixture) does not use third-party accounting. Cancellation must not be reported as a successful conversion.
- [x] **Run adapter RED, then implement.** Add optional `toolId: Long? = null` and `recovery: ToolRecovery? = null`, require both together, and record success only after valid output is decoded and returned. Record failed third-party execution on nonzero/unavailable/invalid output, preserving the existing preview exception contract. Do not catch cancellation and turn it into a normal failure result.
- [x] **Run GREEN.** Run both targeted test classes and `git diff --check`.
- [x] **Commit only Task 1 files.** `feat: route documents through normal tool catalog`.

### Task 2: Bind AppGraph and InputFragment to the router

**Files:**
- Modify: `app/src/main/java/com/example/qqaihelper/data/AppGraph.kt`
- Modify: `app/src/main/java/com/example/qqaihelper/ui/InputFragment.kt`
- Create/modify: focused Robolectric routing tests and `app/src/main/res/values*/strings.xml`

- [x] **Write the failing production tests.** Assert a stale tool causes `documentAdapter` to fail before runner construction, and a normal third-party tool's persisted `scriptPath` is the one executed. Assert no-tool error is a specific actionable state, not `docx_open_failed` or a built-in fallback.

```kotlin
val graph = AppGraph(context)
val stale = graph.toolRepository.create("reader", listOf("docx"), "Read", "source", false)
graph.toolRepository.setStatus(stale.id, ToolRepository.STATUS_STALE)
assertThrows(DocumentToolUnavailableException::class.java) {
    runBlocking { graph.documentAdapter(DocumentFormat.DOCX) }
}
```

- [x] **Run RED.** Expected the old adapter to install and run an APK script despite stale state.
- [x] **Implement AppGraph selection.** Initialize `BuiltInDocxHealthSample` only for debug builds, route `format.extension` with builtins enabled only in debug, reject missing tools with a typed no-tool error, open `packagedPythonRuntime` using the selected script, and pass `ToolRecovery(toolRepository)` only for third-party tools. Keep organizer packaged scripts independent of user-tool routing.
- [x] **Move built-in document converter assets to debug.** Relocate only `docx_to_markdown.py`, its health sample/digest and other built-in document converter fixtures if required by the spec from `src/main` to `src/debug`. Add an APK/source-set test proving release cannot discover the built-in fixture. Preserve organizer runtime assets.
- [x] **Handle the typed error in InputFragment.** Show a string that tells the user to import a tool or let the Agent learn one. Do not instantiate `DocxDocumentAdapter` or open a runner on this path.
- [x] **Run GREEN.** Run new focused tests plus existing `InputFragmentTest` and `DocxDocumentAdapterTest`; run lint/assemble and inspect debug/release assets.
- [x] **Commit Task 2 files.** `feat: enforce document tool availability before execution`.

### Task 3: Physical deletion with filesystem rollback

**Files:**
- Modify: `app/src/main/java/com/example/qqaihelper/tools/ToolRepository.kt`
- Modify: `app/src/main/java/com/example/qqaihelper/tools/ToolRecovery.kt`
- Create: `app/src/test/java/com/example/qqaihelper/tools/ToolDeletionTest.kt`

- [x] **Write failing deletion tests.** Create a stale original, pending replacement, and a second rejected/unapproved descendant where the repository permits it. Include a built-in and unrelated tool. Assert the named third-party chain and all private source files disappear, unrelated records/files survive, and a stale-only selection cannot delete another normal tool unless it is genuinely in the same lineage. Builtins must be rejected.
- [x] **Write failure-injection tests.** Fail after DB mutation and after a source rename; assert every original DB row and source file is restored. Missing already-deleted sources are tolerated only when the persisted path belongs to the selected lineage and is inside the private tools directory. Reject symlinks/absolute paths outside that directory.
- [x] **Run RED.** Expected unresolved deletion API.
- [x] **Implement coordinated deletion.** Resolve the complete version lineage by `predecessor_id` ancestry, not by unrelated same-name tools. Verify the selected tool is a stale third-party tool and no builtin exists in the chain. Move source files to same-directory temporary tombstones, delete DB rows in one transaction, then remove tombstones; on failure restore DB/files. `ToolRecovery.deleteLineage(toolId)` returns deleted version count. Never delete samples or builtins implicitly.

```kotlin
fun deleteLineage(toolId: Long): Int {
    val count = repository.deleteThirdPartyLineage(toolId)
    check(count > 0) { "No deletable tool lineage" }
    return count
}
```

- [x] **Run GREEN.** Run deletion, recovery, approval/replacement regressions and `git diff --check`.
- [x] **Commit Task 3 files.** `feat: physically delete third party tool lineage safely`.

### Task 4: Relearn, repair and delete UI actions

**Files:**
- Modify: `app/src/main/java/com/example/qqaihelper/ui/ToolsFragment.kt`
- Modify: `app/src/main/java/com/example/qqaihelper/data/AppGraph.kt`
- Modify: `app/src/test/java/com/example/qqaihelper/ui/ToolsFragmentTest.kt`
- Modify: `app/src/main/res/values/strings.xml`, `app/src/main/res/values-zh-rCN/strings.xml` as present

- [x] **Write failing UI tests.** For stale third-party tools assert visible relearn/manual-repair/delete actions. Delete confirmation includes the exact chain count and irreversibility; cancel performs zero deletion; confirm deletes all versions. Relearn uses a fake `LlmClient`, creates only a pending linked replacement, never executes old/new source, and refreshes the review action. Builtins have neither delete nor relearn.

```kotlin
onView(withText(R.string.tools_delete_action)).perform(click())
onView(withText(R.string.tools_delete_confirm)).check(matches(isDisplayed()))
assertTrue(repository.listByName(stale.name).isNotEmpty())
onView(withText(R.string.tools_delete_confirm)).perform(click())
assertTrue(repository.listByName(stale.name).isEmpty())
```

- [x] **Run RED.** Expected missing actions/resources.
- [x] **Wire AppGraph's relearning agent.** Reuse `DeferredLlmClient { OpenAiCompatibleClient.from(appContext) }`, `toolRepository`, `privateTools` and `thirdPartyToolPolicy::isEnabled`; construct lazily so opening Tools never calls a provider.
- [x] **Implement UI with one in-flight mutation.** Relearn maps `recovery_reason` to `REPEATED_CONVERSION_FAILURE` or `SAMPLE_MISMATCH`, shows progress/error and never changes stale state to normal. Delete shows version count and permanent-loss confirmation; after confirmation call `deleteLineage` on IO and refresh. Dismiss/cancel clears dialogs and permits later actions; view destruction cancels scope.
- [x] **Run GREEN.** Run ToolsFragment/relearn/recovery tests, full JVM tests, lint and assemble.
- [x] **Commit Task 4 files.** `feat: add reviewed tool recovery and deletion actions`.

### Task 5: Independent reviews and evidence

**Files:**
- Create: `docs/superpowers/plans/evidence/batch-6/task41-delivery.md`

- [x] **Specification review.** An independent reviewer compares every decision in the approved spec with exact files/tests, including no-tool runner avoidance, stale filtering, deletion atomicity, debug-only builtins, pending relearning, and no fallback.
- [x] **Quality review.** After spec approval, a separate reviewer checks cancellation, concurrency, filesystem rollback, path confinement, stale UI state, duplicate actions, sensitive output and test validity. Fix all findings and re-review.
- [x] **Full host verification.** Run `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease`, inspect debug/release APK assets, and record exact counts/errors. Run connected tests only if `adb devices -l` shows a real connected target; otherwise mark them not run.
- [x] **Record delivery without overclaiming.** Include commits, commands, test results, APK paths, source/build hashes, review findings/fixes, and physical-device/live-model/runtime gaps. Do not mark batch 6 or the overall 0–7 goal accepted based on host tests alone.
- [x] **Commit evidence.** `docs: record task 41 recovery verification`.
