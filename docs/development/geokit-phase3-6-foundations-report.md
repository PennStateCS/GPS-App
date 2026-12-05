# GeoKit Phase 3–6 Foundations and Interoperability Expansion — Report

Branch `feature/geokit-phase3-6-foundations`, started from `main` at `ef1a458` (PR #50 merged). This report is
updated as each workstream lands. Status values: **Complete** (implemented, tested, documented), **Partial**
(implemented with stated gaps), **Not started**, **Blocked** (with reason).

## 1. Starting state

- Modules (frozen): `geokit-core` ← `geokit-ar`, `geokit-gnss`, `geokit-models`; `geokit-emlid` → `geokit-gnss`.
  Explicit API mode and committed ABI dumps; libraries do not log; invalid arguments throw `IllegalArgumentException`,
  unavailable data is returned as typed results.
- Test counts at `ef1a458` as given in the Iteration 2 report: core 666, ar 215, gnss 564, models 293, emlid 268,
  jvm-smoke 2, consumer-check 30, 0 failures. The ar and consumer-check figures are stale: `ef1a458` already had 262
  ar `@Test` methods, and consumer-check ran 34 tests unchanged on this branch (see section 5).
- Reused capabilities: `RigidTransform3`/`SimilarityTransform3`/`Rotation3`/`NormalTransform` and
  `TransformUncertainty` (core); `ModelGeoreferencing` (units, axes, θ, horizontal scale, origin);
  `ProjectionDistortion` and `GridGroundScale`; `LocalEnu`; `SpcsZones`; `RigidCalibration`,
  `RigidCalibrationUncertainty` (ar).

## 2. Workstream status

Roadmap phases (renumbered; earlier drafts of these documents used 3 = placement, 4 = design data, 5 = large models,
6 = QC and interoperability):

1. Model interaction stabilization.
2. Precision placement and survey registration.
3. Authoritative georeferenced model integration.
4. Advanced registration and tracking.
5. Professional surveying and construction tools.
6. Large-scale and multiple-model AR.

The branch keeps its name (`feature/geokit-phase3-6-foundations`); the phase numbers below are the roadmap's.

| Workstream | Capability | Roadmap phase | Status | Verification | Commit |
|---|---|---|---|---|---|
| A | `Affine3`, `Box3`, `PivotAdjustment`, `ModelPlacementPipeline`, `ModelGeoreferencing.localAffine` | 1, 3 | Complete | `Affine3Test` (13), `ModelPlacementPipelineTest` (8), solver-equivalence test in `CalibrationUncertaintyBridgeTest` | df3371b, 4d1de13 |
| B | `GeoreferenceValidation` → issues + `PlacementPlan` | 3 | Complete | `GeoreferenceValidationTest` (10) | bb1c29a |
| C | `GridLocalApproximation`, `ExtentDistortion` | 3 | Complete | `ExtentDistortionTest` (8) | bb1c29a |
| D | `CalibrationUncertaintyBridge`, `CoreRigidUncertainty`, `FootprintUncertainty` | 2, 4 | Complete | `CalibrationUncertaintyBridgeTest` (9) | 4d1de13 |
| I | `LandXmlSurface`, `TinValidation`, `LandXmlDocument.surfaces` | 5 | Complete | `LandXmlSurfaceTest` (7) | 3a29457 |
| E | `Fresnel`, `HorizontalElement.Spiral`, LandXML clothoid reading | 5 | Complete | `FresnelTest` (4), `SpiralTest` (5), `LandXmlSpiralTest` (2) | 30bba5e |
| F | `Alignment3D`, `LandXmlAlignment.toAlignment3D` | 5 | Complete | `Alignment3DTest` (6), `LandXmlAlignment3DTest` (1) | 25b96d0 |
| H | `TerrainElevation`, `TerrainValidation`, `SurfaceEarthworks` | 5 | Complete | `SurfaceEarthworkTest` (5), `TerrainAmbiguityTest` (3) | ae0d569 |
| M | `MeshSpatialIndex.nearestPoints` (best-first k-nearest) | 6 | Complete | `MeshSpatialIndexBestFirstTest` (2) + gated benchmark | cf230ac |
| N | `MeshTiling`, `MeshTile`, `TileKey` | 6 | Complete | `MeshTilingTest` (4) | 2cca8eb |
| Q | `HausdorffBoundsEstimator`, `HausdorffBounds` | 5, 6 | Complete | `HausdorffBoundsTest` (4) | 1e1e296 |
| K | IFC georeferencing checked against the specification text | 3 | **Blocked** | Specification hosts unreachable (DNS failure; on the final retry, proxy HTTP 403); nothing verified, nothing changed | — |
| J | `GeoJsonWriter`, `GeoJsonWriteOptions`, builders, bbox and foreign members | 5 | Complete | `GeoJsonWriterTest` (7) | 74b6d1c |
| S | `DeterministicRandom`, `Ransac`, `RobustGeometricFit`, `AbsoluteOrientation` | 2, 4 | Complete | `RansacTest` (10) | 773654b |
| R | `SerialCorrelation`, `BlockBootstrap`, `CorrelatedTrend` | 4 | Complete | `SerialCorrelationTest` (6) | 3ac0831 |
| G | `Corridor`, `SectionTemplate`, `CorridorSection`, `CorridorVolumes` | 5 | Complete | `CorridorTest` (6) | 2b62b01 |
| W | Fuzzing of GeoJSON (with writer) and LandXML; adversarial inputs | 3, 5 | Complete (no defects found) | `TextFormatFuzzTest` (3) | 69a9835 |
| U | `RobustPredicates` (orient2d, orient3d, incircle, segment intersection) | 5, 6 | Complete | `RobustPredicatesTest` (4) | 4e99754 |
| V | Zone 492020 point-scale explanation; foot-unit SPCS83 reference vectors | 2 | Complete | `NgsPointScaleSeriesTest` (1), `SpcsFeetReferenceTest` (2) | c8e4a20 |
| L | `FormatDetection`, `DetectedFormat` | 1, 3 | Complete | `FormatDetectionTest` (4) | 1d83e59 |
| O | `MeshPartitioning.medianSplit` | 6 | Complete | `MeshPartitioningTest` (2) | 3f6643e |
| P | `LodMath`, `LodView` | 6 | Complete | `LodMathTest` (4) | 3f6643e |
| T | Numerical regression suite (independent references and labelled snapshots) | all | Complete | `NumericalRegressionTest` (5) | ba8b97c |
| X | Advanced placement in the app — design | 2, 3 | Complete (design only) | Review; no code | docs commit |
| Y | Integration sequence (roadmap phases 1–6) — design | 3 | Complete (design only) | Review; no code | docs commit |
| Z | Documentation consolidation, capability matrix | all | Complete | Review | docs commit |

## 3. Methods

### A. Model transformation pipeline

- `Affine3` (core `geometry`): p′ = A·p + t with a general 3×3 A, because placement chains are not similarities (unit
  conversion and axis permutation are linear, glTF node matrices may carry non-uniform scale, and
  `ModelGeoreferencing` scales horizontally only). Normals use the cofactor rule; the inverse is formed from the
  adjugate of A/‖A‖ₘₐₓ so extreme magnitudes do not overflow; `transformBox` is exact (|A|·half-extents, equal to the
  box of the eight transformed corners); `toSimilarity` recognises s·R with det > 0 only; `fromTrs` follows glTF
  M = T·R·S; homogeneous row- and column-major conversions.
- `PivotAdjustment`: p′ = pivot + s·R·(p − pivot) + d, a PHYSICAL move of the model in one frame. `aboutPivot`
  re-expresses it without changing the map; `then` composes increments; `frameIncrement`/`modelIncrement` convert
  absolute placements to the relative increment D = to·from⁻¹ (frame side) or M = from⁻¹·to (model side).
- `ModelPlacementPipeline` (core `georef`): stages EMBEDDED_TRANSFORM → MODEL_UNITS → MODEL_AXES → GEOREFERENCING →
  MODEL_ADJUSTMENT → REGISTRATION_CORRECTION → TARGET_PLACEMENT, each tagged COORDINATE_CONVERSION or
  PHYSICAL_ADJUSTMENT; out-of-order stages are rejected. From GEOREFERENCING on, everything is relative to a working
  origin near the site, and absolute coordinates are formed by one final addition, so projected (10⁶ m) and ECEF
  (6.4·10⁶ m) magnitudes never enter the composed matrix. `withWorkingOrigin` conjugates the working-frame stages so
  every absolute position is preserved. The embedded transform is applied in model units/axes, where the file defines
  it (equivalent to conjugating it after the unit and axis stages); this is the one deviation from the listed order.
- `ModelGeoreferencing.unitsAndAxes()`, `horizontalPlacement(w)`, `localAffine(w)`: the existing four-step map as
  affine pieces; `localAffine(w).applyPoint(p) == toTarget(p) − w`.

### B. Georeferencing validation and placement plan

`GeoreferenceValidation.validate(georef, modelExtent, workingFrame, toleranceM, elevationScaling)` returns
`GeoreferenceIssue`s (severity INFO/WARNING/ERROR and a code) and a `PlacementPlan`, never throwing for data problems.
It is fail-safe: any ERROR makes `plan` a `PlacementPlan.Blocked` (with `executablePlan` and `placementPipeline()`
null); the unconditional calculation is kept as `diagnosticPlan` for display.

- Checks: provenance authority; vertical reference (orthometric or site heights on a projected grid are an ERROR,
  because no geoid is applied; on a site grid, INFO); frame and epoch against the caller's `FrameEpoch` through
  `FrameCompatibility` (different or unrecognised frames: ERROR; aliases: INFO; an epoch difference is bounded at
  0.1 m/yr of site motion, WARNING within tolerance, ERROR beyond it; a missing epoch is an ERROR in a global or
  unrecognised frame and a WARNING in a plate-fixed one; a WGS 84 ensemble is an ERROR below 2 m tolerance; no
  working frame: WARNING); no datum transformation or velocity is applied or invented; CRS identity against `SpcsZones` and the origin against the zone's area of use; projection
  conformality at the origin; grid-length models with s ≠ 1; ground-length models whose s differs from the combined
  factor at the origin by more than 10 ppm.
- Plans: `TangentPlane` (target already ENU about a geodetic origin: one exact rigid map), `LocalApproximation` (one
  affine model→ENU map reproduces the sampled model within tolerance, from C), `PerPointProjection` (nonlinear map
  needed: per-vertex inverse projection or tiling), `ControlRegistrationRequired` (site grid with no geodetic relation),
  `Unavailable` (with reason), `Blocked` (errors present).
- `GeoreferenceValidationResult.placementPipeline` builds the staged pipeline of an executable plan into ENU,
  including the grid → ENU map; `ModelPlacementPipeline.of` stays in the target (grid) frame.
- `LocalApproximation` distinguishes the local affine map from a similarity: a grid-length model placed in ENU is scaled
  by 1/c in plan and not vertically (affine), while a ground-length model comes out rigid. For renderers that accept
  only similarities it gives the nearest similarity and its extra error over the sampled model points.

### C. Distortion across model extents

`GridLocalApproximation` is the single-transform map grid → ENU about a reference (rotation by the meridian
convergence γ, division by the combined factor, heights differenced). `exactEnu` is inverse projection followed by
geodetic → ENU (`LocalEnu`). `ExtentDistortion.analyse`/`analyseSquare` compare the two point by point and report
maximum and RMS horizontal error, maximum vertical error, point-scale, convergence and elevation-factor ranges, the
curvature estimate d²/2R and the worst point.

### D. Uncertainty bridge

Both libraries perturb rotation left-multiplicatively in the target frame, so the mapping depends only on the point the
translation refers to. From the centred form b = R̂(a − c) + s and core about a source origin o, t_o = s + R̂(o − c):

    δθ′ = δθ,   δt_o = ds − [R̂(o − c)]× δθ,   J = [[0, I], [I, −[R̂(o − c)]×]],   C_core = J C Jᵀ.

With o = c (the default) J is a block permutation; with o = 0 it reproduces `parameterCovariance()` reordered. The
result is validated as positive semidefinite (indefinite input rejected, not clamped). `CoreRigidUncertainty.footprint`
gives per-vertex covariance and the worst horizontal confidence ellipse over a footprint.

### I. LandXML TIN surfaces

`<Surface><Definition surfType="TIN">` is read into a `TriangleMesh` in (E, N, Z) order (LandXML writes "N E Z").
Faces are re-wound to face upward. Invisible (`i="1"`), degenerate and duplicate faces are excluded and counted.
Unreferenced points, non-manifold, boundary and folded edges are reported in `TinValidation`. Non-TIN surfaces are
skipped with a warning; malformed ones throw `IllegalArgumentException`.

### E. Clothoid spirals

`Fresnel.cs` uses the power series below |x| = 1.5 and the erfc continued fraction (modified Lentz) above. The phase
πx²/2 is reduced exactly, using x² mod 4 and FMA, so large arguments keep full accuracy. `HorizontalElement.Spiral`
evaluates a general clothoid (curvature linear in length, either end possibly zero) in three ways:
- Fresnel integrals when the scaled phase is at most 10⁴.
- The constant-curvature limit when |a|L² < 10⁻¹².
- Gauss–Legendre quadrature otherwise.

LandXML `Spiral` elements with `spiType="clothoid"` are read and checked against their End and PI points. Incomplete
or other spiral types stay in `unsupported`.

### F. 3D alignments

`Alignment3D` combines a `HorizontalAlignment` and a `VerticalProfile` over their common stations. Offsets are positive
to the right, and the cross slope is rise per metre to the right. The 3D length ∫√(1+g²) ds is evaluated in closed form
between profile breaks (exact for tangents and parabolic curves). `sample` honours a maximum spacing and an optional
chord tolerance.

### H. Terrain ambiguity and surface-to-surface earthwork

`TerrainSurface.elevationAt` returns `Outside`, `Single`, `Multiple` (stacked surfaces, folds, walls) or
`HitLimitExceeded`. A ray hit budget that is exceeded fails closed instead of truncating. `SurfaceEarthworks.between`
overlays the two TINs in plan by Sutherland–Hodgman clipping on a plan grid. It splits each overlap polygon where the
linear height difference changes sign and accumulates cut and fill with Kahan summation.

### M. Best-first k-nearest

`nearestPoints(point, k, maxDistance)` searches the BVH best-first with a node heap and breaks ties by lowest triangle
index. The search stops when the nearest unexpanded node's box distance exceeds the current k-th distance, with a
slack bound for rounding. The depth-first `nearestPoint` is unchanged.

### N. Tiling

`MeshTiling.build` assigns triangles to square plan cells, either by centroid (each triangle in one tile) or by exact
clipping (pieces in every cell they cross, area preserved). Each tile has a local origin, so tiles can be rendered
in single precision. Welded vertices are bitwise identical only within a tile.

### Q. Hausdorff bounds

Samples on a triangular lattice of spacing s on each face give a lower bound (the largest sampled distance) and an
upper bound. The upper bound adds the lattice's covering radius, edge/(n√3), to the largest sampled distance, so it
holds to rounding. A sample with no surface within the search distance makes the bound unavailable (null) rather than
wrong.

### J. GeoJSON writer and extensions

The writer is a fixed-order, compact RFC 7946 serialiser:
- Numbers are plain decimals rounded half-even (`BigDecimal`), with 9 decimals by default for longitude and latitude
  and 4 for height.
- Rings are rewound to the right-hand rule unless that is turned off.
- A collection bbox can optionally be computed.
- Properties and foreign members are re-serialised from parsed JSON, so they are validated.

The reader now validates `bbox`, records whether an id was numeric, and preserves foreign members, so read → write →
read is a fixed point.

### S. Robust fitting and deterministic RANSAC

- **Sampling.** `Ransac.run` draws minimal samples with a SplitMix64 generator (`DeterministicRandom`, specified, so
  the same seed gives the same stream on every JVM and Android release). Samples come from a partial Fisher–Yates
  shuffle.
- **Scoring.** By MSAC (Σ min(r², t²)) or by inlier count.
- **Stopping.** The adaptive bound is N = ⌈ln(1−p)/ln(1−wˢ)⌉. When C(n, s) does not exceed the iteration budget,
  every subset is enumerated instead, which is deterministic and optimal over minimal models.
- **Refitting.** The inlier set is refitted by least squares until it stops changing.
- **Fits.** `AbsoluteOrientation.rigid` is Horn's quaternion method (largest eigenvector of the 4×4 matrix, never a
  reflection; it returns null for collinear sources). Plane and line fits use the existing orthogonal regression.

