# Security policy

[README](README.md) · [Development](DEVELOPMENT.md) · [Contributing](CONTRIBUTING.md)

## Report a vulnerability

Do not publish API keys, access tokens, signing details, real notifications, conversations, attachments, schedules, directly exploitable scripts, or complete reproduction steps in public Issues, pull requests, screenshots, or logs.

Use [GitHub private vulnerability reporting](https://github.com/LiuChip/Notify/security/advisories/new). If it is unavailable, contact the maintainer privately and keep public descriptions sanitized.

Include the affected version or commit, Android version, minimum reproduction steps, impact, and sanitized logs. Do not include credentials or personal data.

## Data and credentials

- API keys, endpoint secrets, filters, and user data should remain on the device.
- Never place credentials in source code, resources, test fixtures, Issues, pull requests, or commit messages.
- Backups, logs, model requests, attachments, and tool workspaces may contain sensitive information.
- Review screenshots and logs for accounts, notifications, local paths, device identifiers, and timelines before sharing.

Text and image model keys are encrypted with an Android Keystore AES key and stored in private app preferences. Schedule backups do not include those credentials. Endpoint and model names are still stored locally in clear text, so do not put credentials in URLs. Credentials must be configured again after reinstalling or changing application identity.

## Permissions and tools

Ask for Android permissions when a user starts the related feature and check them again before sensitive operations. Android permissions, app settings, Agent-tool permissions, and third-party tool review are separate controls.

Third-party tools execute with application permissions. Review and approval do not create an operating-system sandbox. Bound Python, package installation, file access, document processing, execution time, output size, and disk use.

## Network and release

Release cloud-model requests use HTTPS and do not follow redirects automatically. Debug HTTP exceptions are limited to local loopback testing. Never log complete authorization headers, request bodies, private endpoints, or user content.

Before release, inspect APK/AAB contents for credentials, test data, device logs, and unnecessary debug files. Keep model weights, SDKs, emulator images, and build caches out of Git. Report untested security cases explicitly.
