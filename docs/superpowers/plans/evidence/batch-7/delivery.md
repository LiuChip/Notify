# Batch 7 host delivery checkpoint (Tasks 43–47)

**Device update (2026-12-14).** The [Android 17 device report](../batch-7/device-acceptance.md) records 284 passing instrumented tests, including QA CPython and offline Whisper. It supersedes the earlier device availability statements below. Real provider and release acceptance remain open.

## Historical host checkpoint

**Status:** host-side implementation and verification complete for this checkpoint; not final acceptance. The latest clean integrated host gate is recorded below. Device/provider acceptance remains unrun and is not inferred from compilation, JVM tests, or APK inspection.

## Task 43 — audio and fixed Whisper transcription

- Fixed transcription → editable preview → explicit confirmation → shared analysis flow; no generated Agent tool is used for speech recognition.
- Recording requests microphone permission at use time, writes app-private temporary M4A, and is cleaned on cancellation/lifecycle exit. File selection accepts WAV/M4A; recording and imported audio converge on preview/confirm.
- Local Whisper uses a pinned whisper.cpp v1.9.6 CPU JNI library for arm64-v8a. MediaExtractor/MediaCodec decoding is bounded to 10 minutes and streams downmix/resampling to mono 16 kHz. The user imports a model into private storage only after SHA-256 verification; the model is revalidated before use.
- Cloud transcription shows the destination host and requires separate upload consent. Cancellation, empty output, denial and timeout paths are covered by host tests.
- Independent review found that coroutine cancellation previously could not interrupt synchronous JNI inference. Fixed by running native work on a single-flight executor backed by `SynchronousQueue` (no queued audio sample arrays), bridging coroutine cancellation/timeout to a native atomic abort token checked by whisper.cpp's ggml abort callback, and holding token ownership until native cleanup. Concurrent work is rejected with a retryable busy error; four host tests cover cancellation, timeout, late completion, failure cleanup, and bounded admission. Model-file initialization itself is not interruptible, but cancellation is checked immediately after it and before inference. This proves the host bridge contract and native compilation, not actual device inference cancellation latency/performance.

## Task 44 — image intake

- Gallery/camera results are staged to a private snapshot; consent displays the exact HTTPS endpoint snapshot used for recognition. Redirects, SSL redirects and automatic retries are disabled; recognition carries no schedule/profile context.
- Recognition output is editable; only explicit non-empty confirmation enters the shared analysis path. Approved image tools are shown as explicit user choices, require the third-party policy, and route through document preview; there is no automatic OCR execution or bundled OCR path.
- Image endpoint, snapshot lifecycle, upload consent, no-context behavior, cancellation and tool routing have host test coverage. Actual camera/gallery and multimodal-provider behavior remain unverified on a device/service.

## Task 45 — PDF/XLSX production package

- Deterministic PDF/XLSX converters are production assets and registered built-in tools, independent of the third-party-tools opt-in. They use the shared preview/analysis flow; known formats do not fall through to generated-tool learning.
- A pinned pure-Python dependency bundle (pypdf 7.1.0, openpyxl 3.1.5, et_xmlfile 2.0.0, defusedxml 0.7.1) is SHA-256 checked and unpacked only into app-private storage. Extraction rejects traversal, duplicates, native ELF and unsupported types, and is bounded by archive/extracted size and entry count.
- PDF parsing bounds input size, page/chunk count and chunk/manifest size; XLSX parsing bounds input/archive, entry/sheet/row/column and output sizes, rejects encrypted/corrupt input, and uses defused XML. Legacy `.xls` is intentionally rejected.
- APK verifier checks converter/dependency presence and Debug-only DOCX health fixtures. Rebuilding the dependency archive from `.tooling/python-site` previously reproduced SHA-256 `14c5f099560e305f7e411e973f932ccf4499c515b728f53d8751f958c8d90c3b`.

## Task 46 — unified cloud/local provider settings

- Cloud and local model providers share `LlmClient` and `AnalysisCoordinator`; the coordinator supplies the complete effective schedule set and confirmed profiles. Missing local plugin/configuration fails closed; provider summaries avoid exposing API keys; switching away stops the local server.
- Legacy schedule-mode preferences, controls and prompts were removed. Host tests cover provider selection, fail-closed configuration, server lifecycle, summary redaction and coordinator context.

## Task 47 — docs, attribution and acceptance mapping

- README (Chinese/English) distinguishes local processing, cloud audio/image destinations, optional calendar access, microphone/camera usage, deterministic document parsing and third-party tool review boundaries.
- CHANGELOG now keeps new work under the correct Unreleased headings and states substantial independent modifications while preserving original copyright/license notices. APK notices preserve upstream license/copyright and state that modifications imply no upstream review, sponsorship or endorsement.
- The acceptance coverage is intentionally split by boundary rather than represented by one false end-to-end simulation: `AnalysisCoordinatorTest` covers notification/text/document shared effective context; `ImageInputIntegrationTest` covers image privacy/confirmation; `TextInputIntegrationTest` covers confirmed document/PDF chunk analysis and transactional apply; `ToolLearningEndToEndTest` covers the approved generated-tool path; audio controller/model-store/PCM tests cover host logic; `ModelProviderTest` covers provider wiring. Instrumentation sources compile but have not been run on a connected target.

## Fresh host verification (2026-12-14)

- Clean integrated Gradle command: `clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease :app:compileDebugAndroidTestKotlin` — **BUILD SUCCESSFUL** (1m50s). The generated test XML reports **514 tests, 0 failures, 0 errors, 0 skipped** across 82 suites.
- `pytest -q app/src/test/python` — **119 passed, 88 subtests passed**.
- `:app:lintDebug`, Debug/Release assembly and APK asset-verification tasks passed; instrumentation Kotlin compiled, not executed.
- `git diff --check` passed.
- `zipalign -c -P 16 -v 4` passed for both APKs. Required third-party/license/dependency assets were byte-compared against source (8 entries each). All 4 arm64 `.so` libraries in each APK have PT_LOAD alignment >= 16 KiB.
- JNI symbol inspection confirms the packaged library exports the token create/cancel/release and revised transcription entry points.
- Debug APK SHA-256: `f3d2128542400c3a9ca913730b394887695a4732ec6f6345011de5c6ace2a0e2`.
- Unsigned Release APK SHA-256: `2553711015de9fc9f9548de5f15d6f2ced949cc2ea61117b407721e98885282c`.
- Release APK is unsigned; these are local build artifacts, not install/signing/release/device acceptance.

## Evidence limits and remaining acceptance

`adb devices -l` is empty. An API 35 ARM64 AVD was provisioned, but emulator launch exited with status 132 before adb registration (tried SwiftShader and software/no-acceleration modes). No connected instrumentation or physical-device run was performed. Remaining acceptance needs a real Android device and/or actual model-provider accounts: microphone/camera/SAF interaction, MediaCodec WAV/M4A, actual Whisper inference/performance/cancellation, packaged Android Python runtime and real PDF/XLSX samples/long-document behavior, cloud upload allow/deny, local/cloud provider outputs and offline behavior, cold start/reboot/backup/restore, and device-side tool health/recovery. Independent source review found the original cancellation defect and, after the repair, confirmed the single-flight executor/rejection/token cleanup has no remaining Critical/Important issue. The reviewer notes model initialization itself remains non-interruptible and actual device-side cancellation latency remains unverified.
