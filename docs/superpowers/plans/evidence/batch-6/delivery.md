# Batch 6 host delivery checkpoint (Tasks 38–42)

**Device update (2026-12-14).** The [Android 17 device report](../batch-7/device-acceptance.md) records 284 passing instrumented tests, including QA CPython and offline Whisper. It supersedes the earlier device availability statements below. Real provider and release acceptance remain open.

## Historical host checkpoint

**Status:** Host implementation/test checkpoint; not final acceptance. Current source self-review is documented in `../batch-7/host-review.md`; it is not independent sign-off. Connected instrumentation, physical-device execution, and real-provider validation remain open.

## Implemented in the current continuation worktree

- Unknown file selection can inspect only content type and display name. For an unhandled safe extension, the learning dialog submits only the normalized extension and the user's short description; file contents, URI, and path are not sent to the model.
- The learning agent uses a 90-second request timeout, strict bounded JSON decoding, rechecks the third-party opt-in after the model response, stores generated source under an app-assigned private path as `pending`, and has no execution or approval capability.
- The generic document adapter accepts a validated custom extension. `AppGraph.documentAdapter(extension)` routes through the normal-only tool router and uses the original extension for the staged input filename. The user-facing picker routes an approved custom-format tool to a Markdown preview; an unknown format with no active tool starts the learning flow.
- New pending tools require the source-review repository boundary. Generic status mutation cannot activate or reject them. Approval/rejection record audit data; approval is bound to a source snapshot and never executes the source. The tools UI displays the complete source and requires explicit user acknowledgement.
- The active prompt catalog has configurable capacity (default 50); entries evicted from the prompt view remain in the database and on disk.
- Stale third-party tools of custom extensions can be relearned. Built-in tools are explicitly excluded. Relearning creates a linked pending replacement and preserves the predecessor source.
- `ToolLearningEndToEndTest` covers opt-in rejection, pending routing denial, rejection with source retained, re-proposal, explicit approval, argv-based parser invocation, Markdown preview, unified analysis, stale transition, custom-extension relearning, and replacement approval.

## Verification evidence

- Earlier batch checkpoint: `:app:testDebugUnitTest` **486 tests, 0 failures, 0 errors, 0 skipped**. Latest integrated clean gate across Tasks 38–47: **509 tests, 0 failures, 0 errors, 0 skipped** (see `../batch-7/delivery.md`).
- `:app:lintDebug`: passed.
- `:app:assembleDebug`: passed; APK asset verifier confirms debug document fixtures are present and organizer runtime is preserved.
- `:app:assembleRelease`: passed; APK asset verifier confirms document fixtures are excluded and organizer runtime is preserved. Output is unsigned and is not a release-signing or device-install result.
- `:app:compileDebugAndroidTestKotlin`: passed. This compiles instrumentation but does not run it.
- `git diff --check`: passed at checkpoint.
- PDF/XLSX Python converter unit tests: **10 passed** using a worktree-local `.tooling/python-tests` venv with pinned pypdf 7.1.0, openpyxl 3.1.5, et_xmlfile 2.0.0 and defusedxml 0.7.1. The system interpreter had pypdf 6.10.2 and initially exposed an unsupported constructor keyword; rerunning with the repo's intended pypdf pin passed all tests. These host tests do not prove Android package dependency availability.
- `adb devices -l`: no connected devices. No physical-device, real Python-runtime, or real model-provider result is claimed.
- A Tasks 38–42 source/specification self-review is documented in `../batch-7/host-review.md`; it is not an independent review sign-off.

APK SHA-256 at this checkpoint:

- Debug: `66e7536d8a7e69a13b758d607ee48c75ffad5138430823d101fa2490d97b8ee7`
- Release unsigned: `07f77d9d7822cbd0ba9a77af3d6f2cecc9b7b9eec6970732d27138db940afde3`

These hashes identify the locally built APKs only; they do not certify installation, signature, runtime dependency availability, or real sample conversion.

## Still open

1. An independent reviewer sign-off for Tasks 38–47 remains a separate host-doable quality task; the current review is a maintainer self-review only.
2. Connected Android instrumentation and the required physical-device scenarios, including checking file mtime before approval and exercising the real runtime/model configuration.
3. Real provider validation and the real Android Python/Whisper/media stack remain unproven; no host APK/test result substitutes for them.
