# Combined Phase 2 + GeoKit integration — verification and merge-candidate report

**Integration branch:** `integration/2026-12-04-combined-phase2-geokit-validation`
**Base:** `main` at `174a92d1` (*"Merge pull request #47 from PennStateCS/feature/ar-phase2-registration-finalization"*).
**Status:** draft merge candidate. **Not merged.** Final integration into `main` requires the maintainer's approval.

This report is the running record for the combined integration. It establishes the actual repository
state, records which branches carried unique pending development, how they were integrated, how
overlapping GeoKit/AR mathematics was assessed, and the verification evidence for the combined branch.

---

## 1. Actual repository state (established before any changes)

Fetched all remotes with `git fetch --all --prune --tags` on 2026-12-04. The references named in the
assignment were checked against the live remote; several had already advanced:

| Ref (assignment) | Live state on 2026-12-04 | Conclusion |
| --- | --- | --- |
| previous `main` `174a92d1…` | **current** `origin/main` HEAD — it *is* the merge of PR #47 | main already contains the finalization work |
| PR #47 `feature/ar-phase2-registration-finalization` | **MERGED** 2026-12-04 05:29Z | in main; 0 commits ahead of main — **no unique pending dev** |
| PR #45 `feature/ar-phase2-registration-quality` | **MERGED** 2026-12-03 | in main; 0 ahead, 28 behind — **no unique pending dev** |
| PR #48 `feature/ar-phase2-advanced-registration` | OPEN (draft), base `main`, 3 commits / 10 files | **ancestor of #49** (subsumed) |
| PR #49 `claude/laughing-thompson-hpizxy` | OPEN (draft), base `#48` (stacked), 23 commits / 50 files | unique pending dev (includes #48) |
| `feature/geokit-forward-development` | **no PR**, 27 commits / 61 files, base `main` | unique pending dev |