### R. Correlated errors

- **Autocorrelation.** Divide-by-n autocovariance.
- **Integrated autocorrelation time.** Geyer's initial monotone sequence, with effective sample size n/τ and standard
  error of the mean √(s²τ/n).
- **Block bootstrap.** Circular block bootstrap (Politis–Romano).
- **Trend.** `CorrelatedTrend` reports the OLS slope with three standard errors:
  - naive;
  - Newey–West, with Bartlett kernel and lag ⌊4(n/100)^(2/9)⌋;
  - residual circular block bootstrap, with a percentile interval.

### G. Corridors

Sections are cut in the vertical plane normal to the alignment, using the existing exact TIN cross-section, and turned
into a single-valued ground line. Gaps and non-single-valued ground are reported, never interpolated.
- **Template placement.** The template sits on the grade line. Each edge daylights at the cut slope when the ground
  is above it, otherwise at the fill slope, to the first ground intersection within a maximum width.
- **Areas.** Cut and fill areas and their centroids are integrated exactly between the two piecewise-linear lines.
- **Volumes.** Average end area, plus a Pappus correction that weights each area by (1 + κ·x̄): curvature positive
  left, offsets positive right.

### W. Parser hardening

Deterministic mutation fuzzing: byte edits, token insertion, truncation, span duplication and deletion.
- **GeoJSON:** 6 000 cases; every accepted document must also round-trip through the writer.
- **LandXML:** 6 000 cases; the corpus has a TIN, a clothoid, a parabolic profile and imperial units, and every
  accepted alignment is also converted to 3D and sampled.
