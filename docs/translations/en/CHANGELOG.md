# Changelog

This log groups notable changes by [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) categories. The following rules govern version numbers.

- The first two components identify the release series, currently `1.1`. The third counts development batches from 1 in each series.
- Rebuilding the same batch keeps its version. Batch 10 is `1.1.10`, and the next batch is `1.1.11`.

## [1.1.10]

- When the schedule is empty, Today offers a dismissible Quick start shortcut. Quick start is always available in Settings.
- Under About in Settings, check for stable GitHub releases or open the project repository in your browser with Source code.
- Improved the contrast of the add button next to the group filters in both light and dark modes.
- The artwork inside the launcher icon is about 10% smaller. The system icon mask and notification icons are unchanged.

## [1.1.9]

- The redesigned bottom navigation has four tabs for Schedule, Chat, Tools, and Settings. Today is now a filter in Schedule.
- In Chat, the clock at the top left opens history. At the top right, + starts a new chat and the pencil edits the title. Custom titles persist across messages.

## [1.0]

Notify’s first official release has `versionName` `1.0` and Android `versionCode` `10`. Increase the integer `versionCode` for each subsequent upgrade.

### Today, Schedule, and data migration

- Today groups unfinished plans, a preview of tomorrow, and earlier overdue tasks. Evening and weekly reviews count tasks and events for today and the last seven days using local dates.
- Schedule includes drafts, search, and date range filters. In both tabs you can open details, check off tasks, and undo deletions. You can also restore items from the recycle bin later.
- The app ID changed from `com.example.qqaihelper` to `com.github.liuchip.notify`. Preview and merge a backup, then verify data and reminders before removing the old app. For older builds without export or a Debug build with the same app ID and a different signature, first read [section 8 of the development guide](DEVELOPMENT.md).
- Added **Settings → Import legacy memos**. Prefer `memo_list.txt` and keep old ZIP archives private because they may contain keys.

### Model capabilities and request limits

- Catalog declarations and manual overrides are stored separately. Notify warns before sending if a required capability is explicitly unavailable. When a context limit is set, Notify reserves output space and trims whole turns from history. Estimates are excluded from usage statistics.

### Security

- Android Keystore protects text and image model keys. Existing keys migrate only during an in-place update with the same app ID and a compatible signature. Re-enter keys when migrating between apps or changing endpoints. Settings hides saved keys.
- Release cloud APIs accept HTTPS only. Local model services remain supported. Log sharing is more restricted, and URLs and common sensitive fields are filtered.
- Authorization is rechecked before notification retries, tool execution, and actions after user confirmation. After a user refuses a file read or tool-package submission, the same conversation turn cannot retry through another entry point.

### Fixed

- Notification analysis no longer sends a repeated model request when only time has passed. It still rechecks context when a deadline is crossed or related data changes.
- Read expanded text, multiple messages, and available sender information from Android system notifications.
- Overdue incomplete tasks remain findable in schedules, search, and AI organization. During upgrade, restore overdue tasks that an older version automatically archived while preserving manual archive decisions.

### Removed

- Removed LAN Webhook message receiving and its settings. On startup, the app clears old switches, ports, and tokens. The local model service continues to listen only on the local loopback address.

### Documentation and repository hygiene

