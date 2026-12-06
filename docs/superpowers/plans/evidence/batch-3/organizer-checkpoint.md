# Batch 3 organizer verification checkpoint

**Status: not accepted.** The existing connected-test report for `OrganizeProductionIntegrationTest` on the Android 15 `schedule_test` emulator reports 10 tests, 0 failures, 0 errors, and 0 skips. This records the existing result, not a fresh run or proof for a specific commit.

The test suite exercises the Kotlin organizer against Android SQLite with scripted model replies. It covers preview without mutation, cancellation and retry, confirmation and undo across app graph instances, staged deletes, merges that preserve original sources and membership, event splitting, and read-only listing and similarity tools.

The batch 3 design calls for Python tools for events, items, and transactions. The production path currently dispatches through Kotlin `OrganizeProposalTools` and `ChangeTransactionStore`. The separate APK CPython WAL probe demonstrates interoperability on an isolated database, not Python-backed organizer dispatch, confirmation, or rollback. Neither result closes that acceptance gap.

For acceptance, run an app-owned organizer tool through the bounded Python runner using the verified runtime. Confirm that its proposal appears in the app's diff without modifying the schedule, that cancellation discards the proposal, and that explicit confirmation applies only the previewed changes. Verify rollback against Android SQLite and record the runtime build and provenance separately from the opt-in probe.
