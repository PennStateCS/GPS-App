# GeoKit forward development report

Branch: `feature/geokit-forward-development`, started from `main` at `174a92d`.

This branch is independent of the AR Phase 2 verification branches (PR #48, PR #49). It does not change those
branches, the Room schema, the placement transaction or the app UI. Everything here is library mechanism in GeoKit,
with tests, so that later phases can adopt it once Phase 2 is verified.

## Scope and principles

- **Mechanism only.** Wording, thresholds and policy stay in the app (see `libs/ARCHITECTURE.md`). Library results
  carry their values; the caller decides what they mean.
- **Explicit conventions.** Every API states its units, frames, rotation direction, matrix layout and angle order.
- **Double precision throughout.** Non-finite inputs are rejected with `IllegalArgumentException` or reported as
  "not available". They are never silently propagated.
- **Scale-aware tolerances.** Singularity and degeneracy tests are relative to the magnitude of the input.
- **Fit is not accuracy.** A small residual describes internal consistency only. It is never reported as positional
  accuracy, and nothing here claims survey-grade results.

## Overlap with Phase 2 work awaiting verification

Phase 2 (PR #48, PR #49) adds code that does not exist on `main`. To avoid two diverging copies, this branch does not
reimplement it:

| Phase 2 item | Location in Phase 2 | Treatment here |
|---|---|---|
| Control geometry assessment and candidate assistance | `geokit-ar/calibration` | Not duplicated. Workstream D builds on it only after merge. |
| Similarity calibration and scale review | `geokit-ar/calibration` | Not duplicated. `SimilarityTransform3` here is the generic transform type; a later change can route the solver output into it. |
| `ArFrames.invert`, `ScreenRay`, `CameraOptics`, `HeadingMath.normalize180` | `geokit-ar`, `geokit-core` | Not duplicated. Rebase this branch after Phase 2 merges and drop any overlap at that point. |

## Capability table

| Workstream | Capability | Intended future phase | Status | Verification | Commit |
|---|---|---|---|---|---|
| A | `Vector3`: finite double 3-vector with overflow-safe norm | Phase 3 foundations | Completed | `Transform3Test.vectorBasics` | see git log |
| A | `Rotation3`: unit quaternion (w ≥ 0), active, right-handed; compose, inverse, apply | Phase 3 foundations | Completed | `Rotation3Test` (200 Rodrigues cross-checks, associativity) | see git log |
| A | Row- and column-major 3×3 matrices; Shepperd matrix → quaternion with orthonormality and det check | Phase 3 foundations | Completed | All four Shepperd branches, half turns, 1e-12 rad; reflections and scaled matrices rejected | see git log |
| A | Axis-angle and rotation vector, accurate near 0 and π | Phase 3 foundations | Completed | Angles 1e-15 … π | see git log |
| A | Euler angles: all 12 Tait–Bryan sequences, intrinsic and extrinsic, explicit gimbal-lock flag | Phase 3 foundations | Completed | 1 200 round trips; ±90° lock; yaw-pitch-roll against explicit Rz·Ry·Rx | see git log |
| A | Angular distance, slerp (shortest path), `between(from, to)` including opposite vectors | Phase 3, drift (I) | Completed | Interpolated angles exact to 1e-12 | see git log |
| A | `RigidTransform3`, `SimilarityTransform3`: apply point, vector, normal; inverse; compose; relative; rebase about local origins | Phase 3 foundations | Completed | Round trips; UTM-magnitude rebasing to 1e-8 m | see git log |
| A | 4×4 homogeneous matrices, row- and column-major, with projective-row validation | Phase 3 foundations | Completed | Layout and translation positions checked | see git log |
| A | `NormalTransform`: cofactor normal transform for general linear maps (non-uniform scale, reflection) | Model import (G) | Completed | Matches transformed triangle normals; singular → null | see git log |
| B | `TransformUncertainty`: first-order propagation of 6×6 rigid or 7×7 similarity parameter covariance (target-frame perturbations) plus independent point covariance to a transformed point | Phase 3 registration uncertainty | Completed | Yaw lever-arm closed form; 200 000-sample Monte Carlo with correlated parameters within 2 % | see git log |
| C | `RobustStatistics`: median, type-7 quantile, MAD, normal-consistent MAD σ, robust z-scores | Phase 3 registration QA | Completed | Hand-computed values; σ recovered to 1 % from 200 000 normal samples; 4.5e6-offset data | see git log |
| C | `RobustLoss.Huber` (k = 1.345) and `RobustLoss.Tukey` (c = 4.685) weight functions | Phase 3 registration QA | Completed | Closed-form weights | see git log |
| C | `RobustLeastSquares.fit`: IRLS over the existing QR solver; Tukey started from Huber; zero-weight rows keep residuals | Phase 3 registration QA | Completed | Three gross outliers on a 30-point line flagged exactly; ≥10× closer to truth than least squares; exact fits terminate | see git log |
| C | `ResidualDiagnostics`: leverage, internally standardized and leave-one-out residuals | Phase 3 registration QA | Completed | Leave-one-out matches explicit refits to 1e-10; Σh = p; leverage-1 cases reported as unavailable | see git log |
| F | `Geometry3`: closest point and distance on line, segment and triangle (all Voronoi regions, degenerate fallback); skew-line closest points | Phase 3 deviation, G | Completed | 300 random triangles checked against a dense barycentric search; degenerate cases | see git log |
| F | `Plane3`: signed distance, projection, plane through points | Phase 3 | Completed | Hand-computed values | see git log |
| F | `GeometricFit`: orthogonal-regression line and plane fits; flatness (RMS, max, peak-to-valley); conditioning; plumbness from vertical | Phase 3 as-built checks | Completed | Tilted plane at UTM magnitudes: RMS ≤ RMS about the true plane; 12 mm lean over 6 m gives 1:500 | see git log |
| F | `SymmetricEigen3`: cyclic Jacobi eigen-decomposition (ascending values, right-handed vectors) | Support | Completed | 200 random spectra to 1e-12 | see git log |
| F | `PolylineAlignment`: station and offset (right positive), end extrapolation flags, outside-corner handling, `pointAt` inverse | Phase 3 stakeout | Completed | Sign conventions, ends, corner; 200-point round trip to 1e-8 m on 4.4e6 m grid values | see git log |
| E | `ProjectionDistortion`: point scale (k and h), conformality self-check, meridian convergence for any `SpcsProjection` including UTM | Phase 3 georeferenced models | Completed | UTM against Snyder series (k to 2e-9; γ to 1e-8° within 1° of the CM); exact 0.9996 and γ = 0 on the CM; LCC k = 1 on both standard parallels and γ linear in Δλ, independent of latitude | see git log |
| E | `GridGroundScale`: elevation factor (Gaussian mean radius, ellipsoidal height), combined factor, grid ↔ ground distances, scaled site coordinates about a project origin | Phase 3 georeferenced models | Completed | Closed forms; 1 ppm per 6.4 m; round trips | see git log |
| I | `PoseAveraging`: weighted chordal mean rotation (Markley), sign-invariant; rotation and translation spread; eigen-gap flag for ill-defined means | Phase 3 drift monitoring | Completed | Symmetric perturbations recover the centre; coaxial closed form to 1e-14; 180° tie gives gap 0; large-coordinate translations | see git log |
| I | `PoseSmoother`: exponential smoothing on SO(3) × R³ with time constant, reset on relocalization jumps, time-order checks | Phase 3 drift monitoring | Completed | α = 1 − e^(−Δt/τ) exact; jump reset; convergence | see git log |
| G | Closest point on triangle and mesh (existing `MeshTriangle.closestPoint`, `MeshSpatialIndex.nearestPoint`) | — | Already on `main` | Existing tests | baseline |
| G | `SurfaceComparison`: point-to-surface distance with a sign only where it is well defined (face interior); summary with RMS, median, P95, max, within-tolerance count, unmatched count, mean signed offset | Phase 3 as-built comparison | Completed | Above, below, diagonal and outer-edge cases at projected coordinates; hand-computed statistics | see git log |
| H | `SyntheticSpatialBenchmark`: generated terrain at 10k, 100k and 1M triangles; build, nearest point, first hit, 1 000-point comparison; brute-force cross-check | Phase 3 sizing | Completed | Run once locally (results below); skipped in CI unless `GEOKIT_SYNTHETIC_BENCH` is set | see git log |
| J | Reference cases catalog: independent references used by the tests (see "Reference cases" below) | All phases | Completed | Each test cites its reference | see git log |
| K | `docs/development/geokit-frames-and-conventions.md`: frame diagram, transform and grid/ground diagrams, conventions and statistics vocabulary | All phases | Completed | Reviewed against `ArFrames`, `LocalEnu` and the new KDoc | see git log |
| L | `docs/development/geokit-format-research.md`: IFC, LandXML, LAS/LAZ, E57, OBJ, glTF, 3D Tiles, GeoJSON, GeoPackage | Phase 4 planning | Completed (research notes) | Not re-checked against specification texts in this session; marked as such | see git log |
| M | Shared Jacobi eigen solver (3×3 and 4×4); explicit API and ABI dumps for every new type; no new dependencies | — | Completed | ABI checks pass | see git log |

## Verification log

| Date | Command | Result |
|---|---|---|
| 2026-12-04 | `./gradlew -p libs :geokit-core:test --tests '*geometry*'` | 18 tests passed |
| 2026-12-04 | `./gradlew -p libs :geokit-core:updateKotlinAbi :geokit-core:check` | Passed (includes the ABI check) |
| 2026-12-04 | `./gradlew -p libs :geokit-core:check` after Workstream C | 582 tests, 0 failures, ABI check passed |
| 2026-12-04 | `./gradlew -p libs :geokit-core:check` after Workstream F | 590 tests, 0 failures, ABI check passed |
| 2026-12-04 | `./gradlew -p libs :geokit-core:check` after Workstreams E and I | 597 tests, 0 failures, ABI check passed |
| 2026-12-04 | `./gradlew -p libs :geokit-core:check` after Workstream B | 600 tests, 0 failures, ABI check passed |
| 2026-12-04 | `./gradlew -p libs :geokit-models:check` after Workstreams G and H | 269 tests, 0 failures, 5 skipped (benchmarks), ABI check passed |
| 2026-12-04 | `./gradlew -p libs test checkKotlinAbi publishAllPublicationsToLocalTestRepository` (all modules) | Pass: core 600 (1 skipped), ar 215, gnss 564 (4 skipped), models 269 (5 skipped), emlid 268 (1 skipped), jvm-smoke 2; 0 failures |
| 2026-12-04 | `./gradlew -p libs/consumer-check test` | Pass: 30 tests |

The Android app was not built: this branch changes no app code, and the environment has no Android SDK. No pull
request was opened, so no CI run exists for this branch; the results above are local.

### Defect found during testing

`Rotation3` cached its matrix from the constructor parameters rather than the normalized properties. In Kotlin,
property initializers see constructor parameters under the same names. Quaternions built by `between()` (not
pre-normalized) therefore produced a non-orthogonal matrix. The cache now reads the properties explicitly, and a
test covers unnormalized input.

## Conventions (Workstream A)

- Rotations are **active**: `apply(v)` rotates the vector, it does not re-express it in a rotated frame. For a frame
  change from frame A to frame B, use the rotation that takes A's axes onto B's, inverted.
- Column vectors; the row-major matrix `m` satisfies `v' = m·v`, and the column-major array is its transpose layout
  (as used by OpenGL and ARCore).
- Composition `(a * b).apply(v) == a.apply(b.apply(v))`: the right operand applies first.
- An intrinsic Euler sequence (i, j, k) with angles (a, b, c) is `R = Ri(a)·Rj(b)·Rk(c)`. Extrinsic (i, j, k) with
  (a1, a2, a3) equals intrinsic (k, j, i) with (a3, a2, a1). `EulerSequence.YAW_PITCH_ROLL` is intrinsic Z-Y-X.
- At gimbal lock (|second angle| = 90°), the third angle is set to 0 and `gimbalLock = true`; the rotation is still
  reproduced exactly.
- `RigidTransform3.relative(aToWorld, bToWorld)` maps frame-A coordinates to frame-B coordinates.
- `rebased(sourceOrigin, targetOrigin)` re-expresses a transform about local origins so that large projected
  coordinates (10⁶ m) do not lose precision in the rotation term.

## Spatial benchmark (Workstream H)

One run, 2026-12-04, Linux container, JDK 21.0.13, 4 CPUs, 512 MB maximum heap, leaf size 8. Each query median is
over 2 000 random queries after 2 000 warm-up queries. Terrain is a 0.5 m grid with gentle relief at UTM-like
coordinates. Every size passed a brute-force cross-check of nearest-point results.

| Triangles | Index build | Nearest point (median) | First ray hit (median) | Compare 1 000 points |
|---|---|---|---|---|
| 10 082 | 26 ms | 29.0 µs | 6.1 µs | 29.5 ms |
| 100 352 | 94 ms | 20.3 µs | 7.0 µs | 25.0 ms |
| 1 002 528 | 532 ms | 28.0 µs | 12.8 µs | 49.4 ms |

Query cost is nearly flat with size, as expected for a bounding volume hierarchy; the 10k figure includes residual JIT
warm-up. A 1M-triangle index fits in a 512 MB heap. These are desktop numbers: Android devices are typically
3–10× slower, so measure on target hardware before setting interactive budgets.

## Robust statistics notes (Workstream C)

- Robust weights are diagnostics. `RobustFit.downweighted()` lists observations that disagree with the majority; it
  does not decide that they are blunders, and nothing removes the caller's data.
- The robust scale is the normal-consistent MAD of √prior·r. With fewer than about 10 observations the MAD is itself
  noisy; callers should show the counts alongside any downweighting.
- Leave-one-out residuals use the closed form rᵢ / (1 − hᵢᵢ), which equals an explicit refit for linear least squares.
  Registration solvers that are nonlinear (rotation) should continue to refit explicitly, as Phase 2 does.

## Reference cases (Workstream J)

The tests compare against references that do not come from the code under test:

| Capability | Reference |
|---|---|
| Rotation apply | Rodrigues' formula; explicit Rz·Ry·Rx matrix product |
| Euler extraction | Round trip through independent construction, all 12 sequences |
| Normal transform | Cross product of transformed triangle edges |
| Quantiles | Hyndman–Fan type 7 (R and NumPy default) hand values |
| MAD consistency | 1 / Φ⁻¹(0.75) and 200 000 normal samples |
| Leave-one-out | Explicit refits without each observation |
| Closest point on triangle | Dense barycentric brute-force search |
| Plane fit | Least-squares optimality against the generating plane |
| Eigen-decomposition | Random spectra with known eigenvalues |
| TM scale and convergence | Snyder (1987), *Map Projections — A Working Manual*, USGS PP 1395, eqs. 8-11 and 8-13 series |
| LCC scale and convergence | Exact properties: k = 1 on standard parallels; γ = n·Δλ |
| Mean rotation | Closed form for coaxial rotations |
| Transform uncertainty | Monte Carlo with correlated parameters |
| Spatial index | Brute-force scan (`MeshQueries`) |

No survey data, private or public, is committed on this branch. All fixtures are generated in the tests.

## Backlog

| Workstream | Item | Notes |
|---|---|---|
| B | Map Phase 2 `RigidCalibrationUncertainty` output into the `TransformUncertainty` parameter convention (confirm frame and perturbation side) | After Phase 2 merges |
| C | RANSAC | Not implemented. Registration uses 3–20 controls, so exhaustive leave-one-out and robust IRLS cover the same need deterministically. Revisit for point-cloud plane fitting (F) where samples are large |
| D | Control-network geometry extensions | Wait for Phase 2 `ControlGeometryAssessment` to merge |
| E | Model georeference descriptor (projected origin, ECEF/ENU origin, units, grid vs ground flag) tying `RigidTransform3` to `GridGroundScale` | Needs the Phase 3 model-placement design; no new datum transforms |
| F | Circular arcs and spirals in alignments; profile (vertical) alignment; along-track and cross-track on the ellipsoid | `PolylineAlignment` is chorded and grid-only |
| G | Signed distance by angle-weighted pseudo-normals (defined on edges and vertices for closed, consistently wound meshes); mesh-to-mesh comparison by sampling | Needs a winding/closure check first |
| H | Benchmark on a mid-range Android tablet | The desktop JVM figures below do not transfer directly |
| I | Drift detection over time (trend of anchor-to-control residuals), not just spread | Needs Phase 3 field logs to set expectations |
| J | Checks against public NGS datasheet values (SPCS convergence and scale published per mark) | Needs a few public datasheets copied as small fixtures, with source citation |
| L | LandXML points, TIN and alignment reader; GeoJSON point and line reader; IFC georeference entities | See the format research recommendations |
| M | Adopt `Rotation3` in `ArFrames` and the Phase 2 solvers behind equivalence tests | After Phase 2 merges |

## Limitations

- First-order uncertainty propagation only; no nonlinear or Monte Carlo propagation in the library.
- `PolylineAlignment` is chorded and grid-only (no arcs, spirals or profiles).
- Signed surface distance is withheld on edges and vertices; no pseudo-normal sign yet.
- `ProjectionDistortion` uses finite differences (about 10⁻¹⁰ relative), not closed-form scale and convergence.
- Benchmarks are from one desktop JVM run; no Android measurements.
- Format research is unverified against specification texts and nothing is implemented.
- None of the new APIs is used by the app yet. Adoption waits for Phase 2 verification.

## Integration sequence

1. Verify and merge Phase 2 (PR #48, then PR #49).
2. Rebase this branch onto `main`, and remove any overlap listed above.
3. Adopt `Rotation3` and `RigidTransform3` behind existing APIs (for example, `ArFrames`), one call site at a time,
   with equivalence tests.
4. Add the later workstreams as separate reviewable changes.
