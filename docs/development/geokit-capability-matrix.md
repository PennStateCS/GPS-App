# GeoKit capability matrix (Phase 3–6 foundations)

What the libraries provide for the planned app phases, how each capability was verified, and what it does not do.
"JVM-tested" means unit tests on the JVM; **no capability here has been verified on an Android device or in the field**,
and none of them is integrated into the app. Earlier capabilities (coordinate conversion, SPCS, geoids, surveying
computations, Iteration 2 mesh analysis) are described in [`geokit-reference-catalog.md`](geokit-reference-catalog.md)
and [`geokit-forward-development-report.md`](geokit-forward-development-report.md).

Roadmap phases (renumbered; earlier drafts of these documents used 3 = placement, 4 = design data, 5 = large models,
6 = QC and interoperability):

1. Model interaction stabilization.
2. Precision placement and survey registration.
3. Authoritative georeferenced model integration.
4. Advanced registration and tracking.
5. Professional surveying and construction tools.
6. Large-scale and multiple-model AR.

The branch keeps its name (`feature/geokit-phase3-6-foundations`); the phase numbers below are the roadmap's.

Kinds of verification:
- **Analytic**: closed-form expected values.
- **Independent**: values from a separate implementation or high-precision computation. Each such source is named.
- **Property**: invariants checked on generated data (round trips, brute force, bounds).
- **Snapshot**: pinned outputs of this implementation, used to detect change, not to establish correctness.

| Capability | Main API | Module | Phase | Status | Verification | Does not |
|---|---|---|---|---|---|---|
| Affine transforms with pivots | `Affine3`, `Box3`, `PivotAdjustment` | core | 1, 3 | Complete | Analytic and property (inverse, composition, normals) | Handle projective transforms |
| Staged model placement | `ModelPlacementPipeline` | core | 3 | Complete | Property: stage composition equals per-point evaluation; equivalence with the AR solver | Choose a CRS or frame |
| Georeferencing validation and placement plan | `GeoreferenceValidation`, `PlacementPlan`, `GeoreferenceValidationResult.placementPipeline` | core | 3 | Complete | Exact map (inverse projection + ENU) at random points, end to end through the pipeline (feet, glTF axes, 1.5° convergence, embedded, pivot, registration, rebase); fail-safe cases; mutation checks (missing grid → ENU stage, doubled unit conversion) | Supply a geoid; transform frames; place when any ERROR exists (plan is `Blocked`) |
| Frame and epoch compatibility | `FrameCompatibility`, `FrameRelation`, `EpochRelation` | core | 3 | Complete | Every frame/epoch case; label resolution without guessing | Apply velocities or frame transformations (epoch differences are bounded at 0.1 m/yr) |
| Extent distortion | `ExtentDistortion`, `GridLocalApproximation` | core | 3 | Complete | Analytic: curvature drop d²/2R within 1 %; snapshot; sampled vs 41 × 41 dense maximum | Use orthometric heights; guarantee a bound between samples (`sampledMaxErrorWithin` is sampled) |
| Calibration uncertainty bridge | `CalibrationUncertaintyBridge` | ar | 2, 4 | Complete | Analytic Jacobian vs finite differences; Monte Carlo (40 000 samples); rank-deficient and rounding-negative input at far origins | Second-order effects; similarity (scale) uncertainty |
| Robust registration | `RobustGeometricFit`, `Ransac`, `AbsoluteOrientation` | core | 2, 4 | Complete | Property: exact inlier recovery at 25–40 % outliers; brute-force optimum for exhaustive mode; Horn stationarity; equivalence with `RigidCalibration` (300 random sets, near-collinear, ambiguous); refit cycles stop | Estimate the inlier threshold |
| Correlated-error statistics | `SerialCorrelation`, `BlockBootstrap`, `CorrelatedTrend` | core | 4 | Complete | Simulated coverage (AR(1)); AR(1) closed forms | Give exact coverage under strong correlation (see report) |
| LandXML TIN surfaces | `LandXmlSurface`, `TinValidation` | models | 5 | Complete | Property and analytic fixtures; fuzzing | Read grid surfaces or breaklines |
| Clothoid spirals | `HorizontalElement.Spiral`, `Fresnel` | core | 5 | Complete | Independent: A&S tables, 30-digit mpmath quadrature | Other spiral types (cubic, sinusoidal) |
| 3D alignments | `Alignment3D` | core | 5 | Complete | Analytic lengths; property (locate ↔ pointAt) | Superelevation tables |
| Terrain ambiguity and earthwork | `TerrainElevation`, `SurfaceEarthworks` | models | 5 | Complete | Analytic wedges; fine-grid integration; agreement with the plane method | Shrink and swell factors |
| Corridor sections and volumes | `Corridor`, `SectionTemplate` | models | 5 | Complete | Analytic trapezoids, hand-calculated mixed section, Pappus on an arc; swath reaching the centre of curvature flagged | Detect overlap between neighbouring sections on spirals near the radius |
| k-nearest search | `MeshSpatialIndex.nearestPoints` | models | 6 | Complete | Brute force; benchmark (no consistent speed-up for k = 1) | — |
| Tiling | `MeshTiling` | models | 6 | Complete | Property: area preserved by clipping, single ownership in centroid mode, matching boundary vertices; clipping work bounded | Weld across tiles |
| Partitioning | `MeshPartitioning` | models | 6 | Complete | Property: single ownership, balance, tight bounds | Split triangles |
| LOD arithmetic | `LodMath`, `LodView` | models | 6 | Complete | Analytic (small-angle formula), Hausdorff-bound coverage | Simplify meshes |
| Hausdorff bounds | `HausdorffBoundsEstimator` | models | 5, 6 | Complete | Offset planes bracketed; narrow spike within the upper bound; covering radius checked on dense probes | Exact Hausdorff distance |
| GeoJSON writer and extensions | `GeoJsonWriter`, `GeoJsonFeature.of` | models | 5 | Complete | Read–write–read fixed point; fuzzing; rounding collapse refused; winding on rounded rings; antimeridian bbox | Split antimeridian segments |
| Format detection | `FormatDetection` | models | 1, 3 | Complete | Fixtures, including a binary STL whose header begins with "solid" | Read PLY, IFC, E57, LAS, LAZ |
| Parser hardening | (fuzz suites) | models | 3, 5 | Complete | 12 000 mutated GeoJSON and LandXML cases; adversarial structures | — |
| Exact predicates | `RobustPredicates` | core | 5, 6 | Complete | Exact BigDecimal comparison on near-degenerate, underflowing, subnormal and overflowing input | Construct intersection points exactly |
| Point-scale reference (zone 492020) | (tests) | core | 2 | Complete | Independent: 40-digit Krüger series; PROJ 9.8.1 | — |
| Foot-unit SPCS83 zones | (tests) | core | 2, 3 | Complete | Independent: PROJ 9.8.1 with EPSG definitions (936 points, 104 zones) | Use foot-exact legislated origins (≤ 0.8 mm difference) |
| Numerical regression suite | (tests) | core | all | Complete | Independent references and labelled snapshots | — |
| IFC georeferencing against the specification | — | core | 3 | **Blocked** | The specification hosts were refused by the environment's network proxy (HTTP 403) | — |
