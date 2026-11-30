# GeoKit changelog

One version for all five modules (`GEOKIT_VERSION` in `libs/gradle.properties`). Developer preview: no API stability
promise before 1.0; every public API change is visible in the committed ABI dumps (`libs/<module>/api/*.api`).

## Release process (lightweight)

1. Update this file under **Unreleased** in the same change as the code (API, numerical behaviour, integrity fixes).
2. `.\gradlew.bat -p libs test checkKotlinAbi` — if the API changed on purpose, run `updateKotlinAbi` and commit the dump.
3. `.\gradlew.bat -p libs publishAllPublicationsToLocalTestRepository` then `.\gradlew.bat -p libs/consumer-check test`.
4. For a tagged preview: set `GEOKIT_VERSION` (e.g. `0.2.0-preview1`), move **Unreleased** to a dated heading, tag
   `geokit-v<version>`. No external publishing without approval (see RELEASE-READINESS.md).

## Unreleased (0.1.0-SNAPSHOT)

### AR interaction stabilization follow-up
- `MeshSpatialIndex` precomputes triangle bounds and centroid keys in construction-only primitive
  scratch arrays, avoiding per-comparison triangle allocations; query APIs and tie rules are unchanged.
- `RegistrationAssessment.Result.horizontalScaleDiscrepancyPpm` and `scaleDisplacementM` report
  horizontal weighted RMS spread discrepancy and hypothetical uniform-scale sensitivity, not field
  accuracy or a fitted scale. No scale adjustment or acceptance threshold is introduced.
- `ModelTransform.nudge` delegates ENU to EUS conversion to `ArFrames`. `PlacementInspection.inspect`
  rejects invalid, inverted or overflowing extents instead of returning misleading readiness results.
- `ObservationSession.rejectionCounts` provides a defensive snapshot of actual post-upstream-filter
  exclusions, one primary reason per fix; counts persist until the next start.
- Capture measurement summaries mark available DOP-derived accuracy as `DERIVED_MIXED`, preserve
  supplied origins for reported measurements, and use null for unavailable accuracy. Legacy summaries
  may still use null for estimates. No NMEA fusion or estimator arithmetic changed.
- ABI changes are additive getters/methods; existing constructor signatures are unchanged. New ABI
  entries and tests require the normal build/ABI/consumer validation before release.

### Fused fixes always carry measurement-origin provenance (2026-11-29)
- `NmeaFuser` now attaches a non-null `FixProvenance` to every fused fix and stamps
  `FixProvenance.measurements` with the origin of each measurement the sentence supplied. Previously
  provenance was null unless an arrival time or connection generation was passed in.
- **Behaviour change, intended.** `Fix` is a data class, so `equals`/`hashCode`/`toString` of every fused
  fix change. `Fix.provenance`'s KDoc now states the contract: `null` means nothing was recorded, a
  non-null provenance is **not** a claim that the reference frame is known, and every field stays
  independently nullable. A consumer must test the field it cares about, never the presence of the object.
- Nothing is fabricated: a measurement is tagged only when the sentence actually supplied it, and the
  fuser never fills in `sourceDatum`, `outputDatum`, `coordinateEpochYear` or `transformation`, which it
  cannot know. Pinned by `NmeaFuserMeasurementProvenanceTest`.
- The replay-fixture goldens (`NmeaFixtureGoldenTest`, `EmlidNmeaGoldenTest`) deliberately exclude
  provenance. Their normalisation matched the literal text `", provenance=null)"` and so silently stopped
  excluding anything once stamping became unconditional; it now matches the `provenance=` property by name.
  **The committed fixtures were not regenerated**, so their continued agreement is independent evidence
  that the rest of the fused output is byte-identical.
- Follow-up source inspection: the fuser only populates accuracy from GST or proprietary receiver
  sentences. Platform enrichment and DOP x UERE estimation occur downstream; the fuser does not
  stamp the latter as NMEA. Regression coverage distinguishes GGA-only and GST inputs.
- ABI: `FixProvenance` gained `measurements` (7th component) and `CaptureResult` gained
  `measurementSummary` (30th component). Both are **binary-incompatible** changes to published data
  classes; see `docs/verification/` for the compatibility assessment.

### Bounded JSON available to consumers (2026-11-29)
- `io.github.pennstatecs.geokit.models.glb.BoundedJson` is **public API** (was `internal`), so a consumer that must
  parse untrusted JSON gets the same guarantees instead of reaching for org.json directly or copying the logic:
  strict RFC 8259, iterative (no recursion), depth <= `MAX_NESTING` (128), duplicate member names rejected, every
  rejection an `IllegalArgumentException`.
