# Security policy

[README](README.md) · [Development](DEVELOPMENT.md) · [Contributing](CONTRIBUTING.md)

## 1. Report a security issue

Do not publish any of the following in public Issues, pull requests, screenshots, or logs:

- API keys, access tokens, or signing information.
- Real notifications, chat records, attachments, or personal schedules.
- Directly exploitable requests, paths, or scripts.
- Complete reproduction details for an unpatched vulnerability.

Prefer GitHub [private vulnerability reporting](https://github.com/LiuChip/Notify/security/advisories/new). If that entry point is unavailable, first contact the project maintainers through a private channel visible to them. Keep public descriptions limited to sanitized observations.

Reports should include:

1. The affected version or commit.
2. The Android version, device or emulator information, and necessary build parameters.
3. Minimal reproduction steps.
4. The impact and possible ways to exploit the issue.
5. Logs or screenshots that contain no keys or personal data.

## 2. Data and credential boundaries

- API endpoints, keys, filtering rules, and user data should remain on the device.
- Never put keys in Kotlin source, resources, test fixtures, Issues, pull requests, or commit messages.
- Do not write complete model requests, attachment bodies, notification content, or tool workspaces to public logs.
- Exported ZIP files, debug logs, and tool output may contain sensitive information. Handle them as private files.
- Before sharing physical-device acceptance materials, remove accounts, notifications, file paths, device identifiers, and timeline information.

Text and image model API keys are encrypted with an AES key in Android Keystore and stored in private app preferences. AES-GCM verifies the purpose of each key and its associated endpoint. Schedule backups do not include these credentials. Endpoint and model names remain in clear text locally, so do not put credentials in URLs. An audio-service key is used only for its current request.

After an upgrade, the app attempts to migrate old credentials on startup. It first verifies that the ciphertext can be decrypted, then replaces the plaintext with one preferences write. If the keystore is unavailable, the old configuration is kept and migration is retried on a later startup. If existing ciphertext cannot be read, the app does not fall back to old plaintext. Unlock the device and re-enter the key if necessary. Credentials must be configured again after changing devices, reinstalling, or changing the application ID.

Model settings do not fill in a saved key. When the protocol, host, and port stay the same, the key field may be left blank to reuse the saved key. Enter the key again when changing the endpoint. To clear a credential, select removal in text-model settings and save, or switch an independent image model back to inheritance.

## 3. Permissions and high-risk capabilities

The app may request notification access, network access, microphone, calendar, exact-alarm, foreground-service, overlay, boot-start, and installed-app query capabilities. Permissions must:

- Be requested when the user starts the related feature.
- Be checked again before every sensitive operation.
- Have their purpose and the impact of disabling them explained in Settings.
- Never be bypassed because of model-generated text or a hidden entry point.

Android system permissions, app switches, Agent-tool permissions, and third-party script review are checked separately. After a notification enters the processing queue, the app rechecks system listener authorization, the app switch, time window, and source rules before each model-analysis attempt. The Agent rechecks the relevant permission when it presents a tool, dispatches a call, and receives user confirmation. Document tools also recheck enabled status and supported file types before execution. Third-party scripts require an approval record and an enabled global switch.

A refusal applies for the current turn. After a user refuses a file read, the same file cannot be read through a terminal, Python, or document tool in that turn. After a user refuses a tool-package submission, the app cannot retry it through another submission route in that turn. Revoking permission blocks subsequent operations, but cannot recall data already sent to a remote service.

## 4. Network security

- Use HTTPS by default.
- Do not use an untrusted API provider in production.
- Do not print complete URLs, Authorization headers, or request bodies in public logs.
- Limit any cleartext HTTP exception needed for local development to an explicit local address and debug scenario.
- Do not write a user key to the repository or test reports during endpoint connection tests.

Release cloud-model requests, model discovery, and connection tests require HTTPS and do not follow redirects automatically. The system network security configuration keeps a loopback exception for the built-in model's `127.0.0.1` HTTP service. Debug builds also allow a local test service at `127.0.0.1` or `localhost`. Use synthetic data only. Network security configuration constrains clients that follow it and does not isolate third-party scripts.

Log writing and sharing filter common credential fields and URLs. Exceptions record only their type. Sharing creates a separate snapshot containing at most the latest 2,000 lines. Redaction cannot identify every kind of personal information, so review the snapshot before sharing.

## 5. Tools, Python, and files

- User-imported tool packages must be reviewed before they can be enabled.
- Tools run with app permissions. Review is not an operating-system sandbox.
- Do not mistake arbitrary paths, a root shell, full Bash, or Termux for default app capabilities.
- Python, pip, file reading, and document parsing need time, size, output, and disk limits.
- Pass files and images through app-managed attachments or workspaces. Do not let a model freely access paths on the phone.
- Tool output and dependency packages may contain malicious content. Review their origin and manifest before running them.

## 6. Dependencies and releases

- Pin third-party dependencies and retain their corresponding licenses.
- Before release, inspect APK/AAB files for keys, test data, device logs, and unnecessary debug files.
- Local-model weights, Android SDKs, emulator images, Docker images, and build caches do not belong in Git.
- If a dependency, model, or build tool has a security issue, record the remediation conclusion in an Issue or pull request. Do not upload raw logs containing sensitive environment information.

## 7. Support scope

Security fixes prioritize the currently maintained branch and the latest release. Older versions may not receive separate fixes. Users should upgrade when possible and recheck permissions, endpoints, and tool-package status.
