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

---

# Iteration 2

Started from `ce4dae9` (the end of Iteration 1) on the same branch. Everything above this line is the Iteration 1
record and is left as it was. The Phase 2 branches (PR #48 at `898598f`, PR #49 at `d10f441`) and `main` (`174a92d`)
were not modified. None of the new APIs is used by the app.

## Capability table

| Workstream | Capability | Future phase | Status | Verification | Commit |
|---|---|---|---|---|---|
| 1. Covariance validation | `CovarianceValidation.assess/requireValid`: eigenvalue test relative to the largest eigenvalue (10⁻¹²), statuses PD, PSD, indefinite, not symmetric, non-finite, wrong dimension, undetermined; rounding-level negatives flagged | 2/3 (calibration uncertainty) | Done | `CovarianceValidationTest`, `TransformUncertaintyHardeningTest` | `bbb7d41` |
| 1. Uncertainty propagation | `TransformUncertainty` validates inputs, works on scaled covariance, rejects materially negative propagated variance, clamps rounding-level negatives; Jacobian checked by finite differences | 2/3 | Done | as above | `bbb7d41` |
| 2. Rotation stability | Scaled normalisation, canonical quaternion sign (w > 0, then first nonzero of x, y, z), stable `between()` with deterministic axis for opposite vectors, Euler extraction from the remaining rotation (gimbal-lock reconstruction now 4·10⁻¹⁵, was ~10⁻⁷) | 3 | Done | `Rotation3NumericsTest` | `d75c1eb` |
| 3. Surface comparison safety | Mesh taken from the spatial index (a mismatched mesh can no longer be passed); search distances validated | 3 | Done | `SurfaceComparisonSafetyTest` | `6afd018` |
| 4. Robust estimation | `RobustTermination` (converged, exact fit, iteration limit, insufficient observations, rank deficient), weights consistent with the final solve, scale floor relative to the observations, `effectiveObservations`, `downweighted` | 2/3 | Done | `RobustTerminationTest` | `d5be7e5` |
| 5. Boundary hardening | Overflow-safe quantile, MAD and RMS; two-pass centroid; positive-scale checks in `ProjectionDistortion`; finite-input checks in `GridGroundScale` | All | Done | `BoundaryHardeningTest` | `d46665d` |
| 6. Model georeferencing | `ModelGeoreferencing` (ProjectedGrid, LocalTangentPlane, LocalEngineering), `ModelFrame`/`ModelAxes`/`ModelLengthUnit`, `VerticalReference`, provenance, frame and epoch; exact inverse; geodetic conversion only where justified | 3 | Done | `ModelGeoreferencingTest` | `f6309f9`, rename in `697857a` |
| 7. Circular-arc alignments | `HorizontalAlignment` with `Line`/`Arc` elements, continuity report, station/offset with ambiguity (alternative stations) | 3/4 | Done | `HorizontalAlignmentTest` | `79c7e9a` |
| 8. Vertical profiles | `VerticalProfile`: PVIs, symmetric parabolic curves, K values, turning points, deviation, extremes | 3/4 | Done | `VerticalProfileTest` | `6e18e7b` |
| 9. Mesh topology | `MeshTopologyAnalysis`: boundary/manifold/non-manifold edges, winding consistency, degenerate and duplicate faces, components, orientability, signed volume, optional welding; primitive arrays (1M triangles in 0.3 s) | 3 | Done | `MeshTopologyTest`, benchmark | `6ef881e`, `98a9e9e` |
| 10. Signed surface distance | `PseudoNormalSignedDistance` (Bærentzen and Aanæs 2005), face/edge/vertex feature, sign only when topology supports it, reason otherwise | 3 | Done | `PseudoNormalSignedDistanceTest` (L-prism, 3 000 points), torus benchmark (40 000 points) | `887dbb0`, `98a9e9e` |
| 11. Mesh-to-mesh comparison | `MeshSampling` (systematic area weighting, pinned SplitMix64), `MeshComparison` (both directions, coverage, tolerance fraction, percentiles, Chamfer, RMS, Hausdorff lower bound, cancellation) | 3 | Done | `MeshComparisonTest` | `fba49b0` |
| 12. Temporal drift | `DriftDiagnostics`: declared resets, gaps, jumps, BIC change points, per-run rates and jitter, rolling window | 3 | Done | `DriftDiagnosticsTest` (simulated trajectories) | `1e5bb59` |
| 13. Projection references | NGS SPCS2022 point scale, combined factor and convergence at all 953 example points; provenance-annotated NCAT CSV | All | Done (no new external access) | `NgsDistortionReferenceTest`, `ProjectionReferenceDatasetTest` | `e7c89e3` |
| 14. Surveying mathematics | `Intersections` (bearing–bearing, bearing–distance, distance–distance, polar), `PlanarPolygons` (centroid, containment, simplicity, convex hull), `ConstructionChecks` (parallelism, perpendicularity, plumb, horizontality, levelness) | 3/4 | Done; traverse closure and Bowditch/transit already existed | `IntersectionsTest`, `PlanarPolygonsTest`, `ConstructionChecksTest` | `7365c29` |
| 15. Reference catalog | `geokit-reference-catalog.md` | All | Done | Document | `ff1343e` |
| 16. Benchmarks | `Iteration2Benchmark` (gated by `GEOKIT_SYNTHETIC_BENCH`) | All | Done (desktop JVM only) | Cross-checked results | `98a9e9e` |
| 17. LandXML | `BoundedXml` (DOCTYPE rejected, limits, iterative) and `LandXml` subset | 3/4 | Foundation | `BoundedXmlTest`, `LandXmlTest` | `697857a` |
| 18. GeoJSON | `GeoJson` reader on `BoundedJson` | 3/4 | Foundation | `GeoJsonTest` | `697857a` |
| 19. IFC georeferencing | `IfcGeoreferencing` (IfcMapConversion + IfcProjectedCRS → ProjectedGrid) | 4 | Foundation; spec text not consulted | `IfcGeoreferencingTest` | `697857a` |
| 20. Documentation | `geokit-architecture.md` (diagrams), conventions additions, format status | All | Done | Document | `ff1343e`, `b8ae101` |

## Defects found and corrected in Iteration 2

| Defect | Found by | Correction | Commit |
|---|---|---|---|
| Euler extraction near gimbal lock reconstructed the rotation to only ~10⁻⁷ | `Rotation3NumericsTest` | Third angle derived from the remaining rotation; now 4·10⁻¹⁵ | `d75c1eb` |
| IRLS never reported convergence when all residuals were at rounding level | `RobustTerminationTest` | Scale floor relative to observation magnitude | `d5be7e5` |
| IRLS exact-fit path reset weights to 1, inconsistent with the solve it reported | Review while testing | Floor the scale instead | `d5be7e5` |
| `SurfaceComparison` accepted a mesh different from the one indexed | Review | Mesh taken from the index | `6afd018` |
| Drift change-point test reported a change point on an exact straight line (prefix-sum SSE cancellation above the floor) | `DriftDiagnosticsTest` | Prefix sums locate the split; acceptance uses two-pass SSE | `1e5bb59` |
| `perpendicularity` and `horizontality` lost ~10⁻¹² relative accuracy by computing 90° − angle | `ConstructionChecksTest` | Complement computed directly as atan2(|a·b|, |a×b|) | `7365c29` |
| `BoundedXml` compared closing tags by raw name and start tags by local name, failing any prefixed element | `BoundedXmlTest` | Compare raw names | `697857a` |
| Topology analysis exhausted a 512 MB heap at 1M triangles | `Iteration2Benchmark` | Primitive-array rebuild | `98a9e9e` |
| Signed-distance queries copied the whole face array per call | `Iteration2Benchmark` | Faces cached once | `98a9e9e` |
| New `analysis.MeshTopology` and `georef.LengthUnit` shadowed existing `mesh.MeshTopology` and `convert.LengthUnit` | Review | Renamed `MeshTopologyAnalysis`, `ModelLengthUnit` before release | `fba49b0`, `697857a` |

Test expectations that were wrong were corrected without loosening the code's tolerances. These were: a coplanar
distance expected to be exactly 0, a √2 expected where √5 was right, a curve direction in the LandXML fixture (the
reader's length check caught it), a mesh volume bound replaced by the analytic O(Δ²) facet deficit, a 1 cm vertical
offset that is 1 cm·cos(slope) perpendicular, and a near-tangent tolerance now set from the problem's condition number.

## API compatibility (relative to Iteration 1; nothing here has been released)

- `SurfaceComparison.distance(index, point, maxDistance)` and `compare(index, points, maxDistance, tolerance)`: the
  separate mesh parameter was removed. `MeshSpatialIndex.mesh` is now public.
- `RobustFit` gains `termination`, `weightChange`, `effectiveObservations` and `downweighted`; `converged` is now
  derived from `termination`. `RobustLeastSquares.fit` gains `weightTolerance`.
- `Rotation3` equality is exact component equality of the canonical quaternion. Use `isClose` for numerical
  comparison. Canonical sign rules changed for w = 0.
- `ProjectionDistortion` requires positive scale factors; `GridGroundScale` rejects non-finite inputs.
- `TransformUncertainty` now throws for covariance matrices that are not positive semidefinite.
- New public types are listed in the capability table. ABI dumps were updated with each commit, and `checkKotlinAbi` passes.

## Methods and tolerances

| Item | Value | Basis |
|---|---|---|
| Covariance PSD test | eigenvalues ≥ −10⁻¹² · max|λ| | Rounding of a symmetric eigen-solve |
| Propagated variance | error below −10⁻¹² · magnitude; clamp above | Same |
| Degenerate triangle | |e₁×e₂|² ≤ 10⁻²⁴ |e₁|²|e₂|² | Relative to the triangle |
| Barycentric edge/vertex | weight ≤ 10⁻⁹ | Relative to unit weights |
| Tangential sign | |d·N| ≤ 10⁻¹² |d||N| | Relative |
| Intersections | 10⁻¹² × problem length scale | Relative; near tangency is ill-conditioned and documented |
| Orientation predicate | 4 ulp of the cross-product terms | Not exact arithmetic |
| Drift change point | n·ln(SSE₀/SSE₁) > penalty·7·ln n | BIC under independence (stated as indicative) |
| NGS distortion | k, CF 6·10⁻¹⁰ (one recorded zone 2.1·10⁻⁹); γ 0.0051″ | NGS rounding plus 10⁻¹⁰ method error |

## Verification (local; no CI run exists for this branch)

| Date | Command | Result |
|---|---|---|
| 2026-12-04 | Per-workstream `:geokit-core:test` / `:geokit-models:test --tests …` after each change | Passing before each commit |
| 2026-12-04 | `./gradlew -p libs test checkKotlinAbi publishAllPublicationsToLocalTestRepository` | BUILD SUCCESSFUL |
| 2026-12-04 | `./gradlew -p libs test --rerun` (every test re-executed) | core 666 (1 skipped), ar 215, gnss 564 (4 skipped), models 293 (6 skipped), emlid 268 (1 skipped), jvm-smoke 2; 0 failures, 0 errors |
| 2026-12-04 | `./gradlew -p libs/consumer-check test` | 30 tests passed |
| 2026-12-04 | `GEOKIT_SYNTHETIC_BENCH=1 … --tests '*Iteration2Benchmark*'` | Passed with cross-checks (figures below) |

Iteration 2 added 66 geokit-core tests and 24 geokit-models tests. The Android app was not built (no Android SDK here,
and no app code changed). Nothing was run on a device.

## Benchmarks (desktop JVM 21.0.13.1, 4 CPUs, 512 MB heap; one run after warm-up)

| Operation | Size | Time |
|---|---|---|
| Topology analysis | torus, 100 352 / 1 002 528 triangles | 55 ms / 287 ms (before the fix: 309 ms at 100k; out of memory at 1M) |
| Pseudo-normal construction | same | 217 ms / 766 ms |
| Nearest point, near the surface | same | 5.2 µs / 8.8 µs per query |
| Nearest point, points spread through the bounding box (up to ~2 m away) | same | 93 µs / 306 µs per query |
| Signed distance, same spread points | same | 114 µs / 317 µs per query (337 µs at 100k before the copy fix) |
| Mesh comparison | 100 352 × 2 triangles, 100 000 samples per direction | 1.0 s |
| Drift diagnostics | 100 000 poses, 10 s window | 1.4 s (rolling window is O(n·w)) |
| LandXML read | 100 000 CgPoints (5.9 M chars) | 271 ms |
| GeoJSON read | 100 000 point features (11.7 M chars) | 261 ms |

Far-from-surface queries are slow because the existing BVH search has to keep every leaf within the current best
distance, and points in a torus's hole are almost equidistant from a whole ring of triangles. Callers should pass the
smallest search radius that suits the task. Android figures are still unmeasured.

## References used

Bærentzen and Aanæs, IEEE TVCG 11(3), 2005 (pseudo-normals); Osada et al., ACM TOG 21(4), 2002 (uniform triangle
sampling); Steele, Lea and Flood, OOPSLA 2014 (SplitMix64); AASHTO equal-tangent parabola; RFC 7946 (GeoJSON); the NGS
SPCS2022 example coordinates already in the repository (sha256 in the file header). Formulas were cited from memory
and implemented. No external source, NGS or other, was re-accessed in Iteration 2: geodesy.noaa.gov and iogp.org were
blocked by the session's network policy. See [geokit-reference-catalog.md](geokit-reference-catalog.md).

## Limitations

- Spirals (clothoids), `CircCurve` profiles and unsymmetric parabolas are not supported. LandXML lists them as
  unsupported rather than approximating them.
- `MeshComparison`'s Hausdorff value is a sampled lower bound. No error bound is computed from the sample density.
- Drift change points assume independent errors; real tracking errors are correlated.
- The IFC mapping's assumptions (MapUnit default, units of Eastings/Northings/OrthogonalHeight, meaning of Scale) are
  unverified against the specification text.
- `PlanarPolygons.isSimple` is O(n²). The orientation predicate uses a rounding band, not exact arithmetic.
- Welding (`weldToleranceM`) uses a boxed hash grid and has not been benchmarked at 1M vertices.
- The point-scale difference at NGS zone 492020 (2·10⁻⁹) is unexplained.

## Mathematical concerns for review

- Pseudo-normal signs are exact in exact arithmetic for closed manifold meshes. Near-tangential configurations return
  `TANGENTIAL` rather than a sign; the 10⁻¹² threshold is not derived from a formal error bound.
- The distance–distance tangency classification uses one relative tolerance for both external and internal tangency.
  Near-tangent results are ill-conditioned (condition number ≈ R/h).
- The IRLS scale floor (10⁻¹² of the observation magnitude) treats a fit as exact when residuals are at rounding level.
  This can mask genuine sub-nanometre inconsistencies, which is irrelevant at survey scales.

## Integration dependencies

1. Phase 2 (PR #48, #49) must be verified and merged first. Then rebase this branch and remove overlap.
2. Phase 2 calibration covariance must be mapped onto the `TransformUncertainty` perturbation convention
   (R_true = Exp(δθ)·R in the target frame, t + δt, s(1 + δs)).
3. Phase 3 model placement should adopt `ModelGeoreferencing` as its single descriptor and fill it from IFC/LandXML or
   operator entry, never by inference.
4. Drift thresholds need Phase 3 field logs; the defaults are placeholders.

## Prioritised backlog

| Priority | Item | Notes |
|---|---|---|
| 1 | Re-run NCAT checks at more locations (feet-based zones, other states) once geodesy.noaa.gov is reachable; investigate zone 492020 | Authoritative breadth |
| 2 | Clothoid spirals in `HorizontalAlignment` and LandXML | Needed for highway alignments |
| 3 | Best-first (priority-queue) nearest-point search in `MeshSpatialIndex` | Far-query cost |
| 4 | Sample-density error bound for the Hausdorff estimate (covering radius) | Turns the lower bound into a bracket |
| 5 | Confirm the IFC4/IFC4.3 map conversion semantics against the specification; add `IfcMapConversionScaled` | Removes stated assumptions |
| 6 | LandXML `Surface` (TIN) reading into `TriangleMesh` | Terrain comparison |
| 7 | Correlated-error-aware drift change detection (for example block bootstrap) | Calibrated false-alarm rate |
| 8 | Exact orientation predicate (adaptive precision) for polygon simplicity and hull | Robustness at extreme coordinates |
| 9 | Android benchmark runs of the Iteration 2 workloads | Device figures |
| 10 | Adoption in the app behind equivalence tests, after Phase 2 | Integration |