- Added `parseArray(text, maxChars)` for formats whose root is a JSON array, and a `validate(text, maxChars,
  arrayRoot)` overload. `parseObject` and the two-argument `validate` keep the object-only root that glTF and the
  georeference formats require, so no existing strictness was relaxed.
- ABI: additions only (+10 lines in `geokit-models.api`); nothing removed or changed.
- Motivation: the SurReal AR coordinate-backup import parsed a user-selected file with unbounded recursive org.json.
  It now uses this validator rather than a fork, so the hardening cannot drift from the original.

### GeoKit Models final stabilisation (2026-11-29)
- **Bounded JSON everywhere:** a strict, iterative RFC 8259 validator (depth ≤ 128, unique names) guards every
  external JSON parse in geokit-models. Previously 200,000-level nesting crashed eight public entry points with
  `StackOverflowError`, and `GlbMeshReader`'s guard was bypassed by org.json's lenient syntax (single quotes,
  comments). Non-standard JSON is now rejected consistently. `GltfFactsReader` no longer catches `Throwable`.
- **Typed failures:** `ExplicitGlbPreparation` and `ModelGeoreferenceCodec` throw only `IllegalArgumentException`
  (were `JSONException`, `NoSuchElementException`); `PreparedReferenceReader` likewise (was `ClassCastException`,
  `JSONException`, `EOFException`, `NoSuchElementException`).
- **Prepared placement:** `PreparedModelReference.placementCompatible` uses the prepared target frame and epoch;
  the declared `wgs84-as-itrf2014` ⇄ `itrf2014` alias is the only equivalence.
- **Provenance:** `PreparedModelReference` exposes schema version, operation, `referenceAssumed`, transformation
  status and dataset versions (null where not recorded) and `matchesCurrentRegistry()`; strict schema validation.
- **Normal convention:** metric-space normals were accepted on surfaces sloped < 45° (written wrong by the slope
  angle); the vote now compares both conventions. Unreferenced vertices no longer reject valid models. One Jacobian
  per vertex (was two); half the evidence memory.
- **Fuzzing:** `GeoreferenceFuzzTest` exercises every georeferencing entry point with structure-aware mutations.

### GeoKit Models verification and stabilisation (2026-11-29)
- **Normal convention:** under an anisotropic source unit map (degrees + metres, feet + metres) a stored normal
  can be a coordinate-space covector or a metric normal, and the two give different directions. Reprojection and
  explicit preparation now compare each vertex's normal with the triangle geometry and reject (`INVALID_DIRECTION`)
  when the stored normals follow the other convention; axis-aligned normals and conformal maps are unaffected.
- **Material extensions:** `KHR_materials_volume` is no longer allowed under reprojection (its thickness /
  attenuation distances are model units that reprojection would silently change).
- **Typed errors:** `ModelGeoreferenceCodec.decode` throws `IllegalArgumentException` for malformed JSON or a
  missing `reference` / `origin` object (was `org.json.JSONException`).
- **Verification:** independent pyproj references for positions and directions across the legacy convention,
  geographic, UTM N/S, SPCS (LCC / TM, metres and US survey feet), ECEF and the three output axis conventions
  (`tools/georef/gen_direction_vectors.py`), and for cross-frame preparation per vertex
  (`tools/georef/gen_cross_frame_vectors.py`); CRS / declaration / provenance matrix; byte-level content
  preservation. Test fix: the State Plane test used EPSG 32128 (NAD83 1986), now 6562 (NAD83(2011)).

### GNSS simulation, Emlid lifecycle integrity and verification (2026-11-29)
- **Provenance:** a fix's `arrivalMonotonicMs` / `connectionGeneration` are its GGA's, recorded at ingestion
  (`NmeaFuser.accept(line, arrival, generation)`) and kept through GST hold / timer / EOF release — previously stamped
  at publication by whichever reader released it.
- **TCP:** scope cancellation closes a blocked socket at once; host callbacks run outside the lifecycle lock; a stream
  with no NMEA sentences ends the connection; `BoundedNmeaLines` counts discarded records.
- **Capture admission:** `ObservationSession(admit = { fix, average -> })` replaces `onAveraged`; commit and averaging
  are one step. `EmlidTiltAssociator.evidenceRevision` / `runIfCurrent` make SurReal AR's admission atomic with
  resets; obsolete classifications no longer overwrite tilt status; AR / mock heights are conservative for an IMU
  receiver under a profile without tilt.
- **Simulation fixes:** pivoted covariance factor (valid singular covariances were rejected); HDOP rounding to zero
  rejected; ETC values in plain notation; corrected ETC checksum expectations (Emlid PDF misprints).