- **Adversarial inputs:** 100 000-deep JSON and XML nesting, entity expansion ("billion laughs"), external entities,
  element and attribute budgets, a 5 000-digit number, invalid TIN references and duplicate keys.

The contract is the one already used for meshes: a result or `IllegalArgumentException`, and nothing else.

### U. Exact predicates

The floating-point determinant is accepted when its magnitude exceeds Shewchuk's stage-A forward error bound:
- (3 + 16ε)ε for orient2d;
- (7 + 56ε)ε for orient3d;
- (10 + 96ε)ε for incircle.

Otherwise the determinant is recomputed exactly with `BigDecimal`, which represents every double exactly.

### V. Projection references

- **Zone 492020.** The library's TM point scale at the NGS example point was compared with a 40-digit evaluation
  (6th-order Krüger series in mpmath, differentiated numerically) and with PROJ 9.8.1. Every NGS TM example point was
  then compared with the classical series k = k₀[1 + (1+C)A²/2 + (5 − 4T + 42C + 13C² − 28e′²)A⁴/24 (+ A⁶ term)]
  (Snyder 1987, eq. 8-11).
- **Foot-unit zones.** PROJ 9.8.1 (pyproj 3.8.0, installed from PyPI into the development container, with its bundled
  EPSG database) projected the existing SPCS83 test points into the official EPSG foot CRS of each zone. That gives
  104 zones and 936 points.

