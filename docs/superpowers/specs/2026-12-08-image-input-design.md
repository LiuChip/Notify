# Image input: multimodal recognition with optional user tools

This replaces Batch 7 Task 44's built-in OCR requirement. Keep camera capture, gallery selection and a shared editable text preview. Remove OCR-specific code, scripts, dependencies, assets, strings and tests from the application; do not remove generic capture, preview or tool infrastructure.

## Default: multimodal recognition

Use the existing model configuration by default. Allow an explicit image-model configuration that does not alter text analysis. A provider must support image input through a supported adapter; there is no automatic routing to another provider. Before network transmission, show the selected provider destination and request consent for this image; bind the request to that same destination and reject redirects. Image recognition receives only the chosen image and an extraction instruction, not the schedule or profile. Extract date, time, place, title and relevant source text where visible; preserve uncertainty without inventing missing details. Never log image bytes, credentials or provider response bodies.

After recognition, show the result as editable text. Only a separate confirmation of nonblank reviewed text invokes the existing analysis coordinator, which adds the complete effective schedule and confirmed profile as usual. Recognition itself cannot mutate schedule data or invoke Agent tools. When no compatible model is configured or a request fails, explain the error and offer configuration or manual selection of an already enabled image tool. Never silently retry with a different provider or tool.

## Optional: user-authored image tools

Users can request an OCR tool from the Agent or import one through the existing tool workflow. Creation or import never executes the script. It remains disabled until reviewed and enabled; use the existing third-party tool controls. The user manually selects the enabled tool and the image it may read. Pass the selected image through the generic file-tool contract, show the tool’s text in the same editable preview, and require the same separate analysis confirmation. The app ships no OCR engine, weights, packages or built-in OCR tool. This optional route depends on the approved tool execution and versioning gates in Batch 6; it is not an implicit fallback for recognition.

## Verification

- Exercise real camera and gallery routes with synthetic image fixtures; test cancellation, malformed input, supported image-size limits, timeouts and cleanup of app-owned temporary files.
- With a recorded transport, verify inherited and explicit configurations, no request before consent, matching advertised and actual destination, no redirect, and no schedule or profile in the recognition payload. Confirm one supported real provider with a non-sensitive fixture before claiming live-provider acceptance.
- With real SQLite, verify no schedule changes before preview confirmation, cancellation without writes, and the final prompt containing the edited text and the full effective schedule plus confirmed profile.
- Verify pending or disabled image tools do not execute; an explicitly selected approved and enabled tool can return a preview, but cannot bypass confirmation. Verify absence of the former OCR-specific assets and dependencies from the default APK.
