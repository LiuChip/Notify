# Notification Serialization Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Notifications accepted by filtering see preceding notification commits and never apply a model decision against a stale context.

**Architecture:** Keep pre-filtering outside a process-wide FIFO. The sole consumer retries snapshot invalidation once; compare the effective items, event metadata and confirmed profile actually sent to the model inside the same short SQLite writer transaction that would apply the result. No LLM invocation inside a transaction.

**Tech Stack:** Kotlin coroutines, Android SQLite, Android instrumentation, Gradle.

---

### 31A.1 — Ordered notification intake and matching

- [ ] RED: In `app/src/androidTest/java/com/example/qqaihelper/ai/TextInputIntegrationTest.kt` or adjacent notification integration test, suspend A's scripted LLM with a `CompletableDeferred`; submit B through the same AppGraph notification intake and assert B has not invoked the model. Release A, assert B receives the actual event ID and A's text, return `update` with that ID, and assert one event with both items. Submit a semantic duplicate with a scripted `ignore` decision and assert no new item. Add one failure case where B still runs after A fails.
- [ ] GREEN: In `app/src/main/java/com/example/qqaihelper/QQNotificationListener.kt`, enqueue directly after filtering; in `app/src/main/java/com/example/qqaihelper/data/AppGraph.kt`, own one consumer and keep each request's entire judgment/commit in one slot. Record monotonic queue wait only, without content. Preserve intake ordering across paths, distinguish failure retries from snapshot retry, and do not silently drop queued work. In `app/src/main/java/com/example/qqaihelper/ai/DecisionApplier.kt`, atomically create and attach the notification's event only after the confidence, time, and overlap checks. In `app/src/main/java/com/example/qqaihelper/ai/AnalysisPrompt.kt`, describe matching, semantic duplicates and ambiguous attribution using the existing decision protocol. Do not change text/document create semantics.
- [ ] Run `bash ./gradlew :app:connectedDebugAndroidTest --offline --console=plain` against the instrumented regression. Record the observed failure before implementation and success afterward.

### 31A.2 — Reject stale decisions at commit

- [ ] RED: Pause model attempt one, commit a real edit, then complete with a distinguishable stale decision. Assert there is no stale write, a second call sees the edit and writes only the fresh decision. Repeat the edit during both attempts and assert exactly one pending draft, no automatic item or event, and two total model calls. Stable input should call the model once. Exercise a confirmed profile edit and time-based expiration as independent invalidators.
- [ ] GREEN: In `app/src/main/java/com/example/qqaihelper/ai/AnalysisCoordinator.kt`, return the exact projection used by the notification attempt (full effective items, relevant container fields and confirmed profile). In `app/src/main/java/com/example/qqaihelper/ai/DecisionApplier.kt`, compare the current projection in its writer transaction before side effects. Check the same field projection and comparison order; do not invalidate on counters that do not alter the prompt. Move notification exposure accounting out of the window between snapshot capture and validation. Reuse normal draft persistence after the second miss with an explicit stale-context reason. Preserve post-commit reminder sync and verify undo of notification-created business rows.
- [ ] Run the targeted test against real SQLite, and run `bash ./gradlew :app:testDebugUnitTest :app:connectedDebugAndroidTest :app:lintDebug :app:assembleDebug --offline --console=plain -Pkotlin.compiler.execution.strategy=in-process`. Review final tests and diff for both specification and code quality before marking 31A complete.

### 31A.3 — Physical-device handoff

- [ ] Produce an installable ARM64 APK from the reviewed candidate with its SHA-256, Git revision, enabled runtime scope, and test evidence. Check APK signature and inspect packaged content. Do not label an experimental or fallback-only APK as the completed product.
- [ ] Deliver with [the physical-device checklist](<evidence/batch-4/notification-device-acceptance.md>). Keep device rows unverified until the user signs off; keep this gate separate from full batches 3–7 and from simulator evidence.