### L. Format detection

Detection reads the first 4 KiB and the total length:
- **Binary signatures first:** glTF with version and declared length, ASTM-E57, LASF (bit 7 of the point format means
  LAZ), and ply. A binary STL is recognised when its length is exactly 84 + 50n, so a header beginning "solid" does
  not mislead.
- **Then text:** the IFC `FILE_SCHEMA` in a STEP header, the LandXML root element, glTF or GeoJSON JSON, an ASCII STL
  `facet normal`, and OBJ statement density.

The file extension only raises a mismatch flag.

### O and P. Partitioning and LOD

- **Partitioning.** A median split of triangle centroids along the longest axis, iterative, with ties broken by
  index. Every triangle is owned by exactly one part, and the overlap of part bounds is reported.
- **Screen-space error.** ρ = ε·H/(2d·tan(fov/2)), with switch distance d = ε·H/(2ρ·tan(fov/2)) and distance taken
  to the nearest point of the bounds.
- **Selection.** The coarsest level within the pixel budget, with optional hysteresis.
- **Geometric error.** A guaranteed geometric error from the Q upper bound.

### T. Numerical regression

Independent 30-digit mpmath references for the clothoid end point (quadrature) and Fresnel C, S at 3.7. Labelled
snapshots of the deterministic stream, RANSAC, extent distortion and correlated-trend outputs.

