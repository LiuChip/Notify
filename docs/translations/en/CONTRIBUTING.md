# Contributing

[README](README.md) · [Development](DEVELOPMENT.md) · [Security](SECURITY.md)

Bug reports, feature requests, documentation fixes, and code contributions are welcome.

## Start with an Issue

Search the [existing Issues](https://github.com/LiuChip/Notify/issues) before opening a new one. Use the bug or feature templates. Larger changes should state goals, non-goals, risks, and acceptance criteria.

Product requirements and priority live in the Issue. Do not commit temporary plans, device logs, screenshots, host-specific paths, or private handoff notes. Keep stable user-facing conclusions in the main documentation.

## Development checks

Use the versions and setup in [DEVELOPMENT.md](DEVELOPMENT.md). During ordinary work, run tests related to the change instead of the full suite each time.

```bash
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

When a change affects Python, tools, documents, notifications, permissions, or local models, report relevant build options, test results, whether a physical device was used, and remaining untested cases.

## Code and architecture

- Keep business logic testable without constructing the full application graph where practical.
- UI code should not construct database repositories or tool runners directly.
- Recheck permissions, parameters, and side effects in the app before executing an Agent tool.
- Bound network requests, file input, Python output, and storage use.
- Plan database migrations and failure recovery with every persistent schema change.
- Do not add duplicate repositories, model clients, or tool protocols for a single screen.

## Repository hygiene

Do not commit local configuration, signing material, API keys, model weights, SDKs, emulator images, build output, APK/AAB files, test reports, device logs, user attachments, databases, or temporary acceptance evidence.

Pull requests should state the associated Issue, change scope, test commands and results, data and permission effects, and any incomplete acceptance cases. Emulator success must not be presented as physical-device success.
