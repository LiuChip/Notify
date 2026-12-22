# Contributing

[README](README.md) · [Development](DEVELOPMENT.md) · [Security](SECURITY.md)

Thank you for your interest in `Notify`. Bug reports, feature requests, documentation improvements, and code contributions are welcome.

## 1. Start with an Issue

Before submitting code, search the existing [Issues](https://github.com/LiuChip/Notify/issues):

- Use the Bug template for bug reports.
- Use the Feature template for feature requests.
- Open an Issue before a larger refactor and state its goals, non-goals, risks, and acceptance criteria.
- Do not commit one-off implementation plans, device acceptance notes, or temporary debug logs.
- If a plan contains information useful to users, distill only its stable conclusions into `README.md`, `SECURITY.md`, or `CHANGELOG.md`.

GitHub Issues define product requirements and priorities.

## 2. Development environment

Use Android Studio or an equivalent Android toolchain. See [DEVELOPMENT.md](DEVELOPMENT.md) for the exact JDK, Android SDK, NDK, and CMake versions and for clean-machine build steps. Phones and emulators are for acceptance checks. Do not copy device data, ADB logs, or emulator images into the repository.

Do not commit `local.properties`, signing files, API keys, model keys, user data, or logs containing sensitive information. Release signing must use untracked local configuration or CI secrets.

## 3. Common checks

```bash
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

Run targeted tests for the scope of a change during ordinary development. A full regression run is not required for every change. See [docs/ACCEPTANCE-MATRIX.md](../../../docs/ACCEPTANCE-MATRIX.md) for acceptance levels and release gates.

See [DEVELOPMENT.md](DEVELOPMENT.md) for Release build and signing constraints. Do not treat an artifact as a distributable formal package when signing configuration is missing.

For changes to local models, Python, document parsing, tool packages, or notification background processing, also state in the Issue or pull request:

- Build parameters used.
- Whether an additional local payload was required.
- JVM and device test results.
- Whether physical-device acceptance was performed.
- Risks that remain untested.

## 4. Code and architecture requirements

- Follow the official Kotlin style and prefer logic that can be tested as a unit.
- UI code should not directly own database or tool-execution details.
- The app must recheck permissions, parameters, and side effects before executing Agent tools. Do not trust a model's textual claim that an operation succeeded.
- Bound network requests, file input, Python output, and logs by size, time, and lifecycle.
- For every new persistent field, consider migrations, old-data compatibility, and failure rollback.
- Do not duplicate a repository, LLM client, or tool protocol to fix a single-screen issue.
- Do not put keys, endpoints, device paths, or other secrets in system prompts.

## 5. Documentation and repository hygiene

The repository should contain stable, reusable public documentation:

- `README.md` covers scope, usage, migration, and builds and indexes languages and project documents.
- When updating a primary document, check its four translations in [`docs/translations/`](../README.md) and keep them in sync.
- `SECURITY.md` for security boundaries and vulnerability reporting.
- `CONTRIBUTING.md` for collaboration rules.
- `DEVELOPMENT.md` for development-machine setup and builds.
- `CHANGELOG.md` for user-facing version changes.
- `docs/ACCEPTANCE-MATRIX.md` for host, emulator, physical-device, and release acceptance requirements.
- License, code of conduct, and Issue/pull request templates.

Do not commit the following:

- Android SDK/NDK, emulator images, Docker images, or Gradle caches.
- `build/`, `.cxx/`, `.externalNativeBuild/`, APK/AAB files, test reports, or temporary screenshots.
- ADB/Logcat output, real device information, user attachments, or complete API request bodies.
- Host-specific absolute paths, one-off handoff documents, obsolete plans, batch acceptance evidence, or personal work notes.

For local cleanup, prefer Android Studio/SDK Manager, Docker's own cleanup functions, or the system recycle bin. Do not put personal paths or device data touched by a cleanup action in documentation or commit messages.

## 6. Commits and pull requests

Commit messages should describe the result rather than the process. For example:

```text
fix(agent): persist tool result before rendering final answer
docs: clarify local build artifacts and security boundaries
refactor(schedule): introduce unified organized item model
```

A pull request must include at least:

- The purpose of the change and its related Issue.
- Scope and known non-goals.
- Test commands and results.
- Effects on data, permissions, network use, and compatibility.
- Any acceptance items that remain incomplete. Do not present an emulator pass as a physical-device pass.

## 7. Security issues

Do not publish API keys, personal data, or exploitable details in public Issues, pull requests, or logs. Follow the reporting process in [SECURITY.md](SECURITY.md).