## 4. Actual results

### C. Single-transform error over a square of half-width d (UTM zone 18N, WGS84, reference height 300 m, 9×9 lattice)

On the central meridian (CM) and 2.5° east of it. h = maximum horizontal error, v = maximum vertical error.

| Latitude | d | h (CM) | h (CM + 2.5°) | v | d²/2R at the corner |
|---|---|---|---|---|---|
| 0.5° | 10 m | 2.2 µm | 2.8 µm | 15.7 µm | 15.7 µm |
| 0.5° | 100 m | 22 µm | 86 µm | 1.57 mm | 1.57 mm |
| 0.5° | 1 km | 0.22 mm | 7.0 mm | 157 mm | 157 mm |
| 0.5° | 10 km | 17.9 mm | 0.70 m | 15.7 m | 15.7 m |
| 0.5° | 50 km | 2.31 m | 19.3 m | 394 m | 393 m |
| 40.8° | 100 m | 13 µm | 62 µm | 1.57 mm | 1.57 mm |
| 40.8° | 1 km | 0.12 mm | 5.3 mm | 157 mm | 157 mm |
| 40.8° | 10 km | 18.0 mm | 0.53 m | 15.7 m | 15.7 m |
| 60° | 1 km | 53 µm | 3.4 mm | 157 mm | 157 mm |
| 60° | 10 km | 18.1 mm | 0.36 m | 15.7 m | 15.7 m |
| 75° | 1 km | 20 µm | 1.8 mm | 156 mm | 156 mm |
| 75° | 10 km | 18.2 mm | 0.19 m | 15.6 m | 15.6 m |

