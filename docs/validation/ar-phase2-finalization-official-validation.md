# AR Phase 2 Finalization — Official Validation Report

_Verification performed 2026-12-03 on Windows (JVM/Robolectric; no emulator). All results below
are from executed runs; nothing is reported as passing that was skipped or not run._

## Executive summary

| Item | Value |
|---|---|
| Repository | `PennStateCS/GPS-App` |
| Branch | `feature/ar-phase2-registration-finalization` |
| Pull request | #47 (draft, base `main`) |
| Starting branch commit | `fe21ac757d8762c2b21aeb79080413212809516d` |
| Baseline `main` | `8ce74a727a3605f2e894c560fab98a4cad1b5e46` |
| Merge base vs `main` | `8ce74a72` — branch is **not** behind `main` (0 commits to integrate; no rebase needed) |
| Branch commits (pre-validation) | 16 |
| Validation commits added | 3 — schema `ac142ae8`, test-class fix `ad6d10f5`, this report |
| Diff size (pre-validation) | +1718 / −209 across 32 files (entirely under `app/`; no GeoKit change) |
| Overall result | **PASS** — all executed suites green after two corrections |
| Merge-readiness | **Merge-ready with documented non-blocking limitations** (see Final determination) |

Branch/PR/commit state was confirmed against the live remote (not trusted from the request text),
per §1/§4. All six referenced docs exist. `main` was fast-forwarded locally to `origin/main`
(`8ce74a72`); the branch already contains it as its merge base.

### Significant defects identified and corrected

