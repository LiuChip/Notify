# Image Input Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace built-in OCR with consent-gated multimodal recognition and a separately approved user image-tool route.

**Architecture:** Keep `LlmClient` text-only. Image recognition has an independent transport and produces a text preview, not a decision. Consent binds image and immutable destination; only confirmed edited text goes to `AnalysisCoordinator`. The manual tool route uses the same preview and awaits the generic approved-tool runtime.

**Tech Stack:** Kotlin, OkHttp, Android Activity Result APIs and FileProvider, SQLite integration tests, packaged Python tools.

---

Approved spec: [Image input design](../specs/2026-12-08-image-input-design.md). Build commands assume this worktree's JDK 17, Android SDK and Gradle cache under `.tooling`; only one lane uses Gradle/emulator at a time. Write a failing assertion, run it and capture the failure, implement the smallest fix, rerun and commit only reviewed task files.

### 44A. Remove bundled OCR independently

- [x] Add an APK asset check for the absence of `image_ocr.py`, OCR model weights and OCR native dependencies; run it against the current APK and capture the script presence. Use `unzip -Z1 app/build/outputs/apk/debug/app-debug.apk` to inspect members.
- [x] Remove `app/src/main/python/tools/image_ocr.py`, `app/src/test/python/test_image_ocr.py`, `app/src/main/java/com/example/qqaihelper/tools/OcrPreview.kt`, `app/src/main/java/com/example/qqaihelper/tools/OcrPreviewLoader.kt`, `app/src/main/java/com/example/qqaihelper/ui/OcrPreviewDialog.kt` and their three corresponding JVM test classes. Remove exclusively OCR-related string entries and packaging references if present. Preserve `CameraCaptureStore.kt`, `CameraInputController.kt` and tests under the corresponding input packages. Do not edit `InputFragment.kt` in this lane.
- [x] Run `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug` and rerun the APK check. Commit `69c21ca`; see the [verification record](evidence/batch-7/image-input-acceptance.md#bundled-ocr-removal--44a).

### 44B. Image-only transport

- [ ] Add `app/src/test/java/com/example/qqaihelper/ai/OpenAiImageRecognizerTest.kt` with a synthetic PNG and recorded HTTP requests. Assert a single `chat/completions` request with only extraction instruction and image content, the configured model, no schedule/profile fixture or tool schema; return a redirect and assert no request reaches the second endpoint. Assert cancellation during the response body and that non-2xx errors omit the response body. Run `:app:testDebugUnitTest --tests '*OpenAiImageRecognizerTest'` expecting missing recognizer before implementation.
- [ ] Add `app/src/main/java/com/example/qqaihelper/ai/OpenAiImageRecognizer.kt`. Expose immutable `ImageEndpoint` (validated HTTPS endpoint, model, credentials; display scheme/host/effective port without credentials), `ImagePayload(mimeType: String, bytes: ByteArray)` and `ImageRecognizer` with `suspend fun recognize(image: ImagePayload): String`. Send a user content array with `text` and `image_url` (base64 data URL), disable normal and SSL redirects, cap request/response sizes, use an overall call timeout, propagate coroutine cancellation to `Call.cancel()`, parse nonblank `choices[0].message.content`; map errors to sanitized types. Do not change text-only `LlmClient`. Remote endpoints require HTTPS; a text-only local provider is unavailable for recognition unless it exposes a supported secure adapter.
- [ ] Rerun targeted JVM tests and lint. Commit as `feat: add bounded image-only model transport`.

### 44C. Image selection, settings and review

Task 33 owns image normalization independently of the transport. Verify encoded input and output limits, decoded dimensions, malformed images, display orientation and metadata stripping on supported Android versions before wiring the fragment. Keep a decoder failure local: no network request and no fallback to another decoder, provider or tool after a failed validation. Record the verified Android support range in the acceptance evidence.

- [ ] Add `app/src/test/java/com/example/qqaihelper/ui/ImageInputFlowTest.kt` and `app/src/androidTest/java/com/example/qqaihelper/ai/ImageInputIntegrationTest.kt`. Assert no network until consent, consent uses the captured endpoint even if settings change, damaged/oversize input is rejected before upload, and cancellation or blank edit invokes no analysis. In the integration fixture use distinct raw recognition and edited strings, assert zero writes before confirmation, and assert only edited text enters a prompt containing the full effective set and confirmed profile. With the new flow absent the targeted test compile must fail.
- [ ] Add `app/src/main/java/com/example/qqaihelper/input/ImageInputController.kt` and `app/src/main/java/com/example/qqaihelper/ui/ImagePreviewDialog.kt`; wire `app/src/main/java/com/example/qqaihelper/ui/InputFragment.kt`, `app/src/main/res/layout/fragment_input.xml` and applicable strings. Use `OpenDocument` for gallery and existing FileProvider capture/controller for camera. Stage a bounded supported JPEG/PNG/WebP under private cache and decode/re-encode to strip metadata before remote send; reject malformed and oversized inputs before uploading, including excessive decoded dimensions. Keep staged state across camera-result recreation but require fresh consent across lost state; close view jobs and clean app-owned staging on failure/cancel/finish. Analysis gets only reviewed nonblank text, no image bytes or raw URI. No automatic provider fallback.
- [ ] Wire inherited vs explicit settings in the existing model/settings entry and expose a resolved immutable endpoint through `app/src/main/java/com/example/qqaihelper/data/AppGraph.kt` only after task-29's edit window. Incomplete explicit settings fail closed rather than falling back; no key is displayed. Record exact settings files in the lane before editing.
- [ ] Run targeted JVM and API 35 integration tests, then lint and assemble; commit as `feat: add consent and editable preview for image input`.

### 44D. Optional user tool and acceptance

- [ ] Wait for approved generic file-tool execution and version gates, not just tool storage. Add an Android integration exercise: pending, disabled and third-party-disabled tools never start; manually selecting an approved enabled image tool grants only the selected file via the generic staging path and returns editable text; cancellation and non-confirmation produce zero schedule writes. Include the failing run before wiring the manual entry; do not ship a sample OCR script or an automatic fallback.
- [ ] Route only manually selected authorized tools to the same image preview and existing analysis entry; reuse tool approval/recheck and temporary-file cleanup. Keep model recognition and tool choice independent. Rerun targeted Android checks and commit as `feat: preview output from approved image tools`.
- [ ] Follow [image acceptance](evidence/batch-7/image-input-acceptance.md), record versions, test counts and evidence separately for JVM, emulator, actual provider and physical device. A mock provider and APK inspection alone do not accept Task 44.
