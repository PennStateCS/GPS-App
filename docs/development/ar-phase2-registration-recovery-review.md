# Registration recovery source review — 2026-12-01

Baseline 778d6a0f; reviewed six commits through 1da7a394. Source audit, not executed tests.

Corrections: avoid full control-network checkpoint work on every drag/twist update; checkpoint completed gestures and teardown. Preserve the entry move on Cancel without restoring cancelled undo/redo entries. Reject recovery during active gestures and if a gesture begins during asynchronous restore. Canonicalize signed zero in persisted Float values. Accept numeric schema version 1 from strict JSON parsers without accepting strings. Verify atomic draft bytes after writing (AtomicFile can report rename/sync errors through logging).

Remaining risks: save invalidation is deliberately conservative and may lose unsaved recovery if process dies between invalidation and database commit; no duplicate replay is intended. History is best effort and bounded, not a transaction journal. Cross-fragment save concurrency, failed-save recovery, disk failure injection, actual renderer correspondence behavior, and lifecycle tests require further validation. No field accuracy assertion. No native memory changes.

Run Android unit tests, lint, debug assembly, GeoKit JVM/ABI/consumer checks; exercise process interruption and repeated restore on device before merge.
