# GeoKit foundations (PR #51): final verification, corrections and merge preparation

This report covers the merge-preparation review of branch `feature/geokit-phase3-6-foundations` (draft PR #51).
It records what was checked, what was wrong, what was corrected and how it was tested. "Merge-ready" here means the
libraries are correct and tested on the JVM to the standard below. It does **not** mean field- or device-verified:
nothing on this branch has run on an Android device or been integrated into the app, and no survey-grade accuracy is
claimed.

## 1. Repository state

| Item | Value |
|---|---|
| Branch | `feature/geokit-phase3-6-foundations` |
| PR | https://github.com/PennStateCS/GPS-App/pull/51 (draft, not merged) |
| Base | `main` at `ef1a458` (PR #50). `main` had not advanced at the time of this review, so no integration was needed. |
| Review start | `824a665` |
| Review end | `d1a41c0` (last code/doc change verified by the full suite); this report is committed after it and changes documentation only |
| Commits on the branch since `ef1a458` | 34 before this report (12 in this review) |
| Diff against `ef1a458` at `d1a41c0` | 66 files, +9836 / −27 |
| Repository instructions | No repository-level instruction file. `libs/ARCHITECTURE.md` and the module conventions apply: explicit API mode, committed ABI dumps, no logging, `IllegalArgumentException` for invalid arguments, typed results for unavailable data. |
| Android app, Room, Filament, ARCore, GNSS receiver code | Not modified |

## 2. Findings

Severity: **High**, a wrong answer through the normal API or an unsafe default. **Medium**, a wrong answer or
unbounded resource use on valid but unusual input. **Low**, misleading naming or documentation.

| Severity | Component | Finding | Correction | Regression test | Commit |
|---|---|---|---|---|---|
| High | `GeoreferenceValidationResult` (core) | A FRAME_MISMATCH ERROR still returned an executable `LocalApproximation` as `plan`, so a caller that ignored the issues placed the model in the wrong frame. Orthometric and site heights on a projected grid were only WARNING/INFO. | Any ERROR now makes `plan` a `PlacementPlan.Blocked`; `executablePlan` and `placementPipeline()` return null. `diagnosticPlan` keeps the calculation for display. Plan constructors are internal. Vertical datums that block geodetic placement are ERRORs. | `GeoreferenceFailSafeTest` (6 §5 tests); `GeoreferenceValidationTest.frameMismatchIsAnErrorAndNothingIsTransformed` (contract corrected, see §2.1) | 797c82a |
| High | Frame/epoch checks (core) | Frames were compared as raw trimmed strings. "NAD83(2011)" and "nad83-2011" were treated as different, epochs were not compared at all, and static and dynamic frames were not distinguished. | `FrameCompatibility` resolves labels to `ReferenceFrame` (id or display name, case and punctuation ignored, never guessed). It reports `FrameRelation` (same, alias, different, unrecognised) and `EpochRelation` (match, within/beyond tolerance at a 0.1 m/yr site-speed bound, missing, not applicable), plus the frame kind and the WGS 84 ensemble. Nothing is transformed. | `GeoreferenceFailSafeTest.frameLabelsResolveWithoutGuessing`, `staticAndDynamicFramesAndEveryEpochCase`, `epochAndFrameIssuesHaveTheirSeverities` | 797c82a |
| High | Plan → pipeline (core) | There was no path from a validated plan to `ModelPlacementPipeline`. `ModelPlacementPipeline.of` stays in grid coordinates, so building the renderer transform from it would have left out the grid → ENU stage (convergence, combined factor). | `GeoreferenceValidationResult.placementPipeline(...)` builds the stages with the grid → ENU map included, and refuses blocked plans. `of` is documented as target-frame only. | `GeoreferenceFailSafeTest` §7 tests (5). Mutations confirmed: removing the grid → ENU map fails 3 tests; doubling the unit conversion fails 1. | 797c82a |
| Medium | `AbsoluteOrientation.rigid` (core) | On exact data with nearly collinear points (a 30 m line, one point 0.1 mm off it), the rotation was 2.9·10⁻⁶ off. Horn's eigenproblem squares the conditioning. `RigidCalibration` (ar) was 7·10⁻¹² off. A tie of the largest eigenvalues (ambiguous optimum) was not detected. | Three guarded Gauss–Newton steps, as in `RigidCalibration` (now 8·10⁻¹²). Null for an ambiguous optimum. | `RigidSolverEquivalenceTest` (4), `RansacTest.absoluteOrientationIsAccurateForNearlyCollinearPoints` | c2998d0 |
| Medium | `CalibrationUncertaintyBridge.toCore` (ar) | Rejected an input `CovarianceValidation` accepts: a −10⁻¹³-relative eigenvalue on a levelled axis came out at −5.9·10⁻⁶, against a tolerance of 9.5·10⁻⁸, about an origin 4.5·10⁶ m away. The congruence scales it by the lever arm squared. | New `CovarianceValidation.clampRoundingNegative` (zeroes only rounding-level negative eigenvalues; material violations still throw), applied before the congruence. | `CalibrationUncertaintyBridgeTest.conversionStaysValidForRankDeficientAndRoundingNegativeInputAtFarOrigins`, `CovarianceValidationTest.clampRoundingNegativeZeroesOnlyRoundingLevelEigenvalues` | 61b5bfb |
| Medium | `RobustPredicates.orient3d`, `incircle` (core) | The stage-A error bounds assume no underflow. With coordinates near 10⁻¹⁰⁸ the products underflow, and orient3d returned the wrong sign in 207 of 114 230 fast-path cases (checked against exact rational arithmetic). | Exact path when a nonzero coordinate difference is below 2⁻³⁰⁰ (orient3d) or 2⁻²²⁵ (incircle), which keeps every nonzero product normal. orient2d needs no guard: one exact subtraction of two monotonically rounded products. | `RobustPredicatesTest.underflowingAndOverflowingInputStillGivesExactSigns` (fails without the guard) | 5c9d5a6 |
| Medium | `MeshTiling.build` CLIP (models) | Every bounding-box cell of a triangle was clipped, including the empty cells of a diagonal sliver, and `maxTiles` never triggered for empty cells. A 100 km sliver at 1 m tiles meant 10¹⁰ cell visits. | `maxCellVisits` (default 10⁸), checked before clipping. | `MeshTilingTest.clippingWorkIsBoundedForALongDiagonalSliver` | da046fd |
| Medium | `SurfaceEarthworks` plan grid (models) | (Triangle, cell) entries were counted in `Int` with no limit. Widely varying triangle sizes could overflow the prefix sums or exhaust memory. | Counted in `Long`, refused above 10⁸ before allocation. | `SurfaceEarthworkTest.planGridWorkIsBoundedForWidelyVaryingTriangleSizes` | 9e24960 |
| Medium | `GeoJsonWriter` (models) | Winding was decided on unrounded coordinates, so rounding could flip a ring against the right-hand rule. LineStrings and rings that rounding collapsed were written degenerate. | Winding is decided on rounded coordinates. Collapsed LineStrings (fewer than 2 distinct points) and collapsed rings (fewer than 3, or zero area) are refused. | `GeoJsonWriterTest.roundingThatCollapsesGeometryIsRefusedNotWritten`, `windingIsDecidedOnTheRoundedRing` (3000 random rings; fails with unrounded winding) | 61bc934 |
| Medium | `Corridor.section` (models) | A swath reaching the centre of curvature (1 + κ·o ≤ 0) produced areas and a Pappus factor with no meaning. | `CorridorSectionIssue.OFFSET_BEYOND_RADIUS`; the section is incomplete and skipped by `volumes`. | `CorridorTest.swathReachingTheCentreOfCurvatureIsFlagged` (left and right arcs, swath ≥ radius, and just inside) | 9b03435 |
| Low | `Ransac.run` refit (core) | Equal-score re-fits could alternate between two inlier sets. Bounded by `refitRounds`, but the returned model depended on its parity. | Stop at the first repeated inlier set. | `RansacTest.alternatingEqualScoreRefitsStopAtTheFirstRepeat` (fails without the fix) | adbec87 |
| Low | GeoJSON collection bbox (models) | Computed as min/max longitude, so a set straddling ±180° got a 358° box. | Smallest longitude interval; west > east when it crosses the antimeridian (RFC 7946 §5.2). | `GeoJsonWriterTest.collectionBboxCrossesTheAntimeridianWhenThatIsSmaller` | 61bc934 |
| Low | `ExtentDistortionReport.localApproximationSufficient` (core) | The name implied a guarantee; the check is the maximum over samples. | Renamed `sampledMaxErrorWithin` (new on this branch, no external users); documented as sampled. | `ExtentDistortionTest.sampledMaximumUnderestimatesTheDenseMaximumOnlySlightly` (dense/sparse ratio 1.0) | 284554a |
| Low | `PlacementStageRole.TARGET_PLACEMENT` (core) | Documented as "into a consumer frame", but `toTarget` and `withWorkingOrigin` assume it stays in the working frame. | Documented as a working-frame stage; maps into device world belong after `toWorking`. | Covered by `GeoreferenceFailSafeTest.inverseAndRebaseKeepAbsolutePositionsAndMillimetreAdjustments` | 797c82a |

### 2.1 Tests changed (contract corrections, not weakening)

- `GeoreferenceValidationTest.frameMismatchIsAnErrorAndNothingIsTransformed` asserted the defect: that `plan` is
  `LocalApproximation` despite the ERROR. It now asserts `Blocked`, a null `executablePlan`, and the old plan still
  available as `diagnosticPlan`.
- `orthometricHeightsBlockGeodeticPlanningWithoutInventingAGeoid` and `missingProjectionIsAnError` now find
  `Unavailable` under `diagnosticPlan` (with `plan` = `Blocked`). The ORTHOMETRIC_HEIGHTS severity is asserted as
  ERROR.
- `cleanSmallSiteGetsOneAffinePlacement...` passes the working frame as a typed `FrameEpoch`.

No tolerance in an existing test was loosened. New tolerances are justified where they are set. Examples: 2·10⁻⁷
relative for the single elevation factor (≤ 1.6·10⁻⁷ at 300 m), ε·(|o − c|/|q − c|)² for lever-arm cancellation in the
bridge, and 10⁻¹⁰/10⁻⁸ m for solver equivalence with lever arms ≤ 120 m and offsets ≤ 500 m.

## 3. Mathematical verification

"Independent" means a separate implementation or exact arithmetic, not the code under test.

| Capability | Reference method | Expected | Observed | Tolerance | Result |
|---|---|---|---|---|---|
| Plan → pipeline, feet + glTF axes, 1.5° convergence | Exact map: georeferencing → inverse projection → `LocalEnu` (independent of the affine plan) | ≤ sampled distortion | ≤ 5 mm over 200 random points; composite = plan affine to 10⁻⁹ m | 5 mm | Pass |
| Grid- vs ground-length models in ENU | Combined factor at the plan's reference height | 60·cf/cfc m; 60/cfc m | Matched | 1.2·10⁻⁵ m (2·10⁻⁷ rel.) | Pass |
| Embedded + pivot + registration | Independent composition: embedded, then exact map, then adjustment, then registration | Same point | ≤ 5 mm | 5 mm | Pass |
| Rebase and inverse | Absolute target coordinates; `toModel(toTarget(p))` | Unchanged; p | 10⁻⁹ m; 1 mm adjustment exact | 10⁻⁹ m | Pass |
| Rigid solvers | `RigidCalibration` vs `AbsoluteOrientation` (different eigensolvers), and exact truth | Same optimum | Rotation 10⁻¹⁰, translation 10⁻⁸ m (300 sets); near-collinear 8·10⁻¹² vs truth | as stated | Pass |
| orient3d/incircle under underflow | Exact rational (Python `fractions`) during diagnosis; BigDecimal in the test | Exact sign | Fast path wrong 207/114 230 before; 0 after | Exact | Pass after fix |
| Covariance bridge at far origins | Calibration's own propagation (centred form) | Same covariance | Agreement within ε·(lever ratio)² | 10⁻⁵ rel. | Pass |
| Sampled distortion maximum | 41 × 41 dense lattice | ≥ sampled | Ratio 1.0 (maximum at a corner) | < 1.05 | Pass |
| Epoch bound | 0.1 m/yr × Δt | 5 mm at Δt = 0.05 yr | 5 mm | 10⁻¹² m | Pass |
| Earlier capabilities | As in the foundations report §4 (40-digit Krüger series, PROJ 9.8.1, A&S tables, mpmath, AR(1) closed forms) | — | Unchanged | — | Pass |

## 4. API architecture

Changes in this review (the branch's APIs are new and not yet used by the app or external consumers):

- `PlacementPlan`: constructors internal. New `Blocked(blockingIssues, diagnostic)`. New sealed interface
  `ExecutablePlacementPlan`, implemented by `TangentPlane` and `LocalApproximation`.
- `GeoreferenceValidationResult`: `diagnosticPlan`, `errors`, `warnings`, `severityOf`, `executablePlan`,
  `frameCompatibility`, `placementPipeline(...)`, `georeferencing`.
- `GeoreferenceValidation.validate`: `workingFrameId: String?` replaced by `workingFrame: FrameEpoch?` (breaking, for
  correctness).
- New issue codes: `EPOCH_DIFFERS`, `EPOCH_MISMATCH`, `FRAME_ALIAS`, `FRAME_UNRECOGNISED`, `FRAME_ENSEMBLE`,
  `WORKING_FRAME_UNSPECIFIED`.
- New: `FrameCompatibility`, `FrameRelation`, `EpochRelation`, `CovarianceValidation.clampRoundingNegative`,
  `CorridorSectionIssue.OFFSET_BEYOND_RADIUS`, `MeshTiling.build(maxCellVisits)`.
- Renamed: `ExtentDistortionReport.localApproximationSufficient` → `sampledMaxErrorWithin`.
- Unchanged: `ModelGeoreferencing`, `FrameEpoch` (both on `main` before this branch), and every API the app uses.
  geokit-core still has no Android dependency, and module dependencies are unchanged.

**Duplicate rigid solvers.** Both are kept. `RigidCalibration` (ar) is the app's registration API, with exceptions,
residual reports and diagnostics. `AbsoluteOrientation` (core) is the generic primitive RANSAC needs, and core cannot
depend on ar. They now share the refinement, and `RigidSolverEquivalenceTest` holds them to the same optimum.

**Similarity uncertainty (§10): deferred.** No core-convention covariance for scale-estimating registration
(`SimilarityCalibration`). It needs a derived Jacobian for the extra scale parameter and its own Monte Carlo check.
The design documents state this.

## 5. Verification results

Verified commit: `d1a41c0`. Each count is read once from the JUnit XML of its own module (no double counting).

Commands, run in this order from the repository root:

1. `./gradlew --no-configuration-cache -p libs test --rerun checkKotlinAbi publishAllPublicationsToLocalTestRepository`:
   BUILD SUCCESSFUL, 41 s wall. This covers every library module's tests, the ABI check and the local publication.
2. `./gradlew --no-configuration-cache -p libs/consumer-check test`: BUILD SUCCESSFUL, 14 s wall. It builds against the
   artefacts published in step 1.

| Test suite | Exact command | Passed | Failed | Skipped | Duration (sum of test times) |
|---|---|---|---|---|---|
| geokit-core | 1 | 767 | 0 | 1 | 21.4 s |
| geokit-ar | 1 | 276 | 0 | 0 | 4.2 s |
| geokit-gnss | 1 | 560 | 0 | 4 | 35.4 s |
| geokit-models | 1 | 347 | 0 | 7 | 28.4 s |
| geokit-receiver-emlid | 1 | 267 | 0 | 1 | 7.9 s |
| geokit-jvm-smoke | 1 | 2 | 0 | 0 | 0.5 s |
| consumer-check | 2 | 34 | 0 | 0 | 0.9 s |
| **Total** | | **2253** | **0** | **13** | |

Total 2266 tests (2253 passed, 13 skipped), against 2236 (13 skipped) at `824a665`. The +30 are the new tests of this
review: core +19, ar +5, models +6. The 13 skips are unchanged by this branch. Ten are opt-in benchmarks and baselines
(`CoreComputationBenchmark`, `NmeaThroughputBenchmark`, `BoundedNmeaLinesTest` throughput, `Iteration2Benchmark`,
`GeometryBenchmark`, `GeometryCapacityBenchmark`, `GeometryPerformanceBaseline`, `NearestSearchBenchmark`,
`SyntheticSpatialBenchmark`, `SimulationPerformanceBaseline`). Three are pre-existing skipped tests:
`NmeaFuserTest` (GSV numbered jointly across signals), the `NmeaComprehensiveTest` placeholder, and
`MalformedGlbRobustnessTest`. `checkKotlinAbi` passed with the updated dumps for geokit-core and geokit-models.

### 5.1 CI

A file cannot record the CI result of the commit that contains it. The GitHub Actions results for the final commit
(this report's) are recorded in the PR #51 handoff. Results for earlier commits are not carried over.

## 6. Performance

- Predicates: the new exact-path guard costs nothing for site-sized coordinates (the check is one comparison per
  difference). It routes only differences below 2⁻²²⁵ to BigDecimal.
- Tiling and earthwork limits are counts checked before allocation; no change for normal input.
- RANSAC refit cycle detection keeps one hash set of inlier sets, at most `refitRounds` + 1 entries.
- The k-nearest benchmark (best-first vs depth-first within ±15 %) and other benchmarks in the foundations report were
  not re-run; no code they measure changed.

## 7. Documentation

Updated: `docs/development/geokit-capability-matrix.md` (roadmap phases, new verification and limits),
`geokit-phase3-6-foundations-report.md` (phases, fail-safe contract, §12), `geokit-advanced-placement-android-design.md`
and `geokit-phase3-integration-design.md` (fail-safe flow, `placementPipeline`, frame/epoch errors, roadmap phase per
step). Roadmap phases: 1 model interaction stabilization; 2 precision placement and survey registration;
3 authoritative georeferenced model integration; 4 advanced registration and tracking; 5 professional surveying and
construction tools; 6 large-scale and multiple-model AR.

## 8. Outstanding limitations

**Blocked**
- IFC georeferencing against the specification text (workstream K). On the final retry the buildingSMART hosts were
  refused by the environment's network proxy (HTTP 403). The only reachable copy was in a repository outside this
  session's access scope, so it was not used. The IFC reader is unchanged and unverified against the specification.

**Deferred (by decision)**
- Similarity (scale) registration uncertainty in the core convention.
- Frame transformations and velocity models between a model's frame and the session frame. Validation reports
  incompatibility; it does not transform.
- A guaranteed (not sampled) bound on single-affine placement error between samples.
- Splitting GeoJSON segments at the antimeridian.

**Known limits of the implementation (documented)**
- The corridor radius check uses the curvature at the section's station; on a spiral, sections near the radius can
  still overlap their neighbours.
- The epoch bound uses a fixed 0.1 m/yr maximum site speed, which is conservative almost everywhere.
- The uncertainty bridge is first order.

**Not verified in the field (out of scope for merge readiness)**
- Nothing on this branch has run on an Android device, with ARCore, Filament or a GNSS receiver, or at a site. Every
  integration step in `geokit-phase3-integration-design.md` needs its own device verification.

## 9. Determination

**Merge-ready with documented non-blocking limitations**, provided CI on the final commit passes (see §5.1).

Basis: every finding above is corrected and has a regression test, and the mutation-checked tests fail without their
fixes. The full suite passes at `d1a41c0` (2253 passed, 0 failed, 13 pre-existing skips). The ABI dumps match and the
local publication and consumer check succeed. No app code changed. The limitations in §8 do not affect the
correctness of what the libraries provide:
- the IFC specification check is blocked by network access;
- similarity uncertainty and frame transformations are deferred by decision;
- the remaining limits are documented in the API.

This is merge readiness for a library foundation. It is not field or device readiness: integration into the app and
verification on devices and at sites remain to be done, step by step, as in
`docs/development/geokit-phase3-integration-design.md`.
