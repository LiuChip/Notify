# Batch 5 / cross-batch product audit gaps

This record separates confirmed implementation gaps from features that exist but still lack acceptance evidence. It is not a batch acceptance report.

## Confirmed product gaps

1. **Draft acceptance has a local implementation awaiting acceptance.** Under option B, confirmation validates the proposal and opens a prefilled item editor. Saving creates the item and, when needed, its event in the same transaction that marks the draft `applied`. Cancel and validation failure leave the draft pending. See the [batch 4 regression checkpoint](../batch-4/regression.md) for test coverage and outstanding verification.
2. **Third-party tool global control remains a later batch gap.** Settings currently has a placeholder shell. Per the user's explicit sequencing decision, record this for batch 6; do not pull batch-6 functionality into batch 5.
3. **PDF analysis after confirmation now has a local implementation; full Task 45 acceptance remains open.** Confirmed PDF pages are grouped into their parser-provided chunks, analyzed one chunk at a time through the shared coordinator with fresh effective-item/profile queries, then applied in one database transaction only after all model replies parse successfully. Cancellation/failure before commit does not apply partial chunk decisions. Emulator regression evidence is recorded in `delivery.md`; real-device parsing/preview/confirm/cancel, adapter sample, size/bomb limits, and independent review remain outstanding.
4. **Audio capture/local transcription is absent.** Existing cloud transcription is not equivalent to local Whisper or in-app recording. Keep this distinction in scope/acceptance notes for its planned batch.

## Existing implementation, acceptance evidence outstanding

Notification filtering, exposure statistics, profile LRU, tool health checks, and image intake have implementation evidence in source/tests. Remaining device/runtime evidence must be collected before acceptance; do not label these as missing features solely because field validation is outstanding.

## Task 37 policy clarification

The plan required “continuous failure” but did not state a threshold. Adopt **3 consecutive executions** as the operational threshold: a successful health check resets `failure_count`; unavailable/missing observation or invalid digest is `UNKNOWN` and does not count; a valid observation whose execution fails (nonzero/Unavailable) increments `failure_count` and marks stale on the third consecutive execution failure; a successful execution whose output digest mismatches is an immediate output-contract failure and marks stale at once; a matching successful check resets `failure_count`; missing observation, sample, or invalid expected digest is `UNKNOWN` and does not count. Never delete the installed script/sample. This concrete threshold closes the ambiguous acceptance criterion and is project implementation policy.
