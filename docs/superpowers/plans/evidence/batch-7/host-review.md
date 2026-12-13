# Tasks 38–47 host specification and safety review

**Review date:** 2026-12-14 (Asia/Shanghai)
**Scope:** Current continuation worktree source, tests, product plan, and `.handoff/DESIGN.md`. This is a maintainer self-review, not an independent reviewer sign-off. Device/provider behavior is explicitly outside this review.

## Review matrix

| Task | Host-side review | Result / remaining boundary |
|---|---|---|
| 38 | Compared one-shot constrained `ToolLearningAgent` with the Organizer `AgentLoop` requirements; checked prompt inputs, extension binding, strict bounded JSON, opt-in recheck, pending-only persistence, and absence of a runner/approval capability. | No host code finding. The 20+ progress / 3-stall / 60-second per-round contract is covered by Task 23 `AgentLoopTest`; it is not claimed as generated-tool multi-round behavior. This deliberate separation avoids executing unapproved source. |
| 39 | Checked `ToolApprovalRepository`/`ToolRepository` source-snapshot approval, pending status restrictions, audit data, LRU eviction boundary, and source retention. | No host code finding. Actual generated script execution after approval remains a device/runtime acceptance item. |
| 40 | Checked default-off policy and first-enable warning path, URL HTTPS/no-redirect/same-origin validation, bounded archive staging, traversal/duplicate/symlink checks, pending import state, and policy recheck before persistence. | No host code finding. SAF/UI warning and malicious archive behavior on Android remain device acceptance items. |
| 41 | Checked stale-vs-delete semantics, source lineage retention, replacement pending state, built-in exclusions, and the review/approval boundary. | No host code finding. Real runtime failure/recovery remains device acceptance. |
| 42 | Reviewed `ToolLearningEndToEndTest` coverage for pending denial, reject/re-propose/approve, argv invocation, preview/analysis routing, opt-out and stale/relearn lineage. | Host end-to-end tests are present. Actual Python runtime and model-provider execution remain unverified on a device. |
| 43 | Checked explicit microphone permission, private temporary capture, local model SHA-256 import/revalidation, bounded MediaCodec decode/resampling, fixed STT path, upload destination consent, preview/confirm, cancellation and cleanup code/tests. | Independent review found JNI inference ignored coroutine cancellation/timeouts. Fixed with a native atomic abort token polled by whisper.cpp's ggml abort callback, single-flight `SynchronousQueue` admission (no queued large sample arrays), and lifecycle-owned worker/token cleanup; five host tests cover cancellation, timeout, late completion, cleanup and concurrency admission. A second independent look found no Critical/Important residual in the fix. Model-file initialization is not interruptible but is checked immediately after it. Real MediaCodec, microphone, Whisper inference/cancellation latency, memory/performance, and cloud provider consent remain device/service acceptance. |
| 44 | Checked staged private image snapshot lifecycle, immutable endpoint snapshot, HTTPS destination display and confirmation, redirects/retries disabled, image recognition request excludes schedule/profile context, explicit approved-tool selection, preview, and cleanup. | No host code finding. Camera/gallery UI and a real multimodal endpoint remain device/service acceptance. |
| 45 | Checked PDF/XLSX parser input/archive/page/sheet/row/column/output limits, ZIP/XML defenses, read-only parsing, deterministic errors, chunk integrity and cleanup, and built-in routing without third-party learning fallback. | No host code finding. Real Android Python runtime, SAF documents, long-document behavior remain device acceptance. Legacy `.xls` remains intentionally unsupported. |
| 46 | Checked provider fail-closed configuration, local server lifecycle, unified `AnalysisCoordinator`, secret-safe settings summary, and removal of legacy mode preference/UI/prompt paths. | No host code finding. Cloud/local behavior with real credentials, offline operation, and model outputs remain service/device acceptance. |
| 47 | Checked README privacy distinctions, attribution/non-endorsement language, license notices/package verifier, and host coverage mapping. | Host docs/build acceptance is updated; a single monolithic cross-modality `FinalAcceptanceTest` has not been added because existing per-path integration tests exercise different platform boundaries. See delivery mapping. A second independent Tasks 38–47 quality review was completed on 2026-12-14 against HEAD `fa971db8ad74b02cb08b988bca47c3fad92775f0`. It found no Critical/Important issue and recorded one Minor plan deviation: the planned monolithic `FinalAcceptanceTest.kt` was not created; the Task 47 coverage map instead uses boundary-specific tests to avoid simulating device/provider acceptance. That reviewer could not independently rerun Gradle/Python in its environment, so host test/build evidence remains the separately recorded local run. Device/provider acceptance remains outstanding. |

## Cross-cutting checks

- No generated source is executed before explicit approval; policy controls import/proposal capability, not whether approved third-party code is safe.
- Image recognition uses a fixed, confirmed HTTPS endpoint and carries only image plus the fixed recognition instruction; schedule/profile context is added only if the user confirms edited text for unified analysis.
- Audio uses a fixed transcription implementation and cannot create an Agent tool. Cloud audio upload is a separate explicit-consent path.
- Known PDF/XLSX extensions use deterministic built-ins; unsupported legacy `.xls` fails closed rather than learning a parser.
- Host compilation, unit tests, packaging, or instrumentation compilation are not presented as connected or physical-device execution.

## Limitation

Independent source review and a narrow independent follow-up were completed. The first found the Task 43 cancellation defect; the repair and bounded single-flight admission were host-tested and the follow-up found no remaining Critical/Important issue. Device/provider behavior still requires a real target and/or provider account.


## Independent quality review (2026-12-14)

A second reviewer independently inspected the committed Tasks 38–47 implementation, tests, and delivery claims. Result: no Critical or Important findings; one Minor plan deviation is recorded above. The reviewer explicitly did not claim to rerun host gates because its Gradle cache access and Python pytest availability were blocked in that environment. This is a source-quality sign-off only, not a device/provider acceptance sign-off.