- Updated the product name to Notify in local-model module descriptions and build scripts, and documented the compatibility purpose of old public-storage paths.
- `README.md` includes a language index, feature overview, and migration instructions. The main documents are available in English, Japanese, Korean, and Spanish. Track requirements and progress in [GitHub Issues](https://github.com/LiuChip/Notify/issues).
- Corrected `SECURITY.md` with vulnerability reporting and security boundaries for API keys, attachments, tool packages, Python, networking, and releases. Removed the contribution-guide text that had been copied into the file by mistake.
- Expanded `CONTRIBUTING.md` to clarify the roles of Issues/pull requests and long-lived documentation, and to document that Android SDKs, emulators, Docker, Gradle caches, ADB logs, and build artifacts must not be committed.
- Removed historical plans, batch acceptance evidence, device screenshots, handoff notes, and one-off Agent audit documents. Detailed implementation tasks belong in GitHub Issues or pull requests. Only stable conclusions belong in public documentation.
- Added `tools/README.md` with descriptions of current source checks and build-support tools. Experimental build and physical-device material is no longer maintained as public project documentation.
- Expanded `.gitignore` coverage for Android, Gradle, and native build directories, APK/AAB files, logs, and local acceptance material.

### Fixed

- **Reviewing long tool scripts** — Tool descriptions and source panels can scroll. The review checkbox and reject/approve buttons are no longer pushed out of the dialog.
- **Chat request URLs** — When a version root such as `/v1` is saved, message and schedule-analysis requests append `/chat/completions` automatically without requiring the setting to be saved again. A complete URL is not appended twice. Schedule failures now distinguish configuration, network, HTTP status, and response-format errors instead of incorrectly reporting that analysis completed.
- **Chinese dates and manual creation** — Parse Chinese numerals in phrases such as “meeting tomorrow at five in the afternoon.” Reduce unintended schedule analysis when a message only mentions a date or activity. Keep save buttons and validation messages at the bottom of create and edit forms so they do not scroll off-screen.

### Added

- **Runtime pip installation for tool packages** — AI can request pure-Python wheels and transitive dependencies from PyPI, with confirmation for each request, for use by reviewed tools. “Tools → Python dependency management” supports manual installation, version viewing, and clearing. Version constraints, failure rollback, and a controlled `pip install` terminal command are supported. This requires rebuilding an ARM64 interpreter package with pip and does not support native extensions or source builds.
- **AI chat tool permissions** — Added schedule queries and updates or deletions after confirmation. Supports session workspaces, creating and importing ZIP tool packages, running them after review, submitting new versions, restricted Python calculations, offline dependency checks, and a read-only terminal. All permissions except schedule creation are off by default. Running Python requires an interpreter packaged at build time.
- **Native tool calls in AI chat** — The model chooses `create_schedule` instead of the app predicting calls from keywords. Supports specific times, single-day all-day events, and multi-day events. The app validates and saves the event, then returns the actual result with `tool_call_id`. The new-schedule permission can be turned off in the Tools page. Expand “Model process” to inspect calls and execution results.
- **➕ Visible schedule creation** — The Schedule page’s top-right “New” action now creates a visible schedule item instead of an invisible empty event container. The item appears in the list after saving, and past times are rejected.
- **🧭 Five-tab main interface** — Today, Schedule with the draft inbox on that page, AI Chat, Tools, and Settings. The bottom navigation uses consistent line icons.
- **💬 Dedicated AI chat page** — Stores multi-turn conversations and supports model switching, sending messages, long-press editing and regeneration, and retracting dependent later turns. Thinking status, context, file reads, and other process details can be collapsed. Full chain-of-thought text is not forced into view.
- **📎 Text-file attachments in chat** — After the user selects a file, common text files up to 512 KiB can be read and previewed before the request. The file name and content are stored in the local conversation.
- **🔎 Cloud model management** — Test the current API endpoint and automatically retrieve, search, and group models through an OpenAI-compatible `/models` API. Endpoints and keys are not embedded in source, resources, or tests.
- **🔐 Permission-management entry point** — Users can request notification, microphone, and calendar runtime permissions, and open Android settings for notification access, exact alarms, and overlay permission.
- **🗑️ Direct tool deletion** — Users can delete installed tool packages and their associated versions from the tool catalog without enabling Agent execution permission. Built-in tools remain protected.

### Changed

- Unified adaptive launcher icons on Android 8 and later with legacy system bitmaps around the same Material 3 message-card design.
- Aligned local-model settings and diagnostic logs with Material 3 color roles and shared card styling, including system light and dark themes.
- Measure text-model connection, first output, subsequent idle time, and total request time separately. Start the idle timer after receiving a reasoning, answer, or tool-call chunk. Do not treat a partial answer as complete if the model disconnects or reports incomplete generation.
- Measure chat request size in actual UTF-8 bytes. When over budget, remove the oldest complete history turns while retaining the current question and this turn’s tool calls and results. If the request remains too large, ask the user to shorten the input.
- After changing the model endpoint or clearing a key, notification filtering, schedule analysis, and tool learning use the new configuration on the next request.

- **🎙️ Audio input and local Whisper** — Supports on-demand microphone permission, private temporary recordings, WAV/M4A selection, an offline Whisper base model verified with SHA-256, and cloud transcription after explicit consent. All results are previewed first.
- **📄 Production PDF/XLSX parsers** — Fixed-version pure-Python dependencies are packaged, verified, and extracted to a private directory. Known document formats no longer fall back to generative script learning.
- **🖼️ Image-input security boundaries** — Show the service destination before image recognition. Recognition does not inject data into schedule or profile context. Reviewed image tools must be explicitly selected by the user, and their output is still previewed.
- **🔐 Unified local/cloud analysis path** — Both model providers share `LlmClient` and `AnalysisCoordinator`. Context includes all effective schedules and confirmed profiles. Removed the old three-level mode preference.

- The app refreshes `models.json` from configured remote sources and caches it for six hours. Offline, it uses the cache or the built-in catalog.
- The repository catalog lists Qwen2.5 0.5B, 1.5B and 3B, Qwen3 0.6B, MiniCPM4 0.5B, and DeepSeek-R1 1.5B. Downloads and installations must fit the app’s total 300 MB budget.
- **❓ Model selection guide** — Added a “How do I choose?” button to the download dialog, with recommendations based on phone memory, model descriptions, and first-use guidance.

### Security and privacy

- Recording starts only after an explicit user action and `RECORD_AUDIO` permission. Confirm the destination again before uploading audio for cloud transcription. Model files are accepted only with a fixed SHA-256 checksum.
- Updated the README to distinguish human-approval boundaries for offline processing, cloud transcription, image recognition, document parsing, and user-generated tools.

### Changed

- **🔧 Configurable JNI prompt templates** — `llm_jni.cpp` no longer hardcodes the Qwen format. It reads optional fields from plugin `config.json`:
  - `prompt_template`, including a system prompt with `{system}` and `{user}` placeholders.
  - `prompt_template_no_system`, without a system prompt and with a `{user}` placeholder.
  - `eos_token`, the end marker, defaulting to `<|im_end|>`.
  - If these fields are absent, the implementation falls back to the Qwen2.5 ChatML format for full compatibility with old plugins. Models with different conversation formats, such as DeepSeek’s `<｜User｜>`, can declare a template in the plugin.

### Fixed

- **🧠 Reasoning-model token-budget overflow (DeepSeek-R1 / Qwen3)** — The default `maxTokens` value of 512 could be consumed by reasoning, truncating the final answer. Reasoning text also was not stripped from output. Added `stripThinking()` in JNI to remove `thinking…` content. Raised the default `maxTokens` from 512 to **2048** and the maximum from 4096 to **8192**.

### Documentation and attribution

- This release contains substantial independent modifications to the original project. Original-project copyright notices and third-party license notices are retained. These modifications do not imply that upstream authors or projects reviewed, sponsored, or endorsed this project.

---

> Notify’s first formal release. Historical version records inherited from the old project remain in Git history.