- **Simulation additions:** `gstFromCovariance`, `MAX_LINE_LENGTH`, transient outliers, `epochList`,
  `NmeaFaultSchedule.applyToScenario`, codec input limits and canonical-number parsing, centisecond ETC times.
  `@JvmStatic` on simulation/writer object functions (Java binary change).
- **Verification:** NumPy / SciPy Gauss–Markov and covariance references; virtual receiver harness with 35 end-to-end
  scenarios and adversarial fuzzing; Java and Kotlin consumer tests; opt-in performance baseline.

### Full 3-D rigid calibration uncertainty (2026-11-29)
- `RigidCalibrationDiagnostics.uncertainty` → `RigidCalibrationUncertainty`: 6×6 covariance of translation and a
  left-multiplicative target-frame rotation vector, centred at the weighted source centroid (origin form via
  dt = ds + [R̂c]×δθ), absolute or residual-scaled, degrees of freedom, translation / rotation / cross slices,
  parameter-only and independent-point prediction (`CartesianCovariance`).
- `RotationObservability` (fit: target frame; `rotationObservability(points)`: source frame): rotational information
  eigenvalues, strongest / weakest axis (null when repeated), weakest lever arm, conditioning, rank deficiency.
- References `tools/calibration/gen_rigid_uncertainty_vectors.py` (25 cases + 4 Monte Carlo designs × 10 000 refits);
  Kotlin and Java consumer tests.

### Calibration validation (2026-11-29)
- Independent NumPy / SciPy references for geokit-ar `.calibration` (`tools/calibration/gen_calibration_vectors.py`,
  105 byte-reproducible cases): exact rational translations, SVD Procrustes headings, weighted Kabsch (det +1), QR
  parameter covariance, leave-one-out refits, 60-digit geometry, SciPy Huber optimisation, 20 000-sample Monte Carlo.
- New `InsufficientControlGeometryException` (an `IllegalArgumentException`) for geometry that cannot determine the
  transform; `leaveOneOut` reports only that per point, any other failure propagates (it used to turn every
  `IllegalArgumentException`, including overflow, into "insufficient geometry").
- `CalibrationUncertainty` is parameterised at the weighted source centroid (`centroid`, `centredParameterCovariance()`);
  `parameterCovariance()` keeps its meaning (exact transform). Fixed ~1e-6 relative error in `propagated` at UTM
  offsets (cancellation through the origin-referenced covariance).
- `geometry()` minor spread from projections (was (a+b−gap)/2: 2.3e-6 relative error for a nearly collinear network).
- `RigidCalibration.fit`: Gauss–Newton polish after Horn (rotation error 1.2e-5 → 4.3e-11 for nearly collinear
  controls); collinearity checked in the weighted geometry.
- `robustHeading` floors weights instead of underflowing to zero (which threw); residual statistics that overflow are
  rejected instead of reported as infinity.
- README: conventions, weights, residual kinds, covariance assumptions, limits, verified-accuracy table;
  `docs/rigid-calibration-covariance.md` designs (does not implement) 6-parameter rigid covariance.

### Uncertainty propagation validation (2026-11-28)
- PROJ reference Jacobians (`tools/stats/gen_propagation_vectors.py`) for UTM / SPCS projections and ITRF2014 →
  NAD83(2011) / ITRF2020 datum transformations at three epochs; analytic geoid, pole and stakeout checks.
- `SurveyUncertainty.jacobian` rejects a step across a discontinuity (forward / backward derivatives disagree): UTM
  hemisphere or zone changes, a raw antimeridian wrap, geoid tile / model jumps.
- `SurveyUncertainty.datum` takes the ellipsoids from the datums (parameters removed) and requires
  `modelCovarianceEnu` (transformation uncertainty is never assumed zero).
- `SurveyUncertainty.orthometric` returns null when a perturbed lookup changes model or vertical datum.
- `Utm.projection(zone, hemisphere)` is public (a fixed zone for propagation).
- Fixed: `CartesianCovariance.transform` measured roundoff against the input scale, so amplifying Jacobians with a
  singular result (e.g. a 10 km pole at zero tilt) were rejected; tolerances are now relative to each output term.

### Independent statistics validation (2026-11-28)
- Reference vectors from NumPy 2.5.5 / SciPy 1.18.1 (`geokit-core/tools/stats/gen_stats_vectors.py`, seed 20261128)
  for 2-D / 3-D covariance, ellipses, ellipsoids, running and weighted statistics and weighted least squares; weighted
  expectations in exact rational arithmetic.