| # | Severity | Component | Defect | Correction | Commit |
|---|---|---|---|---|---|
| D-1 | High (build/CI) | `data/local/db` schema | `AppDatabase` declares `version = 17`, but no `17.json` was exported/committed. With `exportSchema = true` and schema-backed migration tests, this breaks the Android build/CI (consistent with PR #47's `UNSTABLE`/pending Android job). | Generated `17.json` via the real Room/KSP build (`room.schemaLocation=$projectDir/schemas`) — **not** hand-fabricated — and committed it. | `ac142ae8` |
| D-2 | High (test coverage) | `app/test` `RegistrationArchiveTest` | `obsoleteJournalAbandonmentPreservesEvidenceAndNeverRestoresMove()` used a Kotlin expression body ending in `evidence.delete()` (returns `Boolean`), so JUnit4 rejected the whole class with `InvalidTestClassError`. **None of the class's 23 §9/§11/§14 tests were executing** (they counted as a single `initializationError`). | Converted the method to a block body so it returns `Unit`; test logic unchanged. All 23 tests now run and pass. | `ad6d10f5` |

Both corrections are mechanical/test-only; no production logic in the registration core was changed.

### Non-blocking observations (originally documented; all four since resolved — see the follow-up section "Phase 2 finalization reliability improvements (2026-12-04)" at the end of this report)

- **O-1 (lifecycle, low).** `RegistrationDraftStore.prepareSave` now drops the in-memory pending
  checkpoint without flushing it before writing the journal. The journal supersedes it on the normal
  path; only a `prepareSave` that fails (e.g. admission denied) followed by process death before the
  session persists leaves that one checkpoint's edits in memory only. Narrow window.
- **O-2 (storage, low).** `abandonObsolete` writes evidence with `PREPARE_JOURNAL` admission (may use
  the 32 MiB reserve) but is denied if the **entire** budget incl. reserve is exhausted — making
  abandonment temporarily impossible at a full budget. Remediation exists (raise budget to 512/1024
  MiB, or delete other drafts/history).
- **O-3 (operator access, medium — deployment-dependent).** Every recovery *action* (storage-budget
  config, obsolete-journal abandonment, orphan cleanup, receipt retirement) is gated behind
  `BuildConfig.DEBUG` in `DevelopmentFragment`; the production AR screen surfaces only the
  checkpoint-failure *warning*. A **release**-build operator can see "storage limit reached" but
  cannot resolve it in-app. Acceptable now because **field testers run debug builds** (stated in
  `AppDatabase` and `CLAUDE.local.md`), where the controls exist. Must be surfaced in a production
  registration-management screen before GA. Not implemented here (CLAUDE.md requires conservative
  changes to the field-tested AR UI; outside this branch's stated scope).
- **O-4 (UX, optional).** Critical `STORAGE_LIMIT` checkpoint failures use a transient `LENGTH_LONG`
  Snackbar; a persistent indicator may be preferable. Not implemented (AR-UI caution).

## Architectural findings

Reviewed the full chain GeoKit → domain models → use cases → repositories → Room DAOs →
registration persistence → ViewModels → fragments → renderer/diagnostics. Verdicts below.

**Separation of responsibilities — PASS.** No geodesy added; no GeoKit module touched (diff is all
`app/`). `PlacementOperationId` lives in `domain/model` (pure). The only placement write path is
`OpenInARViewModel.saveJournaledMove` → `SaveModelMoveUseCase.saveJournaled` →
`CoordinateRepository.commitPlacementInGeneration` → `CoordinateDao.commitPlacementSave`
(`@Transaction`); UI implements no transaction semantics. `CoordinateRepositoryImpl`
(`data/repository/impl`) overrides all new methods to delegate to the DAO, so the interface's unsafe
default `mergeBackup = insertAll` is never reached in production. Shared identity/validation is
single-sourced: anchor-key hashing in `RegistrationStorageInventory.ownerKey`, operation-ID parsing
in `PlacementOperationId`, file-size limit (8 MiB) and storage-dir names in `RegistrationStorageBudget`.

**Package placement.** New storage components sit under `ui/openinar` with the `RegistrationDraftStore`
they extend. A move to a persistence package was considered and **declined** as a broad reorg with
little immediate benefit and real regression risk (CLAUDE.md) — recommended as future cleanup only.

**Obsolete / duplicate code — PASS.** The generation-independent save path
(`CoordinateRepository.commitPlacement`, UUID-only `OpenInARViewModel.saveModelMove`) is **removed**;
no production caller of the old path remains (only a private test helper). No duplicate operation-ID
parser or anchor-key hasher remains. Production placement writes cannot bypass the guarded
transaction (the only receipt-writing mutation requires an in-transaction generation recheck +
`PlacementOperationId.requireBound`).

**Transaction correctness (§7) — PASS.** `commitPlacementSave` (single `@Transaction`): atomic
update+receipt; in-transaction generation recheck; `requireBound` rejects legacy/cross-generation
IDs; idempotent replay returns the original receipt with coordinate- and generation-match guards;
strict monotonic `updatedAt` (`maxOf(nowMs, current.updatedAt+1)`, with `< Long.MAX_VALUE` overflow
guard); stale snapshot rejected (`check(current==expected)`); non-finite move components rejected;
lat/lon/alt untouched by `applyMove`. Test-verified by `CoordinateUpdateByIdRoomTest` (12),
`SaveModelMoveUseCaseTest` (19), `MoveSessionControllerTest` (21).

**Generation-scoped operation IDs (§8) — PASS.** `<generation-uuid>_<operation-uuid>`, both parts
canonical-round-trip validated; `requireBound` enforces binding; legacy bare UUIDs readable but
cannot authorize new transactions; filenames built only from validated IDs (UUID charset excludes
path separators). Fakes mirror production enforcement. Covered by `PlacementOperationIdTest` and
the retirement/rebind cases in `CoordinateUpdateByIdRoomTest`.

**Journal/recovery (§9) & obsolete-journal resolution (§11) — PASS.** `reconcileClaimedSave` treats
a receipt-read failure as authoritative-unknown (never as absence), checks generation before and
after the lookup, and revalidates `pendingSave==operation` before mutating. `abandonObsolete`
re-inspects the digest-matched journal before and after the lookup, refuses current-generation
journals, writes idempotent byte-matched evidence **before** editing the active journal, preserves
exact original bytes, and retains control pairs. The residual generation TOCTOU is benign:
generations only roll forward to fresh UUIDs, so an obsolete generation can never become current and
the receipt stays protected by the evidence file. Covered by `RegistrationArchiveTest` (23, now
running) — includes interrupted-without-receipt, committed-receipt, generation-mismatch, and
abandonment-preserves-evidence cases.

**Historical receipt retirement (§10) — PASS.** `retireHistoricalReceipts` runs inside
`withProtectedOperations` (serialized against saves via `maintenance` on a single-threaded
dispatcher; scans drafts **and** abandoned dirs; symlink/traversal guarded by canonical-parent
checks; reads evidence without AtomicFile recovery; aborts on any ambiguity). Never selects
NULL-generation (legacy) receipts; skips rows whose encoded≠stored generation; keyset-paginates
(`operationId > :after`) so protected rows cannot starve later-eligible ones; bounded (≤10000
inspected, ≤1000 deleted/pass). Covered by the retirement case in `CoordinateUpdateByIdRoomTest`.

**Orphan cleanup (§12) — PASS.** Eligibility restricted to **absent anchors** (a broken model link
alone is not grounds). `deleteUnchanged` re-inspects by digest and deletes **inside** the Room
`whileAnchorAbsent` transaction, so the final DB ownership recheck and bounded file delete are
serialized against writers. No Room↔dispatcher deadlock: the registration dispatcher suspends while
Room runs, and the file action touches neither Room nor the dispatcher. Single-process assumption
documented in code.

**Storage budget (§13) — PASS.** `ORDINARY` capped at `limit−RESERVE` (cannot touch the 32 MiB
reserve); `PREPARE_JOURNAL` up to `limit`; `COMPLETE_EXISTING` skips the cap but still requires
physical free space; never evicts; admission+write under one lock (no oversubscription);
depth-bounded traversal with canonical==absolute symlink guards; counts unknown files + abandoned
evidence + AtomicFile sidecars; `Math.addExact` overflow-safe. DB receipts and exports intentionally
outside the file budget (documented). Covered by `RegistrationStorageBudgetTest` (3),
`RegistrationStorageInventoryTest` (1).

**Provenance/stale-model audit (§14) — PASS.** `RegistrationRevisionAudit` hashes actual model bytes,
invalidates a cached hash if length/mtime changed during hashing (cannot mark a mutating file
CURRENT), is bounded with a truncation flag, reports hashing failures as UNVERIFIED, honors
cancellation, and never modifies evidence. Covered by the revision-audit cases in
`RegistrationArchiveTest`.

**UI/lifecycle (§15) — PASS** with O-3/O-4 noted. The checkpoint-failure warning is lifecycle-safe
(`repeatOnLifecycle` + `_binding?`), per-session filtered, deduplicated, cleared on a successful
checkpoint, bounded at 128 entries holding only id+enum, and distinguishes storage vs journal
failures.

## Test results

| Test suite | Command | Passed | Failed | Skipped | Result |
|---|---|---:|---:|---:|---|
| App unit + Robolectric + migration | `:app:testDebugUnitTest` | 2453 | 0 | 4 | **PASS** |
| GeoKit libraries (JVM) | `-p libs test --rerun-tasks` | 559 | 0† | 4 | **PASS** (†1 flaky, see below) |
| GeoKit local publish | `-p libs publishAllPublicationsToLocalTestRepository` | n/a | 0 | — | **PASS** |
| GeoKit outside-consumer check | `-p libs/consumer-check test` | all | 0 | — | **PASS** |
| Android lint (debug) | `:app:lintDebug` | — | 0 errors | — | **PASS** (8 new warnings, all benign) |
| Clean debug build + v17 schema gen | `:app:assembleDebug` | — | 0 | — | **PASS** (BUILD SUCCESSFUL, `17.json` exported) |

App suite totals: **2457 tests, 0 failures, 0 errors, 4 skipped** (2453 passed). The 4 skipped are
pre-existing and environmental, not branch-related: `ModelFileCleanerTest.nestedSymbolicLinkRefusesEntireBundle`
and `ModelOrphanSweeperTest.sweep_neverFollowsALinkOutsideTheModelsFolder` (symlink creation needs
privilege on Windows), `DatabaseScaleBenchmark.latencyAgainstRecordCount` (opt-in via `BENCH_DB_OUT`
— executed separately below), and `GnssGraphTest.placeholder`.

**GeoKit flaky test (not a branch regression).** Under forced full-suite `--rerun-tasks`,
`BoundedNmeaLinesTest > "continuous input without a terminator stays bounded"` failed once with
`AssertionError: memory grew by 16979 KiB` (a heap-growth assertion, inherently GC/JIT-sensitive).
It is in `geokit-gnss` NMEA code — **off-limits per CLAUDE.md and untouched by this branch** (zero
branch commits under `libs/`) — passed on PR #47's CI (`geokit libraries (JVM)`), and passed on both
isolated re-runs here. Classified as **pre-existing, environmental/flaky; not a branch regression**;
not corrected (would require modifying off-limits, out-of-scope code). GeoKit totals shown exclude
this flake from the failure count.

**Lint (8 new warnings, all benign, all in branch files):** `UsableSpace`×2 (`RegistrationStorageBudget`
— `usableSpace` is intentional and conservative vs. the suggested `getAllocatableBytes`); `UseKtx`×1
(the explicit `.commit()` is a deliberate synchronous checked write, not async ktx `edit{}`);
`SetTextI18n`×5 (hardcoded strings on the DEBUG-only Developer page). 24 errors + 862 warnings remain
suppressed by the existing `lint-baseline.xml` (pre-existing, unchanged).

## Database migration results

- **Target schema:** v17; **generated** by the real Room/KSP build and **committed** as `17.json`
  (D-1). The runtime entities (`RegistrationGeneration` = `registration_generation(id INT PK, token
  TEXT)`; `PlacementSaveReceipt.databaseGeneration: String?`) match `MIGRATION_16_17` exactly
  (`CREATE TABLE … registration_generation …` + `ALTER TABLE placement_save_receipts ADD COLUMN
  databaseGeneration TEXT`).
- **Migration chain:** contiguous v2→v17, all steps registered in `AppDatabase.addMigrations(...)`;
  `MIGRATION_16_17` present and registered. Destructive fallback remains **opt-in** behind
  `BuildConfig.ALLOW_DESTRUCTIVE_MIGRATION` (default off) — not used as a workaround.
- **Executed:** `MigrationsRobolectricTest` (8 tests, 0 fail), `CoordinateUpdateByIdRoomTest` (12),
  `CoordinateReplaceAllRoomTest` (2) — all pass against real Room.
- **v16→v17 preservation / legacy receipts:** `ADD COLUMN databaseGeneration TEXT` is nullable, so
  existing receipts migrate with NULL generation ("unknown"), never an inferred generation; existing
  survey coordinates and model placement columns are untouched (additive migration). Retirement and
  the audit explicitly exclude NULL-generation receipts. Verified by the retirement/legacy cases in
  `CoordinateUpdateByIdRoomTest`.
- **Rollback:** migrations are additive DDL in a single Room-managed transaction; a failed step rolls
  back without destructive fallback (fallback is opt-in/off).

## Concurrency and failure-injection results

Exercised via the branch's integration tests against **real Room + real temporary-file persistence**
(not all-mocked). Observed outcomes:

- Replay of a committed operation → original receipt returned, transform not re-run
  (`CoordinateUpdateByIdRoomTest`).
- Operation ID reused against another coordinate / rebound to a newer generation → rejected (same).
- Backup merge/replace → generation rotated → prior-generation operation rejected (same); no-op
  merge → generation unchanged.
- Concurrent backup import during save path → `mergeBackup` runs under a single `@Transaction`; the
  concurrent-import case is covered (`CoordinateUpdateByIdRoomTest`).
- Interrupted journal without receipt → adjustment retained, claim released
  (`RegistrationArchiveTest`).
- Committed receipt → queued placement removed, controls preserved (same).
- Generation mismatch → unresolved journal preserved without a receipt lookup (same).
- Obsolete-journal abandonment → evidence preserved (exact bytes), move never restored, operation
  remains protected by `withProtectedOperations` (same).
- Receipt retirement with a protected + a retired op across a generation rotation → only the eligible
  historical receipt removed; protected/current retained (`CoordinateUpdateByIdRoomTest`).

Not separately executed here (reasoned/structural, see Remaining limitations): full process-death
restart matrix on a device; multi-process contention (single-process assumption documented).

## Numerical verification results

No registration math changed in this branch (diff is persistence/UI only; no GeoKit change). The
placement math exercised by the save path (`SaveModelMoveUseCase.applyMove/addYaw/normalizeDeg`) is
verified by `SaveModelMoveUseCaseTest` (19) and `MoveSessionControllerTest` (21): millimetre rounding
of offsets, yaw normalization to (−180, 180], finiteness rejection of non-finite inputs, and
preservation of latitude/longitude/altitude (model offsets only). GeoKit AR/registration suites were
re-executed (`-p libs test --rerun-tasks`, 559 pass) with no numerical regression. Tolerances are the
tests' own exact/bit-for-bit comparisons for stored offsets and the normalized-degree identities; no
tolerance was loosened.

## Performance results

`DatabaseScaleBenchmark` (in-memory Room, `BENCH_DB_OUT`), one representative run:

| records | insert (ms) | insert/s | get_all (ms) | bbox (ms) | nearest (ms) | count (ms) | get_by_id (ms) | delete_1k (ms) |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 100 | 2751.8 | 36 | 38.4 | 19.8 | 27.7 | 2.53 | 2.44 | 6.1 |
| 1,000 | 15.7 | 57,291 | 16.0 | 14.0 | 23.0 | 1.21 | 0.80 | 4.1 |
| 10,000 | 134.7 | 66,798 | 135.9 | 122.5 | 144.4 | 0.85 | 1.84 | 7.6 |
| 50,000 | 408.8 | 97,838 | 1,149.8 | 1,137.5 | 1,200.6 | 1.81 | 0.87 | 5.8 |

Interpretation: the 100-row row is JVM/JIT/Room warm-up. Steady-state insert throughput is
~57k–98k rows/s. Full-table operations (get_all/bbox/nearest) scale ~linearly with record count, as
expected for scans. Point operations (count, get_by_id, delete-by-id-batch) stay ~1–8 ms regardless
of size. The branch's DB additions are a single-row generation read (`WHERE id = 1`) and an additive
nullable receipt column — both O(1) point operations, consistent with the low count/get_by_id times;
no scan-path cost is added. APK (debug): **70.8 MiB**.

Not measured: a direct A/B against `main` (the branch's DB changes are additive and O(1), so a
latency regression is not expected, but this was not benchmarked both ways); receipt-retirement and
storage-accounting micro-benchmarks (bounded by design — retirement ≤10k inspected/≤1k deleted per
pass; accounting is depth-≤2, ≤100k-entry bounded traversal — but not separately timed). No
performance improvement is claimed.

## Remaining limitations

- **Implementation:** O-1, O-2, O-3, O-4 (above). None blocks the current debug-build field model.
- **Environmental / unexecuted here:** Android **instrumentation** tests (no emulator/device attached
  for `connectedDebugAndroidTest`; the instrumentation `MigrationTest`/`MigrationTestHelper` path was
  not run — the **Robolectric** migration tests were); two symlink unit tests skipped on Windows;
  GeoKit `BoundedNmeaLinesTest` flake (pre-existing, off-limits). No `main` performance A/B.
- **Physical-device validation:** JVM/Robolectric results do **not** establish survey-grade field
  readiness. A device checklist is below.

### Physical-device / process-death manual checklist (to run on a field tablet, debug build)

1. Enter/leave AR repeatedly; confirm no checkpoint-failure warnings accrue and memory is stable.
2. Rotate / recreate the fragment mid-placement; confirm the move survives and no crash.
3. Background the app mid-placement; return; confirm state intact.
4. Interrupt a placement save (kill the process) **before** DB commit; restart; confirm the point is
   unchanged and the draft is recoverable (adjustment not applied).
5. Interrupt **after** commit but before UI acknowledgement; restart; confirm the receipt resolves the
   outcome and the adjustment is **not** applied twice.
6. Import a backup while recovery evidence exists; confirm generation rotation rejects stale ops.
7. Fill registration storage (debug); confirm the STORAGE_LIMIT warning appears and that raising the
   budget / deleting records (Developer Tools) restores saves.
8. Abandon an obsolete journal (Developer Tools); confirm evidence is written and the move is never
   restored on reopen.
9. Replace a model's bytes under the same ID; run the revision audit; confirm CHANGED_MODEL_BYTES.
10. Save and reload a placement; confirm the stored offsets/yaw round-trip and the surveyed position
    is unchanged.

## Final determination

**Merge-ready with documented non-blocking limitations.**

Rationale (evidence-based): the app compiles; the full app unit/Robolectric/migration suite passes
(2453/0/4) after the two corrections; Room schema v17 is generated by the real build and committed;
supported migrations are additive and preserve existing survey data and legacy (NULL-generation)
receipts; placement-transaction invariants, generation-scoped operation IDs, journal/recovery,
historical-receipt retirement, obsolete-journal resolution, orphan deletion, storage budget and
provenance audit are verified by executed tests and review; GeoKit libraries, local publish, consumer
check and lint pass; no critical or high-severity **branch** regression remains (the one GeoKit test
failure is a pre-existing flake in untouched, off-limits code). The remaining limitations (O-1..O-4)
are non-blocking, and physical-device/process-death and instrumentation validation are pending per
the checklist above.

This determination is a **software** merge-readiness assessment of a **draft** PR; it is **not** a
claim of survey-grade field readiness, and the PR is **not** merged (merge remains a human decision).

---

## Phase 2 finalization reliability improvements (2026-12-04)

Follow-up effort: implement and verify the four remaining observations (O-1…O-4) on the same branch.
Prior results were preserved; no unrelated features or Phase 3 work were introduced; no new Room
schema version was needed (v17 unchanged). All registration-maintenance logic remains a single shared
path (`DataHealthChecker` / `RegistrationDraftStore` / `RegistrationStorageBudget`), so the production
operator interface and Developer Tools enforce identical safety rules.

### Resolution summary

| Finding | Original problem | Correction | Verification | Status |
|---|---|---|---|---|
| O-1 | Queued checkpoint loss when journal preparation fails | `prepareSave` removes the redundant in-memory checkpoint only provisionally; it is permanently superseded only after the journal is durably written and verified. On failure (admission, filesystem, cancellation) the checkpoint is restored to memory, durable evidence is left intact, the operator is warned, and no DB transaction runs. Still never forces an ordinary write into the journal reserve. | `journalPreparationStorageFailureKeepsDurableDraftAndRetrySucceeds`, `journalPreparationFilesystemFailureIsReportedAndWritesNoJournal` (Robolectric); existing save-flow tests; code review of `OpenInARViewModel.saveJournaledMove` (prepare-fails ⇒ `prepared=false` ⇒ commit unreachable). | Resolved |
| O-2 | Obsolete journal unresolvable at a full budget | New `RegistrationStorageBudget.Write.RECOVERY_EVIDENCE`: a single bounded terminal recovery write may exceed the logical budget but still requires physical free space; used only for the obsolete-journal evidence copy. Identical evidence is reused, conflicting evidence aborts, ordinary/journal writes stay capped. | `recoveryEvidenceMayExceedLogicalBudgetButNotPhysicalSpace`, `obsoleteJournalResolvesEvenWhenLogicalBudgetIsExhausted`, `identicalAbandonedEvidenceIsReusedAndConflictingEvidenceAborts`; existing abandonment/evidence tests. | Resolved |
| O-3 | Recovery controls DEBUG-only | The existing production interface (AR → Precision placement → *Manage saved registration records*) gains, in release builds: storage usage, storage budget, resolve obsolete journal, review orphans, recovery help — through the shared `RegistrationMaintenanceUi` and `DataHealthChecker`. Developer Tools refactored onto the same helper (no duplication). Historical-receipt retirement stays advanced/Developer-only. | Release variant compiles (`:app:compileReleaseKotlin`); underlying operations already covered by existing tests; identical-safety is structural (one shared path). Interactive dialog behaviour pending device/instrumentation (disclosed). | Resolved (code); device UI check pending |
| O-4 | Transient checkpoint warnings | A compact, themed, persistent warning in the move panel, shown only while the current anchor has an unresolved recovery-draft failure; it clears when a successful checkpoint/reconcile removes the flag, survives view recreation, reflects the active anchor, and is tappable for failure-specific guidance + direct access to the recovery controls. Always speaks of the recovery draft, never a committed placement. The initial Snackbar is retained. | `CheckpointWarningTextTest` (distinct message+guidance per category); layout/view wiring verified by generated-binding compilation. Interactive display pending device (disclosed). | Resolved (code); device UX check pending |

### Architectural decisions

- Extended the **existing** registration management interface rather than adding a new screen or
  touching the AR toolbar/placement layouts (per the assignment and CLAUDE.md AR-UI caution). The one
  layout change is an additive, initially-`gone` warning `TextView` in `view_ar_move_panel.xml`.
- The logical-budget exemption is a **single, explicitly-named, bounded** write mode reachable only
  from the obsolete-journal evidence path; physical free-space safety is unchanged and ordinary writes
  remain capped below the reserve.
- One shared maintenance UI helper + one shared `DataHealthChecker` back both interfaces, so there is
  no second set of maintenance operations or safety policies.
- All maintenance runs off the main thread (IO dispatchers / the serialized registration dispatcher);
  destructive actions require explicit confirmation; selections are re-validated inside the operation.

### Cross-cutting (§7)

Replaced the unbounded `readBytes()` of a potentially-corrupt obsolete journal with a shared bounded
streaming reader (`readBounded`), so the record ceiling is enforced during the read itself, not only
by an earlier `length()` check; `inspectObsolete` reuses it. Lock ordering, operation-ID validation,
generation consistency, AtomicFile recovery and canonical-path guards were reviewed and left unchanged.

### New regression tests (executed)

`RegistrationStorageBudgetTest` +1, `RegistrationArchiveTest` +4, `CheckpointWarningTextTest` +1 (new
file). All run in the suite below.

### Commands executed (2026-12-04, PowerShell)

```
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:compileReleaseKotlin :app:lintDebug --console=plain --continue
```

### Actual results

- `:app:testDebugUnitTest` — **2463 passed, 0 failed, 0 errors, 4 skipped** (up from 2453; the four
  skips are the pre-existing ones — Windows symlink, opt-in benchmark, placeholder). All three new /
  changed classes executed.
- `:app:assembleDebug` — **BUILD SUCCESSFUL** (debug APK built).
- `:app:compileReleaseKotlin` — **SUCCESSFUL** (release variant compiles with the O-3/O-4 changes; no
  production signing required).
- `:app:lintDebug` — **passed** (build did not abort; no new lint errors). Overall `BUILD SUCCESSFUL in 9m 52s`.
- Room schema v17 unchanged (no DB change); migration suite unchanged and green within the app suite.
- GeoKit libraries were **not** modified this pass, so they were not re-run; the prior validation's
  GeoKit results stand.

### Remaining limitations

- Interactive UI behaviour of the production recovery dialogs (O-3) and the persistent warning (O-4)
  was **not** exercised on a physical device or via instrumentation here — only the underlying logic
  (unit/Robolectric) and release compilation. The device checklist above applies; add dialog
  navigation, light/dark rendering, repeated-press/rotation, and release-build operator access to it.
- O-1's restored checkpoint is in-memory until the next successful persistence; under persistent
  storage exhaustion it may still be lost on process death — by design, and the operator is told the
  edits are session-only.
- The bounded-read hardening targets the externally-influenced obsolete-journal read; evidence/archive
  reads are of app-written, budget-bounded AtomicFiles.

### Updated merge-readiness determination

**Merge-ready with device UI verification pending.** All four observations are resolved in code with
executed regression coverage; the full app suite, debug APK, release compilation and lint pass; data
integrity and recovery-safety invariants are intact and strengthened. The only open item is
physical-device / instrumentation verification of the new recovery dialogs and persistent warning
(logic and compilation are verified). This remains a software assessment of a draft PR, not a claim of
survey-grade field readiness, and the PR is **not** merged.
