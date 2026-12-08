# Batch 3 latest acceptance gaps (2026-12-08)

Scope: follow-up to the partial organizer review in `acceptance-review.md`. This is an implementation and test checklist; it does not claim batch acceptance.

## Priority 0 — Bound read output and model context

- `TermuxPythonRunner` allows selected read scripts an aggregate stdout+stderr ceiling of 1 MiB. `BoundedProcess` fails closed at the ceiling; it does not page or truncate. `PythonEventReader` turns overflow into `AgentLoopFailure`.
- This is not equivalent to provider context support: all effective rows are loaded and serialized into each model request. A response below 1 MiB may still exceed heap, JSON, HTTP-body, or model-context budgets.
- Add boundary tests at limit and limit+1 for the actual Python runner/adapter, ensuring no partial parse or staged mutation. Add a large mixed-row fixture measuring serialized prompt bytes and provider maximum-context rejection; require no provider call/write or a documented chunk strategy. Do not claim arbitrary-size support.

## Priority 1 — Complete recurrence projection

`organize_effective_items.py` filters by `COALESCE(next_occurrence,due)` but currently projects only `id,title,event_id,due,type,done`. Kotlin `PythonItemReader` validates the same limited projection. A recurring item with past original `due` and future `next_occurrence` can be selected correctly, yet the Agent cannot see the next occurrence or recurrence rule. Add strict Python and Kotlin contract tests for one-off and recurring rows; carry `due`, `next_occurrence`, and `rrule` through the typed reader/model context. Ensure existing UI semantics that preserve original `due` are not replaced.

## Priority 1 — Process death reconciliation

AppGraph cold-start recovery marks stale `proposed` transactions rolled back; run/UI state itself is in memory. Add process-boundary integration coverage: begin and stage a proposal; destroy/recreate process and graph; assert rollback, unchanged business tables, no preview available, and a fresh proposal succeeds. Also simulate death after commit before acknowledgement and prove persisted applied status and undo-vault token are discoverable without reapplying.

## Priority 2 — Backend and release parity

Kotlin fallback exists when packaged Python is absent; most experimental acceptance used the APK's Termux payload, not the formal pinned/reproducible release artifact. Run the same mixed recurrence fixture through each declared backend; assert exact row IDs/projection, preview/cancel/apply/undo outcomes, and that tests actually selected the intended backend. Document whether runtime absence means Kotlin fallback or fail-closed for release.

## Evidence boundary

The experimental API 35 emulator proves targeted behavior only. It does not prove arbitrary prompt size, physical device behavior, or a reproducible signed/released payload. Keep these gates separate in any batch closure report.