- Fixed: `CartesianCovariance` / `HorizontalCovariance` rejected valid singular covariances (rotated rank-one / rank-two)
  because the pairwise bound had no roundoff tolerance; now 1e-12 relative, as documented for the determinant.
- Fixed: running and weighted accumulators lost ~1e-9 relative precision at ECEF offsets; samples are now accumulated
  relative to the first sample (1e-12 vs batch references).
- Fixed: `WeightedLeastSquares` computed the parameter covariance eagerly, so a covariance overflow failed a valid fit;
  covariances are now computed on request and throw `IllegalStateException` only from the accessor.
- Documented the supported numerical domain (geokit-core README).

### Traditional surveying calculations
- Added plane traverse closure, interior-angle closure, Bowditch and transit correction, and differential leveling closure and adjustment.
- Standalone APIs; no live application changes.

### Advanced uncertainty and calibration
- Online Cartesian sample covariance, Gaussian confidence ellipsoids and QR parameter covariance.
- Linearized heading/translation uncertainty and independent-point covariance propagation.
- Leave-one-out controls, horizontal geometry spread, Huber heading fitting and weighted full 3D rigid alignment.
- No changes to live capture or AR placement; field and full build verification pending.

### Calibration mathematics
- Added Cartesian covariance, ECEF/ENU rotation, linear covariance propagation and weighted QR fitting.
- Added weighted translation/heading calibration, inverse transforms and control/check-point residual reports.
- Standalone additive APIs; no capture or AR behavior changes.

### Horizontal uncertainty foundations
- Added local east/north covariance validation, Gaussian confidence ellipses and horizontal RMS in geokit-core.
- Added online Bessel-corrected horizontal sample covariance with explicit insufficient-sample results.
- Additive APIs only; existing GNSS capture, accuracy display and AR behavior are unchanged.

### Final integrity and extraction pass (2026-11-28)
- **Occupation integrity:** NOT_APPLICABLE epochs bind the antenna group (a pole tip can no longer join an
  average of NOT_APPLICABLE epochs — confirmed defect); `commit(evidence)` replaced by single-use `Admission`
  tokens (`lastAdmission`, `commit(token): Boolean`); a `Stop` is terminal (`stoppedBy`).
- **Observation provenance:** `Fix.provenance` (`FixProvenance`: source/output datum, coordinate epoch,
  transformation, host-monotonic arrival); `Fix.withArrival`; `FixDatumNormalizer.normalize` records provenance and
  refuses double normalisation. SurReal AR's identity-keyed datum and arrival maps are gone.
- **Emlid:** `EmlidTiltAssociator` — asynchronous ETC↔fix association with an arrival-based deadline and reset
  generations; `EmlidTiltAssociator.timeOfDaySeconds`.
- **geokit-gnss:** `link.probe` (`NmeaTcpProbe`, `NmeaProbeConfig`, `NmeaProbeResult`, verdicts / counters,
  `NmeaProbeClassifier`): bounded, cancellable TCP/NMEA receiver probe; `time.HostClockOffset`;
  `AccuracyEstimate.reported`.
- **geokit-core:** `grid` (`ProjectedGrid`, `GridRequest`, `GridResult`, `GridSpacing`) — survey grids in one CRS
  (fixes SurReal AR mixing UTM zones / hemispheres across a viewport); capability discovery
  (`CoordinateCapabilities`, `FrameTransformationRegistry.reachability`, `CrsCatalog` counts / status,
  `GeoidModelCapability`); `Epochs` (Java-friendly epochs).
