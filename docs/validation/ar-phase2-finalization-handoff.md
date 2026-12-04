# Phase 2 registration finalization — independent verification handoff

Branch: feature/ar-phase2-registration-finalization (draft PR #47).
Do not merge during verification. The branch adds Room v17 generation metadata, journal recovery,
historical receipt retirement, revision auditing, selective orphan maintenance, shared file budgets,
and explicit obsolete journal abandonment. Prior source edits and tests are not evidence of execution.

## Required verification

- Build the Android debug APK and run all app and GeoKit unit tests. Record exact commands, commit,
  counts, failures, skips and environment. Run lint, distinguish baseline findings from regressions.
- Generate Room schema 17 with the actual compiler; commit the generated JSON. Verify all migration
  paths from supported versions, including v16 receipts with null generation and preserved survey data.
  Check instrumentation migration tests as well as Robolectric.
- Validate save idempotency, stale expected snapshots, generation rotation on merge/replace/delete-all,
  transaction rollback, concurrent imports, and failures before/after journal preparation, database
  commit and journal completion. Confirm no stale operation can be rebound to a fresh generation.
- Verify receipt retirement never removes current, legacy, pending or abandoned evidence. Check
  starvation when protected receipts occupy the first batch and failure on malformed sidecars.
- Verify orphan deletion checks identity and current ownership while excluding concurrent writers;
  exercise dispatcher/Room lock ordering, cancellation, and backup restoration.
- Validate revision audit against changed model bytes with stable model ID, missing links and
  changed/missing reference provenance, malformed records, budget exhaustion and cancellation.
- Exercise storage limits and low disk space for ordinary writes, journal preparation and terminal
  updates. Include temporary sidecars, abandoned evidence and simultaneous writers. Check that
  ordinary checkpoint failure is visible to operators and that existing evidence is not silently lost.
- Verify obsolete journal abandonment retains exact original bytes before clearing active placement;
  inject receipt read errors, generation changes, conflicting evidence, disk failure and interruption
  between evidence write and active journal rewrite. No stale adjustment may be applied.
- Check actual model file path resolution, Android canonical paths, all newly added UI controls,
  lifecycle recreation and process death. Test on a physical AR device before claiming field readiness.
- Review PR diff against current main. Fix verified defects, rerun affected and full tests, commit
  changes to this branch, and report remaining blockers. Do not weaken tests or bypass migrations.

## Known limitations / review targets

File budgets exclude SQLite receipts and external exports; abandoned evidence is retained indefinitely.
Diagnostic scans are bounded and advisory. No automatic eviction is permitted. A matching fingerprint
and provenance do not establish registration accuracy. Confirm receipt operation IDs cannot be reused
across generations after retirement; if not enforceable, disable retirement until the invariant holds.
Review transaction ordering and failure handling, especially queued checkpoints and archive writes.
