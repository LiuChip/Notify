# Parallel acceptance and delivery

Release gate: only complete, accepted batches are pushed to the fork. For each accepted batch, record its evidence, check the exact remote SHA after pushing, and do not include unrelated incomplete work in a batch delivery. README and affected final user/build/test/release documentation comes last.

| Workstream | Run now | Integration / acceptance gate |
| --- | --- | --- |
| Batch 3 — Kotlin bridge (lead) | Define private request-file transport and strict result handling; connect confirmation to the Python writer without exposing it as a model tool. | Persist undo authorization before invoking the writer; reconcile SQLite state on lost replies. Test with the production runtime. |
| Batch 3 — Python undo (task-19) | Implement snapshot/token checks, atomic restore and reminder recovery independently of Android. | Review against commit metadata; combine with the bridge. Run one mixed proposal through cancellation, confirmation, and undo. |
| Batch 3 — commit review | Independently check atomicity, stale snapshots, and inverse compatibility. | Resolve findings before switching the production path. |
| Batch 4 — notification rules and profiles | Inspect and test independent slices now; task-20 owns malformed URL containment. Separate the profile follow-up from HTTP client work. | Cover production callers and verify real notification delivery on a physical device. No dependency on batch 3 for these checks. |
| Batch 5 — runtime and document tools | Review source/packaging evidence and run host fixtures independently. | Package the pinned runtime reproducibly and verify the configured artifact on Android. Coordinate device work with batch 3 because it uses the same runtime. |
| Batch 6 — tool management | Review isolated pending-replacement logic and approval boundaries independently. | Integrate approval/UI and verify real sample execution once the runtime contract is stable. |
| Batch 7 — multimodal | Review offline OCR, audio confirmation, and document converter slices independently. | Package Android OCR and verify camera/gallery on device; run live audio only with an explicitly configured provider. |

Use a new independent agent for each review or non-overlapping change. Restrict each implementation to its board write scope; the lead serializes Gradle, Docker and emulator work to avoid races and memory pressure, and shuts down its processes when done. If a shared interface changes, notify its consumers and rerun their affected acceptance checks before integrating. A host test, a mock integration, or a read-only review does not certify a physical-device criterion.

## Batch 3 checkpoint — 2026-12-07

- `b45e52f`: organizer apply/undo writes reminder state and recovery work in the same SQLite transaction. Python organizer suite: 89 passed. Kotlin transaction store on the Android 15 emulator: three intended regression failures before the fix, 25 passed afterward.
- `b0471d6`: `AppGraph` uses the packaged Python writers for explicit confirmation and undo. The fixed-clock regression first showed Kotlin’s real timestamp instead of the injected timestamp. With the experimental ARM64 Termux payload, all 19 organizer integration tests passed on API 35, with no failures, errors or skips. This uses a scripted model, not a live provider or a physical device.
- Default build after `8aea67e` and the writer integration: 305 JVM tests passed, `lintDebug` and `assembleDebug` succeeded. The managed emulator was stopped.
- `40199d8` exercises a staged event reference across create and attach, checking unchanged preview state, both persisted operations, and exact item restoration after undo. `ee25888` also tests undoing a Kotlin-written transaction using packaged Python after creating a fresh AppGraph. Both runs passed all 19 API 35 ARM64 organizer tests with zero failures, errors or skips; the latter also passed `lintDebug`. The emulator was stopped.
- `58d4219` blocks back/outside dismissal during confirmed apply and undo. Included in the packaged build and lint run above; no dedicated UI interaction test yet.
- Independent writer review found no partial-write risk and identified the dialog dismissal issue fixed above. Still open: fault-injected reply-loss verification and the remaining physical-device/release criteria before treating Batch 3 as accepted or pushing it.
