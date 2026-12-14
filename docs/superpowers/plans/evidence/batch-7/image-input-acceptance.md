# Batch 7 image input acceptance

The [Android 17 run](device-acceptance.md) covered generated JPEG capture and restoration, snapshot ownership, cancellation, size and format rejection, and late confirmation after refusal. Live provider and physical-device acceptance are pending. Use synthetic images without personal details; never attach provider credentials or raw sensitive responses to evidence.

## Bundled OCR removal — 44A

Commit `69c21ca` removes the former OCR script and app-specific preview code. The baseline APK check reported `assets/tools/image_ocr.py`; the rebuilt default debug APK passed `python3 tools/check_no_bundled_ocr.py app/build/outputs/apk/debug/app-debug.apk`. Verified APK SHA-256: `5106fd25d4f6600e8d1dfc32b90efacc14b985d7a46cb25b77189efbd70fc1d3`. The owner ran `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug`: 297 JVM tests, zero failures or skips, including four camera store/controller tests. This evidence does not establish physical camera/gallery behavior or a working vision provider. Commit `493cf12` adds checked-in fixtures for top-level APK member names, including former OCR bytecode in `__pycache__`; both the three fixture tests and the local default APK scan passed. This is not a recursive scan of optional runtime archives.

## Image transport and gallery snapshot — isolated JVM checks

- `ceb3fce`: test-only compilation failed on the missing `OpenAiImageRecognizer` and `ImageEndpoint`; the same source with the transport compiled and passed 12 tests in an isolated JDK 17 / Robolectric API 35 runner. The TLS loopback tests cover the outgoing payload, redirects, bounded responses, timeouts, and cancellation after response headers while the body is delayed. A separate interceptor-based first-read diagnostic timed out waiting for its test signal; it is not part of this passing suite. Gradle/Lint, the production UI path, and a live provider were not exercised in this check.
- `d2ef462`: all seven gallery snapshot JVM tests failed with the placeholder and passed with the implementation. They cover bounded copying, one source open/close, and cleanup on errors or cancellation. The Android picker, provider behavior and UI file ownership were not exercised in this check.

- `aaf3363`: test-only compilation failed on the missing `ImageModelSettings`; the independent Robolectric API 35 runner passed all nine resolver tests against the implemented settings and checked-in transport. This verifies preference resolution, not the Android settings entry point or backup/restore on device.

- `3593f4d`: the standalone controller suite passed eight JVM tests. In the regression variant that consumed rejected submissions, one test failed: a busy analysis path must leave the same preview available for retry. The controller result is not yet a check of fragment or ViewModel wiring.

- `a31a0aa`: 26 isolated Robolectric tests passed across API 26, 27, 28 and 35. They cover corrupt JPEG/PNG/WebP, orientation and metadata, and the 8 MiB boundary. API 26/27 checks verify that the vision preparer rejects before reading input; they do not validate Android 8 decoding. The app's minimum SDK is unchanged. Platform decoding and UI behavior still need device checks.

- `181b131`, `b7548d1`, `1586a0c`: project regression passed 375 JVM tests without failures, errors or skips, plus Lint and the default Debug APK build. The gallery UI tests exercise the snapshot, consent and editable-preview bridge, not the physical Android picker. The settings tests cover the dialog and confirm that SQLite ZIP backup and restore do not export or overwrite the vision settings. Text admission keeps the preview available if analysis is busy.

- `560a145` and `7c22b0d`: 378 JVM tests passed with no failures or skips, including three camera tests; Lint and the default Debug APK build passed. The packaged device candidate also passed the APK OCR-entry scan. Camera tests use a simulated activity result and do not establish physical camera or live provider behavior. The vision path requires Android 9+; the app itself still installs on Android 8.

## Remaining image-path checks

- [ ] Camera and gallery on a physical Android device: successful selection, cancellation, rotation and return, malformed and oversized input, and private temporary-file cleanup. Record device and Android version.
- [ ] Recorded transport: no request before consent; after consent, the actual request uses the displayed HTTPS destination and the selected image snapshot even if settings or a gallery provider's contents change. Exercise both inherited and explicitly configured image models. Verify no redirect and no schedule, profile, or tool calls in the recognition payload. Provider errors and cancellation must not fall back or write.
- [ ] Review lifecycle: a replaced image or destroyed view invalidates earlier consent and preview controls. A late result cannot replace the current preview. Blank edits or a busy analysis path must not silently consume a valid preview; submission requires a separate confirmation.
- [ ] Actual supported vision provider with a non-sensitive fixture: record provider, model, date and test outcome. Confirm the preview exposes uncertainty and can be edited; do not treat a recorded transport as live verification.
- [ ] SQLite integration: zero writes before confirmation or after cancel. The final prompt contains edited text, all effective items and confirmed profile; it does not contain raw image bytes or URI.
- [ ] Tool mode: pending, disabled or blocked third-party tool never runs. Manually run one approved enabled tool on one explicitly selected file; review/edit output, then confirm. Cancel without writes. No app-bundled OCR tool or automatic fallback.
- [ ] Default APK: inspect asset and native entries and check source/dependencies for bundled OCR code, model weights or engine. Generic camera and preview functionality must still work.