The assignment's caution — "do not assume that every branch listed above contains unique pending
development" — held: **two** of the five candidate branches (finalization, registration-quality) are
already merged and carry nothing unique, and a third (#48) is fully contained in #49.

### Ancestry facts

- `git merge-base --is-ancestor origin/feature/ar-phase2-advanced-registration origin/claude/laughing-thompson-hpizxy` → **true**. #49 is stacked on #48; integrating #49's tip subsumes #48 entirely.
- Merge-base of both `feature/geokit-forward-development` and `claude/laughing-thompson-hpizxy` with `origin/main` is `174a92d1` (current main). The two lines diverge independently from main; they share no commits beyond main.
- Both candidate lines are **0 commits behind** main, so each applies onto main with no rebase.

### Unique pending development to integrate

1. **`claude/laughing-thompson-hpizxy` (PR #49, subsumes #48)** — AR Phase 2 advanced registration.
2. **`feature/geokit-forward-development`** — GeoKit mathematics expansion (no open PR).

---

## 2. Integration structure

Created `integration/2026-12-04-combined-phase2-geokit-validation` from `origin/main` (`174a92d1`) and
merged the two lines with explicit (`--no-ff`) merge commits, preserving the original branches and PRs
(no force-push, no rebase of development branches, no PR closed):

1. `76df4db9` — Integrate `geokit-forward-development` (61 files; library-only, **touches no app code**).
2. `09373f94` — Integrate `#49` advanced registration (50 files; AR registration + `geokit-ar` + one `geokit-core/heading` addition).

Combined diff vs main: **110 files changed**.

### Conflict surface and resolution

The two lines' changed-file sets intersect in exactly **one** file:
`libs/geokit-core/api/geokit-core.api` (the committed Kotlin ABI dump). Git auto-merged it cleanly
because the two sides add declarations in disjoint alphabetical sections (`geometry`/`stats`/`survey`/…
from forward-development vs `heading` from #49). The auto-merge was **independently verified**: running
`./gradlew -p libs updateKotlinAbi` regenerated every `.api` from the actual compiled public API and
produced **no diff** against the merged files, so the merged ABI dump is byte-correct. `checkKotlinAbi`
passes on the combined branch. No other file conflicted; no manual conflict resolution was required.

---

## 3. Overlapping GeoKit / AR mathematics — assessment

Both lines add transform/rotation mathematics, so the overlap was assessed directly:

- **geokit-core `geometry`** (forward-development): `Rotation3` (quaternion rotation *representation* —
  axis-angle, Euler, slerp, compose, row-major matrix, `apply(v) = R·v`), `RigidTransform3` /
  `SimilarityTransform3` (transform *representations*: apply/inverse/compose/homogeneous), `PoseAveraging`
  / `PoseSmoother` (rotation/pose averaging and smoothing for AR drift). **No correspondence solver.**
- **geokit-ar `calibration`** (#49): `RigidCalibration` / `SimilarityCalibration` — the correspondence
  **solver** (Horn's method; `target = s·R·source + t`, R proper and row-major), consumed by the app's
  registration workflow.

**Finding:** these are *complementary layers* (core = transform algebra + pose statistics; ar =
correspondence registration solver), not two copies of one algorithm. There is no duplicated solver to
collapse, and rewriting the field-tested AR registration solver to route through the new core types in
an integration pass would be an unsafe, out-of-scope change. The one primitive they share is the
proper-rotation convention (both row-major, both `R·v`).

**Action taken (consolidation guidance → document + equivalence test):** added
`libs/geokit-ar/src/test/kotlin/.../calibration/RotationConventionParityTest.kt`, a cross-module parity
test that builds a rotation with core `Rotation3`, synthesizes exact control correspondences, and
asserts the AR solver recovers the *same* row-major rotation matrix (rigid and similarity, including a
known scale) to 1e-9. This pins the shared convention so the two modules cannot drift in handedness or
storage order. The test passes on the combined branch.

### Transformation-convention checks

- `ArFrames` change from #49 is purely **additive** (`invert()` 4×4 inverse, `cameraPosition()`
  `c = −Rᵀ·t`, same float expressions as the app code they replaced). The anchor East-Up-South ⇄ ENU
  flip is untouched.
- `HeadingMath` change is additive (`normalize180()`); existing heading math untouched.
- geokit-forward adds no app code and does not alter existing core/model files beyond
  `MeshMeasurements`/`MeshSpatialIndex` (extended, not reconvened).
- Row-major vs column-major: core `Rotation3`/transforms expose both orderings explicitly; AR
  calibration and the parity test use row-major consistently.

---

## 4. Verification evidence (combined branch)

Efficiency strategy per the assignment: targeted checks during integration, the comprehensive suite on
the final combined branch; prior per-branch evidence is reused only for unchanged generators, and all
integrated code is re-verified here.

### GeoKit libraries — `./gradlew -p libs test checkKotlinAbi` → **BUILD SUCCESSFUL**

- All modules compiled and tested: `geokit-core`, `geokit-gnss`, `geokit-ar`, `geokit-models`,
  `geokit-receiver-emlid`, and `geokit-jvm-smoke` (runtime-classpath smoke + `ArchitectureGuardTest`
  module-rule enforcement).
- `checkKotlinAbi` passes (ABI dumps match compiled public API).
- New cross-module `RotationConventionParityTest` passes (3 tests).
- Counts: **2088 tests run, 0 failures, 0 errors, 12 skipped.** The 12 skipped are all
  performance/benchmark baselines and timing tests (`CoreComputationBenchmark`,
  `NmeaThroughputBenchmark`, `BoundedNmeaLinesTest` throughput, `Iteration2Benchmark`,
  `GeometryBenchmark`/`GeometryCapacityBenchmark`/`GeometryPerformanceBaseline`,
  `SyntheticSpatialBenchmark`, `SimulationPerformanceBaseline`, `MalformedGlbRobustnessTest`) that are
  gated off by default to avoid flaky CI timings — not failures, and unaffected by the integration.

### GeoKit publishing + outside consumer — **BUILD SUCCESSFUL**

- `./gradlew -p libs publishAllPublicationsToLocalTestRepository` → local-only Maven repo published.
- `./gradlew -p libs/consumer-check test` → Kotlin examples + Java interop against the published
  artifacts pass.

### Room schema / migration

The combined branch changes **no** `@Entity`/`@Dao`/`@Database`/`Converters`/schema-JSON files relative
to main. `@Database version = 17` is unchanged, and `app/schemas/app.surrealar.data.local.db.AppDatabase/17.json`
is present and tracked (3→17 all committed). No new schema generation is needed; migration paths are
unchanged from current main and are exercised by the Robolectric migration tests in the app suite.

### App — `./gradlew testDebugUnitTest assembleDebug` → **BUILD SUCCESSFUL** (16m 11s)

- Unit + Robolectric suite: **2484 tests run, 0 failures, 0 errors, 4 skipped.** (+21 vs the
  pre-integration finalization baseline of 2463 — the new registration tests from #49:
  `RegistrationCandidateSuggestionsTest`, `RegistrationRecordComparisonTest`,
  `RegistrationVerificationReportTest`. The 4 skipped match the prior baseline.)
- Room migration paths are exercised by the Robolectric migration tests in this suite (schema unchanged
  from main — see above).
- Debug APK produced: `app/build/outputs/apk/debug/app-debug.apk` (74.3 MB).

### Lint — `./gradlew :app:lintDebug` → **BUILD SUCCESSFUL** (8m 47s)

- **0 new errors** (24 errors and 862 warnings filtered by `app/lint-baseline.xml`).
- 9 new (non-baseline) warnings, all advisory and all in files that **predate this integration** (the
  already-merged finalization work): `SetTextI18n` ×5 in the debug-only `DevelopmentFragment.kt`,
  `UsableSpace` ×2 and `UseKtx` ×1 in `RegistrationStorageBudget.kt` (the intentional bounded
  physical-space check), and `PluralsCandidate` ×1 in `strings.xml`. **None** points to the
  newly-integrated #49 or `geokit-forward-development` sources — the integration introduced no new lint
  findings. One stale baseline entry was reported as no-longer-present (non-blocking).

---

## 5. Results summary

| Check (combined branch) | Command | Result |
| --- | --- | --- |
| GeoKit libraries | `./gradlew -p libs test checkKotlinAbi` | **PASS** — 2088 run, 0 fail, 12 skipped (benchmarks); ABI matches |
| GeoKit publish | `./gradlew -p libs publishAllPublicationsToLocalTestRepository` | **PASS** |
| GeoKit consumer | `./gradlew -p libs/consumer-check test` | **PASS** (Kotlin + Java interop) |
| Cross-module parity | `RotationConventionParityTest` (geokit-ar) | **PASS** — 3 tests, rotation agrees to 1e-9 |
| App unit + Robolectric | `./gradlew testDebugUnitTest` | **PASS** — 2484 run, 0 fail, 4 skipped |
| Debug APK | `./gradlew assembleDebug` | **PASS** — `app-debug.apk` 74.3 MB |
| Room schema v17 | — | Unchanged from main; `17.json` present; migration tests pass |
| Android lint | `./gradlew :app:lintDebug` | **PASS** — 0 new errors; 9 advisory warnings, none in integrated code |

**Determination:** the combined branch builds, publishes and tests clean end-to-end, with the two
pending development lines consolidated, their one generated-file overlap verified byte-correct, and the
shared rotation convention pinned by a new equivalence test. It is a **verified merge candidate**.
Physical-device / AR-instrumentation UI verification (the recovery dialogs and persistent checkpoint
warning from the finalization work, and on-device AR registration) remains outside this JVM/Robolectric
pass, as noted in the finalization handoff. **Not merged** — awaiting maintainer approval.

---

## 6. Constraints honored

- **Not merged into main.** Draft merge candidate only; final integration awaits maintainer approval.
- Original branches and PRs preserved: no force-push of any development branch, no PR closed or deleted.
- No unrelated features and no next-phase work introduced: only the pending #49 and
  `geokit-forward-development` lines were consolidated, plus one cross-module equivalence test required
  by the overlap-consolidation step.
- Off-limits systems respected: NMEA/GNSS math, receiver connection logic, AR rendering, DB schema and
  the coordinate-capture workflow were not modified; the AR-frame and heading changes integrated from
  #49 are additive and leave existing conventions intact.
- No test weakened, skipped-as-passed, or tolerance loosened.