- **geokit-ar:** `screenEdgePoint` (off-screen arrow maths; returns null instead of crashing on oversized margins);
  `LocalizationAccuracy` (negative / non-finite accuracies never localize or count as an improvement — confirmed
  defects in SurReal AR's gates fixed); `ArPlacementError` rejects negative accuracy.
- **Placement (SurReal AR):** one `PlacementResolution` for renderer, readiness and preview; the preview includes
  saved moves.
- **Golden tests:** NMEA fusion goldens keep their values; fix text is serialised as before provenance existed.

### Surveying integrity
- `OccupationReferenceGate`: averaging is suspended while reference evidence is insufficient and the occupation stops
  after a configurable `referenceLossMs` (`REFERENCE_UNCERTAIN`, `RECEIVER_WARNING`); NOT_APPLICABLE evidence after a
  pole-tip binding stops (`REFERENCE_CHANGED`); provenance comes only from averaged epochs (`commit`,
  `uncertainAveraged`, `averagedByReference`).
- `ObservationSession(onAveraged = …)` reports each fix actually averaged.
- SurReal AR: AR altitude AUTO needs a valid vertical-accuracy figure (RTK status alone is not evidence; invalid / marker
  figures rejected); explicit Stored accepts unverified accuracy; no live-height substitute for a missing point height.

### Coordinate conversion
- One calculation for a position and its elevation details: `PipelineCoordinate.heightDetail` (h used, its frame, N,
  geoid model); `ConvertedCoordinate.geoid18EllipsoidalHeightM` / `geoid18UndulationM`. GEOID18 N is the N used, never
  re-derived from a displayed value. Numbers unchanged (golden / identity tests).
- `SourcePosition` rejects invalid input (non-finite or out-of-range lat/lon, non-finite epoch, NaN/infinite heights:
  unknown is `null`).

### Public API (breaking, SurReal AR updated)
- Removed `PipelineCoordinate.legacy` and `OccupationReferenceGate.uncertainAdmitted`.
- Now internal: `ModelHeightConverter`, `BetaCoordinateConverter`, `Lcc1`, `HomB`, the standard NMEA parsers
  (`GgaParser`, `RmcParser`, `GsaParser`, `ZdaParser`, `GstParser`, `AccuracyParser`; `DefaultNmeaRegistry` is the
  entry point), `GlbContainer.readHead`.
- Renamed `AccuracyEstimator.Accuracy1Sigma` → `AccuracyEstimate(horizontalM, verticalM)`, `estimate1SigmaMeters` →
  `estimate`; `StakeoutGuidance` `…Meters` parameters/fields → `…M`.
- `SpcsZone.areaOfUse` is a read-only `List<Double>` (was a mutable shared `DoubleArray`).
- ABI baseline introduced (KGP built-in, experimental ABI validation).

### Earlier in the developer preview (2026-11-28, merged at 9f58d17)
- Reliability: `TcpNmeaSource.start()` single connection; fail-closed correction age in `ObservationSession`.
- New mechanisms: `CorrectionAgeMonitor`, `NmeaFraming`, `HeightAdmission`, `EpochReference` + `OccupationReferenceGate`,
  `EmlidEpochReference`, `EmlidReachModel.hasImu`, conservative Emlid unknown-output rule, `GroundHeightHysteresis`,
  `ModelTransform.verticalExtent`, `VerticalAccuracyValidity.classify(vAcc, stdDevUp)`, `CaptureResult.hAccReported`.
- `PipelineCoordinate.zoneLabel` / `verticalDatumName`.
- Build: Java 17 API enforced; local Maven publishing (sources JARs, GPL-3.0 POM, LICENSE in JARs); `consumer-check`;
  architecture guard tests.

### Known limitations
- GEOID2022, NSRS2022 frames and SPCS2022 are NGS beta products (opt-in, not authoritative).
- `ModelTransform` previews ignore AR "move" shifts in the readiness preview.
- Java: Kotlin objects need `INSTANCE`; functions taking `CoordinateEpoch` (value class) are not callable from Java.
- No end-to-end field accuracy validation; nothing here is survey-grade certified.


### Connection-scoped Emlid association (unreleased)

- TCP fixes now carry their originating reader generation and a monotonic timestamp recorded before publication.
- Tagged ETC callbacks and synchronous connection notifications prevent delayed fixes and old reader lines from being associated across reconnects.
- Emlid association, insertion and reset share one lock; both synchronous and suspending paths reject obsolete evidence.
- Application capture treats invalidated connection evidence conservatively. New public constructor parameters and provenance fields require recompilation of existing binary consumers.


### Point exchange (unreleased)
- Fixed-schema survey point CSV round-trip, POINT/POINT Z WKT round-trip and WGS84 GeoJSON point export; no new dependencies or app changes.


### Plane survey geometry (unreleased)
- Added bearing reconstruction, grid forward/inverse, polygon area/perimeter and slope reduction.


### GNSS protocol utilities (unreleased)
- Added RTCM3 framing, CRC-24Q, incremental decoder and NTRIP source-table stream metadata parser.


### Synthetic GNSS (unreleased)
- Added deterministic stationary/moving test trajectories and GGA/RMC sentence generation with configurable noise and correction/quality transitions.

### Extended GNSS simulation (unreleased)
- Timed waypoint trajectories, temporally correlated noise, deterministic drift, GST generation and virtual-time NMEA fault scheduling.


### Further offline simulation (unreleased)
- Persistent position bias steps, cross-axis Gaussian covariance, versioned virtual receiver traces and reconnect/clock-discontinuity scenarios.
- Documented synthetic Emlid ETC generation, pole geometry and tilt-loss/recovery traces. Physical accuracy remains unverified.
