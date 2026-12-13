# Task 41 host delivery evidence (2026-12-14)

## Scope and implementation

Task 41 connects document routing to the normal tool catalog, isolates built-in document fixtures to debug builds, adds whole-lineage third-party deletion with rollback, and exposes relearn/manual repair/delete actions for stale tools.

Commits on branch `ai-schedule-rework-continuation`:

- `141c0f2` — `feat: route documents through normal tool catalog` (router, adapter execution accounting and recovery seams).
- `9e9a171` — `feat: physically delete third party tool lineage safely` (lineage deletion and rollback). This commit also contains the DOCX fixture relocation to debug source sets; the relocation is part of the reviewed Task 2 build isolation, not deletion behavior.
- `d6318a0` — `feat: enforce document tool availability before execution` (AppGraph/InputFragment integration, release fixture isolation for PDF/Excel, typed no-tool/ambiguous errors, and serialized process-start permission checks).
- `e363c4e` — `feat: add reviewed tool recovery and deletion actions` (stale-tool UI, pending relearn replacement, manual repair and irreversible deletion confirmation).

The approved design is `docs/superpowers/specs/2026-12-13-task41-tool-recovery-design.md`; implementation steps are tracked in `docs/superpowers/plans/2026-12-13-task41-tool-recovery.md`.

## Independent reviews

- **Task 2 specification review: PASS.** Normal-only routing, no fallback, runner avoidance on unavailable tools, debug/release separation and organizer runtime preservation were checked. The stale `NoSuchElementException` example in the plan was corrected to the typed `DocumentToolUnavailableException`.
- **Task 2 quality review: PASS after fixes.** Duplicate normal matches now surface an actionable `AmbiguousDocumentToolException` UI message. Third-party process startup and opt-out are serialized; stale-state changes and process creation are serialized by the tool database transaction. Concurrency tests use latches to ensure worker threads have reached the contested boundary before asserting blocking.
- **Task 4 specification review: PASS.** Stale third-party actions, built-in exclusions, deletion count/irreversibility/cancel/confirm behavior, lazy relearn wiring and pending replacement behavior conform. The initial test gap around proving relearn does not execute a script was addressed by checking usage/failure counters remain unchanged and source remains intact.
- **Task 4 quality review: PASS.** No Critical/Important/Minor issues remained after fixes.
- Task 3's lineage deletion received a separate specification and quality review in the implementation turn; no blocking findings remained after the path-validation test gap was addressed.

## Host verification

Command (run from the repository root with JDK 17, local Android SDK, local Gradle cache, and offline Robolectric artifacts):

```text
gradle :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease --no-daemon
```

Result: `BUILD SUCCESSFUL`. Final full JVM result: **469 tests, 0 failures, 0 errors, 0 skipped**. Earlier, a full test attempt failed because the isolated offline Robolectric directory lacked API 26/27/28 instrumented Android jars; the locally cached API 26, 27 and 28 jars were added to that ignored local cache and the complete suite was rerun successfully. This was an environment-cache issue, not a product-code test failure.

APK source-set verification tasks reported:

- `app-debug.apk`: document fixtures present; organizer runtime preserved.
- `app-release-unsigned.apk`: document fixtures absent; organizer runtime preserved.
- Direct ZIP inventory: debug contains 5 document fixture/resource entries (`docx_to_markdown.py`, DOCX health sample and digest, `pdf_to_markdown.py`, `excel_to_markdown.py`); release contains 0; both APKs contain all 14 organizer scripts.

APK outputs (local rebuild artifacts; not committed):

- Debug: `app/build/outputs/apk/debug/app-debug.apk`
- Release unsigned: `app/build/outputs/apk/release/app-release-unsigned.apk`
- SHA-256 debug: `66c25fe94722bfdd17901a8554413a3b2824f1ae052afde3be0c50b6d1f591e5`
- SHA-256 release unsigned: `9df469fe6cc95a4fd530a768e41862952ad0e3f85c5620978b969407453d55f1`

## Acceptance limits / remaining external verification

- `adb devices -l` returned no attached devices. No connected instrumentation/device test, physical sample-document run, reboot/restore check, or live model/provider call was performed.
- Relearn UI tests use an injected fake `LlmClient`; they prove a pending linked replacement is created and no script execution is recorded, but do not validate a real provider response.
- Debug/release APKs were built locally; the release output is unsigned and is not evidence of a distributable signed release.

These are explicit remaining device/provider acceptance items; host results do not mark batch 6 or the overall plan accepted.
