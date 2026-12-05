# AR Phase 2 — Final Architecture Corrections: Verification & Merge Readiness

_Verification performed 2026-12-05 on Windows (JVM/Robolectric + on-device instrumented run on the
SM-X940). Every result below is from an executed run; nothing is reported as passing that was skipped or
not run. Exit codes were cross-checked against the test-result XML / device output, not trusted alone._

## Executive summary

| Item | Value |
|---|---|
| Repository | `PennStateCS/GPS-App` |
| Branch | `feature/ar-phase2-advanced-placement-integration` |
| Pull request | #52 (draft, base `main`) — **not merged; this report is a determination, not a merge** |
| Scope of this pass | Final architecture corrections: P1 data integrity (§6 migration fail-safe, §7 write-path integrity), P2 transaction architecture (§8), P3 regression (flaky Emlid test), P4 on-device verification, P5 docs |
| Commits added this pass | `2f323143` (§7), `0a665601` (§6), `60801d29` (P3), plus the doc commit carrying this report |
| Prior pass (already on branch) | `fc87a85c` (androidTest serialization pin so on-device `MigrationTest` runs) |
| Overall result | **PASS** — all executed suites green after one self-corrected iteration (see Defects) |
| Merge-readiness | **MERGE-READY WITH DOCUMENTED NON-BLOCKING LIMITATIONS** (see Final determination) |

Constraints honoured: branch not merged into `main`; no force-push; no survey data destroyed or installed
app data cleared; no silent reinterpretation of stored placements; untracked maintainer files
(`benchmarks/`, `scripts/bench/plan-*.txt`) preserved, not committed.

---

## 1. What was corrected this pass

### P1 — Data integrity

**§7 write-path integrity (`2f323143`).** Before this change, the save/edit paths resolved a placement
write-base from the stored canonical columns and silently fell back to a model default (or identity) when
those columns were *torn* (`Incomplete`: some NULL, some not) or *invalid* (`Invalid`: e.g. non-positive
scale). That turned an unreadable-but-present historical placement into a valid-looking pose and discarded
its unrecoverable EUS translation. Introduced `CanonicalWriteBase` (`Usable` / `Rejected`) via
`Coordinate.canonicalWriteBase`: `Present` → authoritative; `Absent` → caller's explicit default (the one
legitimate default-initialisation path); `Incomplete`/`Invalid` → **rejected, never defaulted**. Wired
through every write path (edit dialog refuses and prompts reset/reassign; the two save use-cases fail the
guarded save; model-readiness skips corrupt records). Removed the unsafe
`CanonicalPlacement.Companion.fromCoordinate` save-path helper.

**§6 migration fail-safe (`0a665601`).** `MIGRATION_18_19` now records every row the freeze step
*attempted* (model exists → the JOIN reached it) and verifies each was actually frozen before the
destructive scalar-column drop. A reached-but-unfrozen row means a conversion failure; dropping the scalar
columns would erase a recoverable placement, so the migration throws and Room rolls back — the v18 database
is preserved intact, with no default substituted. `PlacementResolution.resolve → CanonicalPlacement.of` is
total, so this never fires for current code; it is the structural net against a future non-total
conversion. Dangling-`modelId` rows are deliberately not guarded (their inert placement drop is the
established, test-pinned contract; guarding them would abort real field upgrades).

### P2 — Transaction architecture (§8): already satisfied

No change needed. The sole durable write path (`SaveModelMoveUseCase.saveJournaled` →
`CoordinateRepository.commitPlacementInGeneration`) already persists the **complete** canonical placement —
quaternion `w/x/y/z`, scale, EUS `x/y/z`, plus `updatedAt` — atomically with the durable operation receipt
and its registration-generation binding, in one guarded transaction. The scalar columns are gone (v19), so
there is no second representation to keep in step: the payload is complete by construction. Verified by
reading the write path; pinned by `CanonicalPlacementWriteTest` and the placement-commit tests.

### P3 — Regression: flaky Emlid lifecycle test (`60801d29`)

`ReceiverDeviceManagerTest › "real Emlid device polls, then stops every loop and socket on switch to
Generic"` was flaky: `EmlidReachDevice` set up its corrections socket on `Dispatchers.IO`, so the stop
assertion could observe a transiently-`connected` link — a cross-thread TOCTOU, not a product defect.
Injected the device's coroutine scope through the existing `newScope` seam so poll/corrections run inline
on `Dispatchers.Unconfined`, matching the manager's own scope. No production, connection or NMEA behaviour
changed.

---

## 2. Defects found and corrected during this pass

