# Batch 7 image input acceptance

Pending implementation and verification. Use synthetic images without personal details; never attach provider credentials or raw sensitive responses to evidence.

- [ ] Camera and gallery on a physical Android device: successful selection, cancellation, rotation and return, malformed and oversized input, and private temporary-file cleanup. Record device and Android version.
- [ ] Recorded transport: no request before consent, destination matches consent, no redirect, both inherited and explicitly configured image models. Recognition payload has the selected image and extraction instruction only; no schedule, profile, or tool calls. Verify provider errors and cancellation do not fall back or write.
- [ ] Actual supported vision provider with a non-sensitive fixture: record provider, model, date and test outcome. Confirm the preview exposes uncertainty and can be edited; do not treat a recorded transport as live verification.
- [ ] SQLite integration: zero writes before confirmation or after cancel. The final prompt contains edited text, all effective items and confirmed profile; it does not contain raw image bytes or URI.
- [ ] Tool mode: pending, disabled or blocked third-party tool never runs. Manually run one approved enabled tool on one explicitly selected file; review/edit output, then confirm. Cancel without writes. No app-bundled OCR tool or automatic fallback.
- [ ] Default APK: inspect asset and native entries and check source/dependencies for bundled OCR code, model weights or engine. Generic camera and preview functionality must still work.