Findings:

- Vertical error is the tangent-plane curvature drop: it matches d²/2R within 1 % from 100 m upward at every latitude
  tested. It dominates in 3D for any extent beyond a few tens of metres. A flat ENU placement of a 100 m site is
  1.6 mm low at the corners.
- Off the central meridian the horizontal error is dominated by point-scale variation; it scales as d² and equals
  0.25–0.5 × (scale range × radius) for the square lattice.
- On the central meridian at 300 m height the error has a term linear in d (2.2·10⁻⁷ relative at the equator,
  1.5·10⁻⁸ at 75°). It vanishes at h = 0 (1.8 nm at 10 m). It is the anisotropy of the elevation factor: a horizontal
  ENU length at height h grows by (N + h)/N east-west but (M + h)/M north-south, while the conventional single factor
  uses √(MN). `ElevationScaling.ANISOTROPIC` removes it (verified: residual < 5 % of the Gaussian-factor error), at the
  cost of an affine rather than similarity plan.

### M. Best-first versus depth-first nearest point (µs per query)

JVM 21, 4 CPUs, 512 MB heap, `GEOKIT_SYNTHETIC_BENCH=1`; wall clock on one machine. Two runs, in opposite order:

| Mesh | Run 1 best-first | Run 1 depth-first | Run 2 depth-first | Run 2 best-first | Run 2 k = 8 | Index build |
|---|---|---|---|---|---|---|
| terrain 10k | 13.16 | 11.25 | 13.70 | 11.95 | 17.11 | 23 ms |
| terrain 100k | 12.62 | 11.96 | 13.82 | 13.12 | 21.63 | 81 ms |
| terrain 1M | 19.27 | 17.19 | 20.30 | 18.98 | 25.94 | 519 ms |
| soup 100k | 11.72 | 10.93 | 15.64 | 16.85 | 34.34 | 95 ms |
| soup 1M | 20.54 | 18.73 | 24.55 | 26.23 | 51.86 | 643 ms |

The two searches are within about ±15 % of each other, with no consistent winner. Their order of measurement matters
as much as the algorithm. Best-first is kept for k > 1, where depth-first has no equivalent; `nearestPoint` was not
replaced.

### R. Coverage of 95 % intervals under AR(1) errors (deterministic simulation in `SerialCorrelationTest`)

| Quantity | Setting | Naive | Corrected |
|---|---|---|---|
| Mean | φ = 0.7, n = 500, 400 trials | 0.600 | 0.938 (τ-corrected) |
| Drift rate | φ = 0.9, n = 600 (10 Hz, 60 s), 300 trials | 0.327 | Newey–West 0.623; block bootstrap, b = 9: 0.697; b = 40: 0.850 |

Naive intervals are far too narrow for correlated tracking errors. The corrected ones are better but still under-cover
when the correlation length (here τ ≈ 19 samples) is a sizeable fraction of the record. Longer blocks help.

### S. Robust registration

With 33 % gross outliers among 60 correspondences (rigid, survey-magnitude coordinates, 3 mm noise), RANSAC recovers
exactly the inlier set in fewer than 200 iterations, with a rotation error below 2·10⁻⁴ rad. With 40 % outliers in a
500-point plane, it recovers exactly the inlier set, and the normal agrees with the true one to 10⁻⁸. Horn's solution
on noiseless data at 4.4·10⁶ m agrees to 5·10⁻¹² rad. That is the rounding of the inputs: ½ ulp ≈ 4.7·10⁻¹⁰ m over
a 50 m spread.

### V. Zone 492020 and foot-unit zones

- **The zone 492020 outlier.** At the NGS Alta point the library gives k = 1.000379816033. The 40-digit reference is
  1.000379816026, and PROJ gives 1.000379816005 (its own numerical derivative). NGS lists 1.000379818. The Snyder
  series truncated after A⁴ gives 1.000379818428, and with the A⁶ term 1.000379816405. At all 423 NGS TM example
  points, the A⁴-truncated series matches NGS to within 4.99·10⁻¹⁰, inside the published 10⁻⁹ rounding. Including
  the A⁶ term or computing exactly misses only zone 492020. **The NGS values are consistent with a series truncated
  after A⁴; the library is not changed to match them.** NGS's implementation was not inspected.