| # | Severity | Where | Defect | Correction |
|---|---|---|---|---|
| C-1 | High (data integrity, self-caught) | `MIGRATION_18_19` §6 guard (first draft) | The first guard keyed on `modelId IS NOT NULL`, so it aborted on dangling-model rows. That broke the pre-existing `fromVersion13_keepsEveryStoredValueByteIdentical` test and, worse, would have aborted real field upgrades for any database with a dangling `modelId` — dropping such inert placement is the established, shipped, test-pinned contract. | Re-scoped the guard to *freeze-attempted* rows (model exists); dangling-model rows follow the established drop contract. Full suite green afterward. |
| C-2 | Low (test compile) | `MigrationsRobolectricTest` | A raw-cursor read left the lambda parameter as a platform `Cursor!`, tripping Kotlin type inference (`CANNOT_INFER_PARAMETER_TYPE`, unresolved `getDouble`/`getString`). | Annotated the parameter type; matched the file's existing cursor idiom. |

Both were caught and fixed within this verification pass; neither reached a commit in defective form.

---

## 3. Executed verification

| Suite / check | Command | Result |
|---|---|---|
| Full app unit suite | `:app:testDebugUnitTest` | **PASS** — 354 classes, **2533 tests, 0 failures, 0 errors, 4 skipped** (counts aggregated from result XML) |
| Migration tests (JVM, real SQLite via Robolectric) | `--tests MigrationsRobolectricTest` | **PASS** — 11/11, 0 skipped |
| Write-path tests | `--tests CanonicalPlacementWriteTest` | **PASS** — 11/11 |
| Receiver lifecycle (P3) | `--tests ReceiverDeviceManagerTest` | **PASS** — 11/11 |
| P3 non-flakiness | `--tests ReceiverDeviceManagerTest --rerun-tasks` ×5 | **PASS — 5/5** forced reruns green |
| On-device migration (P4) | `:app:connectedDebugAndroidTest -P…class=…MigrationTest` on SM-X940 | **PASS** — 6/6, 0 failures on SM-X940 (Android 17); real Android SQLite, own test DBs (installed survey data untouched) |
| Debug APK | `:app:assembleDebug` | **PASS** — `app-debug.apk` produced |
| Release compile | `:app:compileReleaseKotlin` | **PASS** |
| Lint | `:app:lintDebug` | **PASS** — BUILD SUCCESSFUL, 0 new errors (24 pre-existing errors are `lint-baseline.xml`-filtered; one baselined entry no longer reproduces) |

GeoKit libraries were **not** modified this pass (all changes are under `app/`), so the `libraries` CI job
is unaffected; no `-p libs` run was required.

---

## 4. Non-blocking limitations (carried, documented)

1. **Registration apply stays heading/yaw + ENU translation.** Full-3D rigid (E) and similarity (F)
   registration remain computed-and-surfaced *diagnostics*, never applied — the maintainer decision of
   2026-12-04. Not a defect; a deliberate conservatism for field use.
2. **Direct gesture placement UI is deferred** (button-panel controls remain). Explicitly out of scope; to
   be done conservatively on-device after this branch merges.
3. **Production operator access to recovery controls (O-3, carried from the 2026-12-03 validation).** The
   storage-budget / obsolete-journal / orphan-cleanup actions are gated behind `BuildConfig.DEBUG`. Field
   testers run debug builds, where the controls exist; must be surfaced before a production release.
4. **The §6 abort path is unreachable by construction today.** Conversion is total, so the fail-safe cannot
   be triggered by seeded data; it is validated indirectly (convertible placement is proven preserved;
   dangling-model migrates without abort). This is intentional defensive code, not dead code to remove.
5. **P6 optional items not implemented this pass:** advanced registration diagnostics (§21–23), the Android
   runtime-API compatibility guard (§24–25), registration uncertainty reporting. Tracked as follow-ups.

None blocks merging the data-integrity and regression corrections of this pass.

---

## 5. Final determination

**MERGE-READY WITH DOCUMENTED NON-BLOCKING LIMITATIONS.**

The P1 data-integrity corrections (§6, §7) and the P3 regression fix are complete, tested and committed;
P2 (§8) is confirmed already-satisfied; the full unit suite and all targeted suites are green, the P3 test
is demonstrably non-flaky, and the migration change is verified on real Android SQLite (on-device result in
§3). The remaining items are deliberate, documented limitations, not defects.

As instructed, **this branch is not merged into `main`** and no force-push was performed — this report
records the determination only. Merge is the maintainer's decision.
