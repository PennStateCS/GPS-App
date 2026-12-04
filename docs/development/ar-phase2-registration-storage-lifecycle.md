# Registration storage lifecycle

Private archives, drafts and history are keyed by the SHA-256 of the anchor ID and are outside Android automatic backup. Model/point deletion and database replacement do not cascade into this storage. Historical records may be useful after an explicit restore; do not silently remove them.

- Existing restore checks reject changed model IDs, hashes, anchor/reference provenance and stale placement revisions. A missing current owner is advisory, not deletion authorization.
- Explicit per-anchor snapshot/draft removal is available under Precision placement > Manage saved registration records. It does not alter live edits, history, exported files or surveyed coordinates. A later checkpoint can recreate a draft.
- Draft removal claims the same process-wide lease as saving/reconciliation, flushes queued writes on the serialized dispatcher, refuses pending journals and refuses unreadable drafts. The latter may contain commit evidence; do not force-delete.
- Debug System Info > Inspect Registration Storage reports current/absent/unlinked ownership groups, unknown keys and total receipts. AtomicFile sidecars count as one logical item. This is an advisory snapshot, not a consistency scan or deletion manifest; it does not inspect hashes or individual history contents.
- Receipts remain independent of coordinate rows, including after import/restore/deletion. No TTL or count cap is safe merely because a point is absent or a journal is old: older database states and interrupted operations can make absence ambiguous. Keep receipts until a database-generation-aware protocol can prove replay safety. No schema change in this step.
- Remaining: operator-facing orphan review and deliberate deletion policy, global storage caps, database restore generation binding and end-to-end interruption validation. Never automatically evict unresolved evidence.
- Tests added for explicit deletion, pending-journal refusal and inventory grouping. Build/CI/device results pending.
