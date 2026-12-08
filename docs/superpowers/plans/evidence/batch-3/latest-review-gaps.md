# Batch 3 latest acceptance gaps (2026-12-08)

Scope: follow-up to the partial organizer review in `acceptance-review.md`. This is an implementation and test checklist; it does not claim batch acceptance.

## Model context and runtime read limits

- `TermuxPythonRunner` bounds aggregate stdout and stderr for selected read scripts at 1 MiB. `BoundedProcess` fails the read on overflow, and the organizer adapter surfaces a read failure. Boundary verification with the release payload is open.
- `AgentLoop` measures UTF-8 bytes of the system instructions and the serialized user prompt, including every effective row and accumulated tool observations. The default limit is 1 MiB. The initial check runs before transaction staging. A later round exceeding the limit aborts and discards staging before the next model call. JVM tests exercise the exact limit, an overrun caused by a row with Unicode and escaped characters, and an overrun caused by accumulated tool observations.
- The byte limit applies to prompt content. HTTP JSON encoding adds overhead, and the provider enforces its own token limit. Provider rejection and release-runtime boundaries still need verification.

## Recurrence projection

Both organizer read paths include the original `due`, `next_occurrence`, and `rrule` for effective items. The Kotlin-path emulator test covers an overdue original date and future recurrence. The Python adapter integration tests cover the recurrence fields reaching the model, including explicit nulls for one-off items. The API 35 run passed 71 organizer and tool repository cases. Two tests requiring an APK-packaged Termux payload were excluded from that run.

## Priority 1 — Process death reconciliation

AppGraph cold-start recovery marks stale `proposed` transactions rolled back; run/UI state itself is in memory. Add process-boundary integration coverage: begin and stage a proposal; destroy/recreate process and graph; assert rollback, unchanged business tables, no preview available, and a fresh proposal succeeds. Also simulate death after commit before acknowledgement and prove persisted applied status and undo-vault token are discoverable without reapplying.

## Priority 2 — Backend and release parity

Kotlin fallback exists when packaged Python is absent; most experimental acceptance used the APK's Termux payload, not the formal pinned/reproducible release artifact. Run the same mixed recurrence fixture through each declared backend; assert exact row IDs/projection, preview/cancel/apply/undo outcomes, and that tests actually selected the intended backend. Document whether runtime absence means Kotlin fallback or fail-closed for release.

## Evidence boundary

The experimental API 35 emulator proves targeted behavior only. It does not prove arbitrary prompt size, physical device behavior, or a reproducible signed/released payload. Keep these gates separate in any batch closure report.