- **Foot-unit zones.** The library matches PROJ in feet within 0.0026 ft (0.8 mm) at all 936 points. Within PROJ
  itself, each EPSG foot CRS equals its metre zone divided by the correct foot plus a constant false-origin offset:
  - the offset is the same at every point of a zone to 1·10⁻⁶ ft, so there is no scale or unit error;
  - it is up to 3.3·10⁻⁴ ft where EPSG rounds US-survey-foot origins to 0.001 ft (656 166.667 for 200 000 m);
  - it is 2.6·10⁻³ ft for North Carolina, whose 2 000 000 ftUS is exact while the metre zone uses 609 601.22 m.

  Using the wrong foot would move every point by more than 0.01 ft, and the test confirms it does.

### W. Fuzzing

The GeoJSON suite accepted 111 of 6 000 mutated documents, and all 111 round-tripped through the writer. The LandXML
suite produced 73 surfaces and 55 convertible 3D alignments among accepted documents. Every adversarial structure was
rejected with `IllegalArgumentException`. There were no unexpected exceptions and no case slower than 2 s (each
suite takes about 0.3 s). No defects were found.

## 5. Tests

Final verification on the last code commit: `./gradlew -p libs test --rerun checkKotlinAbi
publishAllPublicationsToLocalTestRepository` and `./gradlew -p libs/consumer-check test` both succeeded. Totals, all
with 0 failures (skipped tests are gated benchmarks and environment-dependent cases):

| Module | Tests | Skipped |
|---|---|---|
| core | 749 | 1 |
| models | 348 | 7 |
| ar | 271 | 0 |
| gnss | 564 | 4 |
| receiver-emlid | 268 | 1 |
| jvm-smoke | 2 | 0 |
| consumer-check | 34 | 0 |

Branch additions: core +83 over 666 and models +55 over 293, both from the Iteration 2 report. For ar, the
Iteration 2 figure of 215 in section 1 is stale: `ef1a458` already had 262 `@Test` methods, and this branch adds 9.
gnss, receiver-emlid, jvm-smoke and consumer-check are unchanged by this branch. The added test classes and their
counts are listed in section 2.

Tolerances that were changed during development were all in tests written on this branch, and each change is
explained in the test:
- **1e-15 → 1e-13** for working-frame round trips: the spacing of doubles at the magnitudes used.
- **1e-12 → 3e-11 rad** for Horn at 4.4·10⁶ m: input rounding.
- **2e-12 → 1e-10** for the library point scale against the 40-digit value: the documented central-difference
  error; the observed difference is 6.5·10⁻¹².
- **0.1 mm → 1 mm** for foot zones against PROJ: the same bound as the existing metre-zone test. The definitional
  check was added separately.
- **Fuzz coverage thresholds:** set below the first observed counts.
- **Lag-1 assertion:** one assertion that rounding-level residuals have no lag-1 correlation was removed, because it
  was false.

No existing test was weakened.

## 6. Defects and findings

- **In this branch's code, found by its own tests before commit:**
  - The terrain ray-hit budget truncated silently; it now fails closed with `HitLimitExceeded`.
  - The LandXML face de-duplication hash fallback was not exact; it now is.
  - The best-first stop condition needed a rounding slack.
  - The tiling documentation over-promised welding across tiles; it was corrected.
- **External data:**
  - The NGS SPCS2022 point scale at zone 492020 (section 4).
  - EPSG foot CRS false origins rounded in one unit (section 4).
- **Existing library code:** no defects found. Fuzzing and the new reference tests passed against the unchanged
  readers and projections.

## 7. Blocked

- **K, IFC specification verification.** The buildingSMART specification hosts (standards.buildingsmart.org,
  ifc43-docs.standards.buildingsmart.org) and www.landxml.org did not resolve from the development environment (DNS
  failure). No specification text was read, so no IFC behaviour was re-verified or changed, and none is claimed.

## 8. Limitations

- C uses ellipsoidal heights only and the projection's own inverse; there is no geoid and no datum transformation.
  Results are for the conformal projections GeoKit implements (TM, LCC, Hotine oblique Mercator variants where an
  inverse exists).
- B's distortion check samples the model box on a lattice (5×5×2 plus an edge lattice and the centre), not every vertex.
  A model that is mostly empty space is judged by its box.
