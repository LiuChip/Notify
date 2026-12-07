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
| Batch 7 — multimodal | Remove bundled OCR and develop image-only transport, image normalization, audio confirmation, and document conversion in independent slices. | Verify camera/gallery and an explicitly authorized image provider on device. Manual image tools require Batch 6 approval and execution gates. Run live audio only with an explicitly configured provider. |

Keep reviews independent of implementation. Resume an interrupted agent by messaging it to continue from its existing work; create a replacement only if it cannot resume. Restrict each implementation to its board write scope; the lead serializes Gradle, Docker and emulator work to avoid races and memory pressure, and shuts down its processes when done. If a shared interface changes, notify its consumers and rerun their affected acceptance checks before integrating. A host test, a mock integration, or a read-only review does not certify a physical-device criterion.

## Implementation lanes — 2026-12-07

The code is not feature-complete. Continue the following slices without waiting for physical-device sign-off:

| Team task | Implementation | Integration dependency |
| --- | --- | --- |
| 25 | Stop a cancelled notification from writing after it waits for the SQLite writer. Prove a later notification still runs. | Notification candidate must be rebuilt from the corrected commit. |
| 31–32 | Remove built-in OCR and implement an independent multimodal image transport. Task 26 is superseded. | Keep camera/gallery and editable preview; approved user tools depend on Batch 6. See [Task 44 plan](2026-12-08-image-input.md). |
| 27 | Persist pending tool replacements and record approval atomically before any execution wiring. | Runtime integration and explicit authorization remain separate; pending tools must not execute. |

Physical notification delivery and the full-device regression are verification gates, not prerequisites for these implementation slices. Keep shared Gradle and emulator use serialized.

## Batch 3 checkpoint — 2026-12-07

- `b45e52f`: organizer apply/undo writes reminder state and recovery work in the same SQLite transaction. Python organizer suite: 89 passed. Kotlin transaction store on the Android 15 emulator: three intended regression failures before the fix, 25 passed afterward.
- `b0471d6`: `AppGraph` uses the packaged Python writers for explicit confirmation and undo. The fixed-clock regression first showed Kotlin’s real timestamp instead of the injected timestamp. With the experimental ARM64 Termux payload, all 19 organizer integration tests passed on API 35, with no failures, errors or skips. This uses a scripted model, not a live provider or a physical device.
- Default build after `8aea67e` and the writer integration: 305 JVM tests passed, `lintDebug` and `assembleDebug` succeeded. The managed emulator was stopped.
- `40199d8` exercises a staged event reference across create and attach, checking unchanged preview state, both persisted operations, and exact item restoration after undo. `ee25888` also tests undoing a Kotlin-written transaction using packaged Python after creating a fresh AppGraph. Both runs passed all 19 API 35 ARM64 organizer tests with zero failures, errors or skips; the latter also passed `lintDebug`. The emulator was stopped.
- `58d4219` blocks back/outside dismissal during confirmed apply and undo. Included in the packaged build and lint run above; no dedicated UI interaction test yet.
- Independent writer review found no partial-write risk in the reviewed transaction path and identified the dialog dismissal issue fixed above. `f4fdaf5` adds recovery for a lost **begin** receipt: the API 35 ARM64 test `lostBeginAcknowledgementCleansExactRequestAndNextBeginWorks` passed with a packaged experimental runtime (1/1; no failures or skips). It verifies that recovery leaves an unrelated proposal alone and that a subsequent begin succeeds. Commit/undo reply loss, physical-device verification, and the formal runtime remain separate acceptance checks.

## Independent review triage — `246d354`

All 16 assigned reviews returned. Their conclusions are findings to verify, not batch acceptance. Existing API 35 evidence is for an experimental payload and a scripted model. No new batch was pushed.

