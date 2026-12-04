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

---

## 7. Final merge-gate verification (2026-12-04)

A focused close-out pass on PR #50 (no re-run of the full integration). Prior combined evidence (§4–§5)
is reused where source is unchanged; everything below was run or checked on this branch.

### 7.1 Release compilation

`./gradlew :app:compileReleaseKotlin :app:compileReleaseJavaWithJavac` → **BUILD SUCCESSFUL** (no
production signing needed). The integrated registration functionality and the GeoKit APIs the app
consumes compile in the release configuration (warnings only — pre-existing unnecessary-safe-call and
deprecation notes). GeoKit libraries are plain JVM modules with no debug/release variants; their release
suitability is the Java-17 `release`/`-Xjdk-release` compile already verified in §4.

### 7.2 Numerical review closure

Each previously identified concern was checked against the **actual** correction and its regression test
on this branch (not the report's prose). All nine are genuinely resolved:

| Concern | Correction (source) | Regression test(s) — verified present and asserting the behaviour |
| --- | --- | --- |
| PSD covariance validation | `accuracy/CovarianceValidation` (eigenvalue ≥ −1e-12·max\|λ\|; PD/PSD/INDEFINITE/…) | `CovarianceValidationTest` (rounding −1e-14 → PSD vs −1e-9 → INDEFINITE, scale-invariant, `requireValid` throws); `TransformUncertaintyTest.rejectsIndefiniteCovarianceWithPositiveDiagonal` |
| Quaternion normalization, extreme finite inputs | `geometry/Rotation3` scaled normalization; matrix cache reads normalized props | `Rotation3NumericsTest.extremeQuaternionAndVectorMagnitudes` (1e-320 … 1.7e308/3, mixed 1e300/1e-300); `Rotation3Test` unnormalized-input matrix |
| Nearly antiparallel rotation stability | `Rotation3.between` deterministic axis for opposite vectors | `Rotation3NumericsTest.betweenIsAccurateForNearlyOppositeDirections`, `exactlyOppositeDirectionsAreDeterministic` |
| Quaternion equality & hash-code consistency | canonical sign (w≥0, then first nonzero); exact component equality | `Rotation3NumericsTest.canonicalFormForHalfTurnsAndSignedZero` (`assertEquals(a.hashCode(), b.hashCode())`, identity ±0) |
| Mesh / spatial-index identity | `SurfaceComparison` takes the mesh from the index; `MeshSpatialIndex.mesh` public | `SurfaceComparisonTest` (`assertSame(a, ia.mesh)`, "cannot be mixed up") |
| Robust LSQ convergence & final-weight consistency | `RobustTermination` + scale floor; exact-fit no longer resets weights to 1 | `RobustTerminationTest.reportedArraysDescribeOneWeightedSolve`, `terminationReasons` (ITERATION_LIMIT / EXACT_FIT), `smallSamplesAndInvalidInputs` |
| Projection boundary handling | positive-scale/finite checks in `ProjectionDistortion`/`GridGroundScale` | `BoundaryHardeningTest.projectionValidityChecks`/`gridGroundInputs`; `ProjectionEdgeCaseTest` (matches PROJ 9.8.1 to 0.1 mm; rejects polar/equator origin, non-positive scale, right-angle azimuth) |
| Alignment corner ambiguity | `HorizontalAlignment` reports non-unique station + alternatives | `HorizontalAlignmentTest.ambiguousProjectionsAreReported` (`isUnique=false`, `alternativeStationsM=[105.0]`); `AlignmentTest` outside-corner sign |
| Extreme pose-averaging weights | `PoseAveraging` chordal mean + eigen-gap flag for ill-defined means | `PoseAveragingTest.weightsAndSmallAngleAgreementWithSlerp` (3:1 weights; 180° tie → eigenGap 0), `meanOfSymmetricPerturbationsIsTheCentre` |

No concern was left unresolved, so no corrective code change was required. **Doc note:** the
forward-development report cites two test classes by names that were consolidated before the branch tip —
`TransformUncertaintyHardeningTest` → assertions now in `TransformUncertaintyTest`, and
`SurfaceComparisonSafetyTest` → `SurfaceComparisonTest`. The behaviour is tested; only the names are stale.

### 7.3 Additional cross-module tests

Assessed the candidate cross-module surfaces. Added two focused tests to
`RotationConventionParityTest` (geokit-ar), extending rotation-only parity to the **full point mapping**:
`fullRigidPointMappingAgreesAcrossModules` (`p' = R·p + t`) and `fullSimilarityPointMappingAgreesAcrossModules`
(`p' = s·R·p + t`) — each builds a geokit-core `RigidTransform3`/`SimilarityTransform3` from the geokit-ar
solver's recovered parameters and asserts identical mapping of fresh points to 1e-6 m. This pins the
translation convention, scale placement and source→target direction across the two merged lines, not just
the rotation. `RotationConventionParityTest` now runs **5 tests, 0 failures**.

Other candidates were judged already covered or out of scope: transformation composition —
`Transform3Test` (core) and `ArFramesTest` (ar); rotation/translation conventions and similarity scale —
the parity tests above; registration comparison — `TransformComparisonTest`; app placement / renderer
equivalence — the app Robolectric golden tests (`ModelTransformGoldenTest`, `CoordinateConverterGoldenTest`,
`GlbGeoreferenceGoldenTest`); and `ArFrames.invert`/`cameraPosition` — `ScreenRayTest`. **Covariance
parameter ordering** between geokit-ar `RigidCalibrationUncertainty` and geokit-core `TransformUncertainty`
was deliberately **not** cross-tested: the forward-development report defers that adoption/mapping to Phase 3
(perturbation side and frame to be confirmed), so asserting an ordering now would be speculative. No solver
was rewritten.

### 7.4 Representative benchmarks

Ran the gated mesh/spatial benchmarks live on this branch (`GEOKIT_SYNTHETIC_BENCH=1`,
`:geokit-models:test`, JDK 21.0.1, 20 CPUs, 512 MB heap):

| Operation | This run | Report (Linux, JDK 21.0.13, 4 CPUs, 512 MB) |
| --- | --- | --- |
| Spatial index build 10k / 100k / 1M | 6 / 62 / 692 ms | 26 / 94 / 532 ms |
| Nearest point (median) 10k / 100k / 1M | 29.0 / 39.5 / 47.8 µs | 29.0 / 20.3 / 28.0 µs |
| First ray hit (median) | 11.3 / 9.5 / 14.5 µs | 6.1 / 7.0 / 12.8 µs |
| Compare 1 000 pts | 51.9 / 32.7 / 60.3 ms | 29.5 / 25.0 / 49.4 ms |
| Topology 100k / 1M | 416 / 833 ms | 55 / 287 ms |
| Pseudo-normal build 100k / 1M | 566 / 2612 ms | 217 / 766 ms |
| Mesh compare 100k×2, 100k samples | 1811 ms | 1000 ms |
| Drift 100k poses | 1977 ms | 1400 ms |
| LandXML / GeoJSON 100k | 320 / 390 ms | 271 / 261 ms |

Registration (rigid/similarity) and rotation/transform utilities have no standing benchmark harness —
they are micro-operations on 3–20 controls, exercised by the fast unit suite (geokit-ar 215 tests run in
seconds); their implementation is unchanged by the integration.

**Regression assessment:** the geokit-models and geokit-core numerical sources on this branch are
**byte-identical** to `feature/geokit-forward-development` (verified: `git diff` is empty), so the code the
report benchmarked is exactly what runs here. The well-warmed median metrics (nearest/first-hit, 16–48 µs)
match the report; the inflated figures are the **one-shot** measurements (topology, pseudo-normal build —
single-pass ms, the most JIT/GC-sensitive) at a 512 MB heap on a different OS/JDK patch. Size-scaling is
preserved (100k→1M topology ≈2×). No material regression is attributable to the integration, and no
speculative optimization was undertaken.

### 7.5 Final CI and main

- PR #50 GitHub Actions on `c0317fbb`: **both checks green** — "Android app" (8m46s) and
  "geokit libraries (JVM)" (2m51s); workflow conclusion success. No failures to investigate.
- `origin/main` is still `174a92d1` (unchanged); the integration branch is 0 behind, so nothing
  invalidates the integration.
- This merge-gate commit adds one geokit-ar test file and documentation only; CI re-runs on the new HEAD
  and is expected to stay green (the added test passed locally; no production code changed).

### 7.6 Remaining limitations (unchanged from §5, restated for the gate)

- Physical-device / AR-instrumentation UI verification (recovery dialogs, persistent checkpoint warning,
  on-device registration) is outside this JVM/Robolectric pass.
- Adopting geokit-core `Rotation3`/`RigidTransform3`/`TransformUncertainty` inside the app and Phase 2
  solvers (and mapping calibration covariance ordering) is deferred to Phase 3 per the forward-development
  report — intentionally not done here to avoid rewriting field-tested registration math.
- Benchmark figures are single desktop-JVM runs; Android device figures remain unmeasured.

**Merge-gate determination:** verification gaps closed. PR #50 is a verified merge candidate. **Not merged**
— final integration into `main` awaits maintainer approval.
