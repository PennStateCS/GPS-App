# GeoKit Phase 3–6 Foundations and Interoperability Expansion — Report

Branch `feature/geokit-phase3-6-foundations`, started from `main` at `ef1a458` (PR #50 merged). This report is
updated as each workstream lands. Status values: **Complete** (implemented, tested, documented), **Partial**
(implemented with stated gaps), **Not started**, **Blocked** (with reason).

## 1. Starting state

- Modules (frozen): `geokit-core` ← `geokit-ar`, `geokit-gnss`, `geokit-models`; `geokit-emlid` → `geokit-gnss`.
  Explicit API mode and committed ABI dumps; libraries do not log; invalid arguments throw `IllegalArgumentException`,
  unavailable data is returned as typed results.
- Test counts at `ef1a458` (Iteration 2 report): core 666, ar 215, gnss 564, models 293, emlid 268, jvm-smoke 2,
  consumer-check 30, 0 failures.
- Reused capabilities: `RigidTransform3`/`SimilarityTransform3`/`Rotation3`/`NormalTransform` and
  `TransformUncertainty` (core); `ModelGeoreferencing` (units, axes, θ, horizontal scale, origin);
  `ProjectionDistortion` and `GridGroundScale`; `LocalEnu`; `SpcsZones`; `RigidCalibration`,
  `RigidCalibrationUncertainty` (ar).

## 2. Workstream status

| Workstream | Capability | Future phase | Status | Verification | Commit |
|---|---|---|---|---|---|
| A | `Affine3`, `Box3`, `PivotAdjustment`, `ModelPlacementPipeline`, `ModelGeoreferencing.localAffine` | 3 (placement) | Complete | `Affine3Test` (13), `ModelPlacementPipelineTest` (8), solver-equivalence test in `CalibrationUncertaintyBridgeTest` | df3371b, (D commit) |
| B | `GeoreferenceValidation` → issues + `PlacementPlan` | 3 | Complete | `GeoreferenceValidationTest` (10) | bb1c29a |
| C | `GridLocalApproximation`, `ExtentDistortion` | 3 | Complete | `ExtentDistortionTest` (8) | bb1c29a |
| D | `CalibrationUncertaintyBridge`, `CoreRigidUncertainty`, `FootprintUncertainty` | 3 | Complete | `CalibrationUncertaintyBridgeTest` (9) | (D commit) |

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

`GeoreferenceValidation.validate(georef, modelExtent, workingFrameId, toleranceM, elevationScaling)` returns
`GeoreferenceIssue`s (severity INFO/WARNING/ERROR and a code) and a `PlacementPlan`, never throwing for data problems:

- Checks: provenance authority; vertical reference (orthometric heights need a geoid, which is reported and not
  applied; site datums noted); missing epoch; frame mismatch with the caller's frame (ERROR: no datum transformation is
  applied or invented); CRS identity against `SpcsZones` and the origin against the zone's area of use; projection
  conformality at the origin; grid-length models with s ≠ 1; ground-length models whose s differs from the combined
  factor at the origin by more than 10 ppm.
- Plans: `TangentPlane` (target already ENU about a geodetic origin: one exact rigid map), `LocalApproximation` (one
  affine model→ENU map reproduces the sampled model within tolerance, from C), `PerPointProjection` (nonlinear map
  needed: per-vertex inverse projection or tiling), `ControlRegistrationRequired` (site grid with no geodetic relation),
  `Unavailable` (with reason).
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

## 5. Tests added (counts at the commit that added them)

- core: `Affine3Test` 13, `ModelPlacementPipelineTest` 8, `ExtentDistortionTest` 8, `GeoreferenceValidationTest` 10.
  Core total 706, 0 failures.
- ar: `CalibrationUncertaintyBridgeTest` 9, covering propagation equality for 4 rotations × 2 centres × 3 origins, the
  origin-form reorder, analytic J against central differences of the exact reparameterisation (h = 10⁻⁶,
  agreement 10⁻⁶), deterministic Monte Carlo (40 000 samples, seed 2024, 3 % tolerance on a ≈0.7 % sampling
  error), correlated and rank-deficient covariance, UTM-magnitude centroids, footprint, and solver-to-pipeline
  equivalence.

## 6. Limitations (so far)

- C uses ellipsoidal heights only and the projection's own inverse; there is no geoid and no datum transformation.
  Results are for the conformal projections GeoKit implements (TM, LCC, Hotine oblique Mercator variants where an
  inverse exists).
- B's distortion check samples the model box on a lattice (5×5×2 plus an edge lattice and the centre), not every vertex.
  A model that is mostly empty space is judged by its box.
- D is first order. The Monte Carlo agrees at the tested noise (rotation σ ≈ 10⁻⁴ rad), but large rotation uncertainty
  would need a second-order treatment.