| Review | Follow-up | Evidence required to close |
| --- | --- | --- |
| 3A — loop and permissions | Verify recovery when Python begins a transaction but its reply never reaches the loop; verify cancellation reaches the in-flight HTTP call. Keep write authorization outside the model. | Inject reply loss and cancel a delayed request; verify no orphan pending proposal and that the loop closes within its deadline. |
| 3B — read and stage | `c7751a2` performs the required effective-item read before the first model call, even when the model never asks for it; read failure discards staging before any model request. The API 35 packaged integration verifies all 40 seeded IDs in the first request (20/20 organizer tests); JVM regression 380/380. | Check the process output cap and whether the reviewed merge title must be editable. Compare exact IDs for a mixed fixture, including long entries and recurrence; exercise merge/split without changing committed rows before confirmation. |
| 3C — commit, undo, reminders | `f31a61c` verifies timeouts before and after the real packaged Python commit and undo. The API 35 ARM64 suite passed 24/24 without failures or skips; the four new cases check SQLite transaction status, event rows, and undo credential retention or removal. | Verify reminder-outbox recovery and retry when work cannot be enqueued; the timeout tests use event creation and do not claim alarm delivery coverage. |
| 3D — dialog | Verify duplicate entry/confirmation, view recreation versus explicit dismissal, and WORKING back/outside behavior. | Interaction tests with a paused writer and separate cold-start recovery verification. |
| 3E — device and delivery | Current 40-row test uses synthetic memos on an emulator. Formal release-runtime and license evidence are separate from that result. | Use the same candidate APK on physical ARM64 with 40+ mixed entries and a configured model, verify preview/cancel/apply/undo, and isolate the accepted commits and dependencies from unfinished batches. |
| 4A — notification rules | Verify prompt-variable binding, fail-open behavior on setup/transport errors, and statistics semantics. Implement [31A: ordered notification intake and stale-write protection](<2026-12-07-notification-serialization.md>). | Match database and UI counts; pass the SQLite concurrency regression and the [physical-device notification checklist](<evidence/batch-4/notification-device-acceptance.md>). Keep device sign-off separate from emulator results. |
| 4B — profile | Review the pending-proposal producer, expiry maintenance, storage limits and HTTPS requirements for remote providers; preserve separate loopback handling. | Verify pending facts are not injected, expiry and counters across all input paths, and synthetic samples with an authorized endpoint. |
| 5A — runtime release | Pin build inputs and patches; produce a provenance and license manifest for the formal payload. | Two clean builds, comparable hashes, 16 KiB validation, APK/install measurements and physical-device smoke tests. |
| 5B — runtime operation | Verify timeout/cancellation cleanup, orphan staging cleanup, and a locked offline dependency install. | Disconnect the device, verify approved imports and reject corrupt/incompatible packages; record runtime resource use. |
| 5C — tools and DOCX | Complete catalog operations and real health checks, including distinguishing failed samples from a skipped check. | Real sample runs and SAF selection through preview, cancel and confirm on a device. |
| 6A — unknown formats | Connect the pending-proposal flow and approval audit before enabling any execution. | With a benign fixture, confirm never executed while pending, approved conversion, and audited rejection. |
| 6B — third-party revisions | Persisted version lineage and approval metadata. `ebdc590` preserves the tool-ID high-water mark on migration and prevents reactivation behind an approved descendant. API 35: repository 17/17, schema 10/10, backup 14/14; no failures or skips. `145d6ad` routes relearning through the linked pending-replacement API: the regression first failed with a null predecessor, then the full JVM suite passed 380/380 and Lint passed. No tool was approved or executed by this path. | Verify the approval UI and runtime risk toggle; prove disabling blocks execution, an approved replacement runs, and a failed replacement preserves its predecessor. |
| 7A — image input | Wire camera/gallery and editable preview to consent-gated multimodal recognition; remove built-in OCR. Offer manually selected approved image tools when the generic runtime is ready. | [Image acceptance checklist](evidence/batch-7/image-input-acceptance.md): physical inputs, actual provider, no unconfirmed writes, tool permissions and APK inspection. |
| 7B — audio | Add recording and denied-permission behavior; complete local transcription and preserve cloud consent. | Verify recording on device and approved local/cloud transcript flows; confirm cancel does not create an item. |
| 7C — documents and model | Verify legacy XLS, long-PDF processing and same-process model reconfiguration. | Confirm each format through the picker; exercise both switch directions without restart, checking inferred date and raw date text. |
| F — final release | Map the full acceptance checklist to evidence on one candidate SHA. | Verify release build and devices; update and push the final documentation only after all batches are accepted. |

Start 3A–3D and 5A independently. Within 3A, keep transaction begin/reconciliation separate from HTTP cancellation so that the latter can be tested alongside 4A–4B. Continue independent 4–7 implementation and verification without waiting for physical-device acceptance; queue shared Android/Gradle work through the lead. Once the formal runtime and physical device are available, 3E is an integration gate, not a substitute for the earlier regressions.
