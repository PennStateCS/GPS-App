# GeoKit capability matrix (Phase 3–6 foundations)

What the libraries provide for the planned app phases, how each capability was verified, and what it does not do.
"JVM-tested" means unit tests on the JVM; **no capability here has been verified on an Android device or in the field**,
and none of them is integrated into the app. Earlier capabilities (coordinate conversion, SPCS, geoids, surveying
computations, Iteration 2 mesh analysis) are described in [`geokit-reference-catalog.md`](geokit-reference-catalog.md)
and [`geokit-forward-development-report.md`](geokit-forward-development-report.md).

Phases: 3 = advanced placement, 4 = design data (alignments, surfaces, corridors), 5 = large models and streaming,
6 = quality control and interoperability.

Kinds of verification:
- **Analytic**: closed-form expected values.
- **Independent**: values from a separate implementation or high-precision computation. Each such source is named.
- **Property**: invariants checked on generated data (round trips, brute force, bounds).
- **Snapshot**: pinned outputs of this implementation, used to detect change, not to establish correctness.

| Capability | Main API | Module | Phase | Status | Verification | Does not |
|---|---|---|---|---|---|---|
| Affine transforms with pivots | `Affine3`, `Box3`, `PivotAdjustment` | core | 3 | Complete | Analytic and property (inverse, composition, normals) | Handle projective transforms |
| Staged model placement | `ModelPlacementPipeline` | core | 3 | Complete | Property: stage composition equals per-point evaluation; equivalence with the AR solver | Choose a CRS or frame |
| Georeferencing validation and placement plan | `GeoreferenceValidation`, `PlacementPlan` | core | 3 | Complete | Exact map (inverse projection + ENU) at random points; issue cases | Supply a geoid; transform frames |
| Extent distortion | `ExtentDistortion`, `GridLocalApproximation` | core | 3 | Complete | Analytic: curvature drop d²/2R within 1 %; snapshot | Use orthometric heights |
| Calibration uncertainty bridge | `CalibrationUncertaintyBridge` | ar | 3 | Complete | Analytic Jacobian vs finite differences; Monte Carlo (40 000 samples) | Second-order effects |
| Robust registration | `RobustGeometricFit`, `Ransac`, `AbsoluteOrientation` | core | 3, 6 | Complete | Property: exact inlier recovery at 25–40 % outliers; brute-force optimum for exhaustive mode; Horn stationarity | Estimate the inlier threshold |
| Correlated-error statistics | `SerialCorrelation`, `BlockBootstrap`, `CorrelatedTrend` | core | 3, 6 | Complete | Simulated coverage (AR(1)); AR(1) closed forms | Give exact coverage under strong correlation (see report) |
| LandXML TIN surfaces | `LandXmlSurface`, `TinValidation` | models | 4 | Complete | Property and analytic fixtures; fuzzing | Read grid surfaces or breaklines |
| Clothoid spirals | `HorizontalElement.Spiral`, `Fresnel` | core | 4 | Complete | Independent: A&S tables, 30-digit mpmath quadrature | Other spiral types (cubic, sinusoidal) |
| 3D alignments | `Alignment3D` | core | 4 | Complete | Analytic lengths; property (locate ↔ pointAt) | Superelevation tables |
| Terrain ambiguity and earthwork | `TerrainElevation`, `SurfaceEarthworks` | models | 4 | Complete | Analytic wedges; fine-grid integration; agreement with the plane method | Shrink and swell factors |
| Corridor sections and volumes | `Corridor`, `SectionTemplate` | models | 4 | Complete | Analytic trapezoids, hand-calculated mixed section, Pappus on an arc | Detect overlapping normals on tight curves |
| k-nearest search | `MeshSpatialIndex.nearestPoints` | models | 5 | Complete | Brute force; benchmark (no consistent speed-up for k = 1) | — |
| Tiling | `MeshTiling` | models | 5 | Complete | Property: area preserved by clipping, single ownership in centroid mode, matching boundary vertices | Weld across tiles |
| Partitioning | `MeshPartitioning` | models | 5 | Complete | Property: single ownership, balance, tight bounds | Split triangles |
| LOD arithmetic | `LodMath`, `LodView` | models | 5 | Complete | Analytic (small-angle formula), Hausdorff-bound coverage | Simplify meshes |
| Hausdorff bounds | `HausdorffBoundsEstimator` | models | 5, 6 | Complete | Offset planes bracketed; narrow spike within the upper bound; covering radius checked on dense probes | Exact Hausdorff distance |
| GeoJSON writer and extensions | `GeoJsonWriter`, `GeoJsonFeature.of` | models | 6 | Complete | Read–write–read fixed point; fuzzing | Split antimeridian segments |
| Format detection | `FormatDetection` | models | 6 | Complete | Fixtures, including a binary STL whose header begins with "solid" | Read PLY, IFC, E57, LAS, LAZ |
| Parser hardening | (fuzz suites) | models | 6 | Complete | 12 000 mutated GeoJSON and LandXML cases; adversarial structures | — |
| Exact predicates | `RobustPredicates` | core | 5, 6 | Complete | Exact BigDecimal comparison on near-degenerate input | Construct intersection points exactly |
| Point-scale reference (zone 492020) | (tests) | core | 6 | Complete | Independent: 40-digit Krüger series; PROJ 9.8.1 | — |
| Foot-unit SPCS83 zones | (tests) | core | 6 | Complete | Independent: PROJ 9.8.1 with EPSG definitions (936 points, 104 zones) | Use foot-exact legislated origins (≤ 0.8 mm difference) |
| Numerical regression suite | (tests) | core | all | Complete | Independent references and labelled snapshots | — |
| IFC georeferencing against the specification | — | core | 3 | **Blocked** | The specification hosts were unreachable from the development environment | — |