- D is first order. The Monte Carlo agrees at the tested noise (rotation σ ≈ 10⁻⁴ rad), but large rotation uncertainty
  would need a second-order treatment.
- E supports clothoids only. Cubic and sinusoidal spirals and the Bloss curve are reported as unsupported.
- F has no superelevation; cross slope is a single value per call.
- G uses average end area, which differs from the prismoidal formula by ΔS/3·(A₁ + A₂ − 2Aₘ). It does not detect
  overlapping normals when the swath half-width exceeds the curve radius, and it applies no shrink or swell.
- M brings no speed-up for single nearest queries (see benchmarks).
- N welds vertices only within a tile.
- O never splits triangles, so part bounds overlap along seams.
- P is a perspective small-angle formula. It does no simplification itself.
- Q bounds are as tight as the lattice spacing. They are bounds, not the exact Hausdorff distance.
- R's corrected intervals still under-cover under strong correlation; block length is the caller's choice.
- S needs the inlier threshold from the caller. The adaptive iteration bound assumes independent inliers.
- U constructs no exact intersection points; it decides signs only.
- V's foot-zone results inherit the metre definitions: up to 0.8 mm (North Carolina) from EPSG's foot-exact origins.
- L recognises PLY, IFC, E57, LAS and LAZ but cannot read them.
- Nothing has been verified on a device or in the field, and nothing is integrated into the app.

## 9. References

- Fischler, M. A. and Bolles, R. C. (1981). Random sample consensus. Comm. ACM 24(6).
- Torr, P. H. S. and Zisserman, A. (2000). MLESAC. Computer Vision and Image Understanding 78 (MSAC scoring).
- Horn, B. K. P. (1987). Closed-form solution of absolute orientation using unit quaternions. JOSA A 4(4).
- Geyer, C. J. (1992). Practical Markov chain Monte Carlo. Statistical Science 7(4).
- Newey, W. K. and West, K. D. (1987, 1994). HAC covariance; automatic lag selection.
- Politis, D. N. and Romano, J. P. (1992). A circular block-resampling procedure for stationary data.
- Shewchuk, J. R. (1997). Adaptive precision floating-point arithmetic and fast robust geometric predicates.
- Snyder, J. P. (1987). Map Projections — A Working Manual. USGS PP 1395, eq. 8-11.
- Karney, C. F. F. (2011). Transverse Mercator with an accuracy of a few nanometres. J. Geodesy 85 (Krüger series).
- Abramowitz, M. and Stegun, I. A. (1964). Handbook of Mathematical Functions, table 7.7 (Fresnel integrals).
- RFC 7946 (GeoJSON). LandXML 1.2 schema: element usage follows the existing reader; the schema host was not
  reachable, so it was not re-checked.
- Independent tools used while preparing tests, not part of the build: PROJ 9.8.1 / pyproj 3.8.0 (EPSG database);
  mpmath (30–40 digit evaluation).

## 10. Android integration sequence

See [`geokit-phase3-integration-design.md`](geokit-phase3-integration-design.md) (order and device checks) and
[`geokit-advanced-placement-android-design.md`](geokit-advanced-placement-android-design.md) (placement flow). In
short:
1. Content-based format detection.
2. `ArFrames` consolidation.
3. Georeferencing validation.
4. Pipeline-built renderer transform.
5. Affine placements.
6. Uncertainty footprint.
7. Robust registration.
8. Tiling.
9. LandXML design data.
10. GeoJSON export.
11. Drift diagnostics.

Each step stays behind a flag until its device check is written up.

## 11. Backlog

- IFC georeferencing re-check against the specification once the hosts are reachable (K).
- Prismoidal volumes and superelevation in corridors. Detect overlapping section normals.
- Weld across tiles. A simplification pipeline to pair with `LodMath`.
- Exact intersection constructions on top of `RobustPredicates`.
- PLY and LAS readers, behind the same bounded-input contract.
- Second-order uncertainty propagation for poorly conditioned registrations.
- A device verification plan and write-ups for each integration step.

## 12. Final verification and corrections

The merge-preparation review found and corrected defects in the branch's own code: georeferencing validation that was
not fail-safe, an inaccurate core rigid solver, a covariance-bridge rejection, underflowing predicates, unbounded
tiling and plan-grid work, GeoJSON rounding, RANSAC refit cycles, and corridors past the curve radius. Each has a
regression test. The findings, numerical verification, test counts and the merge determination are in
[`../validation/geokit-phase3-6-foundations-validation.md`](../validation/geokit-phase3-6-foundations-validation.md).
