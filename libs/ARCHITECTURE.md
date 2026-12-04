# GeoKit architecture

This file fixes the module structure of the GeoKit libraries and the boundary with the SurReal AR
app. The structure is **frozen**: new features go into the module that owns the responsibility.
Adding a sixth module, changing a dependency direction, or changing a public API in an incompatible
way needs an explicit architectural review (a short written justification in the pull request).

The libraries stay at `0.1.0-SNAPSHOT`: the boundaries are settled, but the APIs are not promised to
be stable (1.0) while the app and its field workflows mature.

## Dependency graph

```
                 geokit-core
               ↗     ↑      ↖
     geokit-ar   geokit-gnss   geokit-models
                     ↑
           geokit-receiver-emlid   (← future geokit-receiver-<vendor>)

   app (SurReal AR)  →  all five          geokit-jvm-smoke (tests only) → core, emlid, models
                                          consumer-check (separate build) → the published artifacts
```

Arrows point at what a module depends on. Rules:

- The graph is acyclic. `geokit-core` depends on nothing in GeoKit.
- `geokit-gnss`, `geokit-ar` and `geokit-models` depend only on `geokit-core`, never on each other.
- A receiver module depends on `geokit-gnss` (as `api`). Nothing in GeoKit depends on a receiver module.
- No library depends on Android, AndroidX, ARCore, Filament, Hilt/javax.inject, Room, DataStore or any
  `app.surrealar.*` type. All libraries are plain Kotlin/JVM with `explicitApi()`.
- Libraries never log through Android. `geokit-gnss` (and modules built on it) log through
  `GnssLog`/`LinkLog`, installed by the host; `geokit-core`, `geokit-ar` and `geokit-models` don't log
  at all — they return results and the app logs.

## What each module owns

| Module | Owns | Does not own |
|---|---|---|
| `geokit-core` | Plane survey computations (`survey`: traverse closure and Bowditch / transit adjustment, differential leveling, bearings, forward / inverse, polygon area, slope), point exchange (`exchange`: CSV, WKT, GeoJSON), covariance / uncertainty (`accuracy`, `stats`), Projected survey grids (`grid.ProjectedGrid`, one CRS per grid, `GridSpacing`), capability discovery (`capability.CoordinateCapabilities`, `FrameTransformationRegistry.reachability`, `GeoidModelCapability`), Java epoch facade (`convert.Epochs`), Ellipsoids/ECEF, datum transformations (ITRF2014 ⇄ NAD83(2011) ⇄ ITRF2020, opt-in NSRS 2022 beta frames) and the one datum step `GeodeticDatum.transformTo`, projections (TM/LCC/HOM, UTM, State Plane, SPCS2022 beta zones), geoid models (GEOID18, EGM96, EGM2008, time-dependent GEOID2022), the coordinate-conversion engine and unified `ConversionPipeline` (`convert`: legacy, global-model and beta outputs, unit rules incl. SPCS2022 international feet), local ENU, geodesics, accuracy conventions, horizontal covariance and Gaussian confidence ellipses, online sample covariance, statistics, heading (incl. signed angle wrap `HeadingMath.normalize180`), stakeout guidance, lat/lon validation (whole-position gate and per-field parts) | Settings, display formatting and labels, model loading/threading policy, fallbacks, persistence |
| `geokit-gnss` | Observation provenance (`FixProvenance`: datum normalisation and arrival travel with the fix; `FixDatumNormalizer.normalize`), TCP/NMEA receiver probe (`link.probe.NmeaTcpProbe`), host-clock offset (`time.HostClockOffset`), NMEA framing/checksum (`NmeaFraming`), parsing and its extension point for vendor sentences, epoch fusion, fix and satellite models, accuracy estimation and validity (`VerticalAccuracyValidity`, `CorrectionAgeMonitor`), averaged capture and its receiver-neutral admission mechanisms (`HeightAdmission`, `EpochReference` + `OccupationReferenceGate`), the TCP source and reconnect loop, replay, receiver-neutral contracts (`ReceiverDevice`, profiles' accuracy classes), antenna geometry, fix datum normalisation | Anything vendor-specific; thresholds, warning precedence and wording |
| `geokit-receiver-emlid` | Emlid Reach: HTTP/socket.io status, discovery, device models (incl. `hasImu`) and antenna offsets, Emlid NMEA sentences (EBP/ETC) and their diagnostics view, tilt-state association (`EmlidTiltTracker`, asynchronous `EmlidTiltAssociator`), position-reference rules (`EmlidPositionReference`, conservative for an unknown output setting) and their mapping to the neutral gate (`EmlidEpochReference`) | Generic NMEA, UI, compensation settings and confirmation workflow |
| `geokit-ar` | screen-edge projection (`screenEdgePoint`), tap rays and on-screen boxes (`screenRay`, `projectBoxToScreen`), pinhole field of view (`CameraOptics`), 4×4 inverse and camera position (`ArFrames.invert`, `cameraPosition`), localization accuracy validity / material improvement (`LocalizationAccuracy`), AR ⇄ geodetic frame conventions, rigid transforms and model placement matrices (`ModelTransform`: compose, inverse, vertical extent — the one placement implementation the renderer, readiness and preview share), AR movement maths, screen projection, AR-vs-GNSS offsets and a rough placement error estimate, floor selection and ground-height stabilisation (`GroundHeightHysteresis`); control-point calibration maths (`.calibration`: translation, heading, vertical-only, rigid and similarity fits; geometry, comparison and candidate assessment) | ARCore sessions/anchors, camera, Filament, lifecycle, quality *policies* |
| `geokit-models` | GLB/glTF container parsing and validation, resource URIs and sidecar files, model facts and bounds, georeference detection and reprojection | Filament, import UI, readiness *policy* |
| app | Android lifecycle and permissions, UI/navigation, ARCore sessions and anchors, Filament rendering and native resource ownership, Room and migrations, DataStore settings, app policies (AR gates, quality levels, altitude policy, visibility, save rules), model-readiness decisions tied to Filament, diagnostics/logging, persistence of points and model adjustments | Reusable maths or protocols |

Pure Kotlin code may stay in the app when it is app policy (thresholds tuned in the field, wording,
storage rounding). "It has no Android imports" is not a reason to move code into a library.

## How the app plugs into the libraries

- **Settings → neutral types.** App settings enums are mapped to library types in thin adapters, e.g.
  `app/.../coords/CoordinateSettingsMapping.kt` (`LinearUnit → LengthUnit`, `OutputDatum →
  GeodeticDatum`, `VerticalReference → convert.VerticalReference`, settings → `OutputSystem`) and
  `coords/FeedDatumMapping.kt` (`ReceiverDatum → FixDatum`). The libraries never see a settings class.
- **App types stay in the app.** `ConvertedPosition`, `Coordinate`, Room entities and `ModelPlacement.resolve`
  (an extension over entities) are app-side; adapters translate at the edge. The app `coords/CoordinateConverter`
  maps settings to one `ConversionPipeline` request (`CoordinateSettingsMapping.toConversionRequest`) and maps the
  result back; its elevation details run the pipeline again for h and N (correct, but redundant work: technical
  debt). `TimeDependentGeoid` / `Geoid2022TimeDependent` in the app are typealiases of
  the library types; the app `SourcePosition` is a compatibility shape (`toGeoSource()`). Coordinate-set
  statistics and bounding boxes (`CoordinateStatsCalculator`) stay app-side: they aggregate app domain objects,
  and the plain min/max box is not antimeridian-aware like `crs.AreaOfUse`.
- **Receiver-specific extensions.** `geokit-gnss` parses standard NMEA (`DefaultNmeaRegistry.standardParsers()`)
  and accepts extra sentence parsers (a map of sentence tag → `SentenceParser`) in
  `DefaultNmeaRegistry.create(..., extraParsers)` for live data and `ReplayAdapter(..., extraParsers)` for
  replay. `NmeaFuser.extraSentenceStats` records every parsed sentence that does not feed a fix: count,
  latest sentence and sticky flags (`FlaggedNmeaSentence`) per tag. It never changes fixes. A receiver
  module ships its parsers and a typed view of those stats (Emlid: `EmlidNmea.parsers`,
  `EmlidNmeaDiagnostics.from`); the app registers them through the receiver profile
  (`ExternalReceiverProfile.extraParsers`) and its diagnostics read the vendor view. `geokit-gnss` never
  names a vendor sentence.
- **Mechanism in GeoKit, values in the app.** The app keeps field-tuned values in thin adapters over library
  mechanisms: `CorrectionMonitorPolicy.newCorrectionAgeMonitor` (15 s stale, capture aging limit, 2 s / 3 s
  recovery) over `CorrectionAgeMonitor`; `CaptureHeightGate` (log wording) over `HeightAdmission`;
  `CaptureReferenceGate` (Emlid evidence) over `OccupationReferenceGate`; `GroundSnapper` (3 cm, 15 frames) over
  `GroundHeightHysteresis`; `NmeaLineClassifier` (sentence buckets incl. Emlid names) over `NmeaFraming`.
  `CorrectionAgeState` and `EpochReference` are used directly from the libraries; the app typealiases that
  once wrapped them have been removed.
- **Logging.** The app installs `AndroidGnssLogger` and passes `DiagnosticsLinkLog`; libraries that don't
  log return results (`Result`/sealed types with reasons) and the app writes the log lines.

## Where new work goes

| New work | Module |
|---|---|
| Earth maths, a new projection or datum, coordinate conversion features | `geokit-core` |
| A new standard NMEA sentence, fusion or accuracy logic, a new transport | `geokit-gnss` |
| A new receiver brand | new `geokit-receiver-<vendor>` (the one sanctioned way to add a module; see libs/README.md) |
| AR placement or alignment maths | `geokit-ar` |
| Model file parsing/validation/georeferencing | `geokit-models` |
| UI, settings, persistence, ARCore/Filament, field-tuned policy | app |

## Numerical compatibility

Behaviour is pinned by golden and reference tests; a change that alters them needs a stated reason.

- Coordinates: `app CoordinateConverterGoldenTest` (bit-exact output over datums × systems × units ×
  heights), geokit-core `CoordinateConverterTest` / `ReferencePointsTest` (PROJ, NCAT, NGS GEOID18),
  `SpcsZonesTest`, `UtmProjTest`, `Geoid18GridTest` (fails, never skips, if the grid is missing).
- GNSS: NMEA fixture replays and fuser tests in geokit-gnss (and the Emlid capture tests in
  geokit-receiver-emlid).
- AR: `app ModelTransformGoldenTest` (library transform = old `android.opengl.Matrix` sequence, bit-exact).
- Models: `app GlbGeoreferenceGoldenTest` (exact reprojected bytes on Android's org.json) and the
  key-order-independent digest test in geokit-models.
- Conventions that never change silently: horizontal accuracy is a 68 % radius, vertical 1σ; `Double`
  for geodetic values (AR render types are `Float`); units in names; `null` = unknown, never 0 (0.0 is a
  real height); the GEOID18 lookup is at the NAD83(2011) position; stored enum tokens
  (`ModelPlacementOrigin`) and the reprojection marker `wgs84-enu-north+z-v2` keep their spelling.

## Error handling and input validation (conventions)

| Situation | GeoKit does | Examples |
|---|---|---|
| Invalid caller argument (a programming error) | throws `IllegalArgumentException` (`require`) | `SourcePosition` with out-of-range / non-finite lat-lon, NaN epoch or NaN height; UTM zone outside 1..60; non-EGM model in `HeightOutput.Global`; beta request without `allowBeta` |
| Unsupported system / unknown identifier passed as a literal | throws `IllegalArgumentException` | unknown SPCS83 EPSG in `TargetSystem.StatePlane` |
| Unsupported or unverified transformation in a configured registry | typed result where the caller can act (`FrameTransformationLookup.Unavailable`, `ModelHeight.FrameUnavailable`); `IllegalStateException` from `transformTo` / beta horizontal output, whose callers chose the registry | NATRF2022 without the beta registry |
| Missing measurement data | `null` plus a reason (never 0) | `heightM == null` + `HeightUnavailableReason.NO_ELLIPSOIDAL_HEIGHT`; `AccuracyEstimate(null, null)` |
| Unavailable dataset (not loaded, outside coverage, missing pack) | typed result, never a substitute model | `GeoidResult.Unavailable` (`DATA_LOADING`, `OUTSIDE_COVERAGE`, `TILE_NOT_AVAILABLE`, `LOAD_FAILED`); `ModelHeight.MissingModel` |
| Malformed external data (NMEA, glTF/GLB, receiver JSON) | rejected and counted, never thrown into the stream | `NmeaRegistry.parse` → null + statistics; `NmeaFraming.check` → `MALFORMED`; `GltfFacts.parseError`; `GlbContainer.parse` → null |
| Network failure / receiver unreachable | logged through `GnssLog` / `LinkLog`, retried by the owner; status flows show "unknown" | `TcpNmeaSource`, `ReconnectingNmeaAdapter`, `EmlidReachDevice` |
| Resource initialisation failure | typed `LOAD_FAILED` (geoid) or a documented exception at construction | `Geoid18Grid.fromClasspath()` throws if the bundled grid is missing (tests fail, never skip) |
| Cancellation | `CancellationException` is always rethrown | every coroutine loop in geokit-gnss / emlid |
| Internal invariant violation | `check` / `IllegalStateException` (a bug, not a result) | geoid model id mismatch in `ModelHeight` |

Accuracy values: horizontal = 68 % radius, vertical = 1σ; a value ≤ 0, NaN, infinite or an invalid marker (≥ 500 m)
is invalid (`VerticalAccuracyValidity`), and missing is `null` (unverified), never treated as passing a check.

## Thread safety and resource ownership

| Class | Thread-safety | Lifecycle / ownership |
|---|---|---|
| `TcpNmeaSource` | `start` / `stop` synchronised; one connection per start; reader on `Dispatchers.IO`; host callbacks run outside the lock (generation-checked), fusion under it | caller's scope; owns its socket; `stop` or scope cancellation closes it; `stop` bumps a generation and clears replay caches; fixes keep their GGA's arrival and generation |
| `ReconnectingNmeaAdapter` | `start` / `stop` / `reconnectNow` from the caller's thread; loop in the caller's scope | owns the `TcpNmeaSource` it drives; stop is idempotent |
| `NmeaFuser` | `accept` from one reader thread in stream order; internal state locked | none (pure state); `reset` / `flush` from the owner |
| `ReplayAdapter` | `start` / `stop` from one caller (the switchboard serialises them) | caller's scope; owns its playback jobs |
| `NmeaTcpProbe` | one probe per call; safe to run concurrently | owns a short-lived socket, closed on every path and on cancellation |
| `RunningHorizontalCovariance` | not thread-safe; serialize sample and snapshot access | caller owns accumulator; reset clears state |
| `HorizontalCovariance`, `HorizontalConfidenceEllipse` | immutable, thread-safe | none |
| `ObservationSession` | not thread-safe: `start` / `cancel` from one thread, single-threaded scope; `admit` runs synchronously before each averaging step | caller's scope; `cancel` ends collection |
| `OccupationReferenceGate`, `HeightAdmission`, `CorrectionAgeMonitor`, `GroundHeightHysteresis` | single-threaded state machines (callers serialise) | no resources; a `Stop` is terminal for the gate; others reset via `reset` / a new instance |
| `EmlidTiltTracker`, `EmlidTiltAssociator` | thread-safe (ETC on the reader thread, association in coroutines); `runIfCurrent` holds the associator lock (the one resets take) while its short block runs — lock order: associator → caller state, never the reverse | no resources; `reset` / `beginConnection` advance `evidenceRevision` |
| `EmlidReachDevice` | `start(host)` / `stop` from one coroutine | owns its HTTP / socket.io loops and scope; `stop` cancels them and closes the socket |
| Geoid models / `GeoidTileCache` | thread-safe; tiles decoded outside the lock | own decoded tiles (bounded LRU); data loads on first use on the caller's thread |
| Registries (`CrsRegistry`, `FrameTransformationRegistry`), projections, `ModelTransform` | immutable, thread-safe | none |

## Nullable results (review 2026-11-28)

`null` stays where it has one meaning: absent optional data (`Fix` fields, `receiverLabel`), unknown measurement
(`AccuracyEstimate` axes, heights — never 0), or a missing definition looked up by a literal key (`SpcsZones.byEpsg`,
`EmlidReachModel.fromReported`). Structured results already cover CRS lookup (`CrsLookup`), transformations
(`FrameTransformationLookup`), geoid availability (`GeoidResult`), model heights (`ModelHeight`), georeferencing
(sealed results), probes (`NmeaProbeResult`) and grids (`GridResult`). Added: `AccuracyEstimate.reported`. Left as is:
`NmeaRegistry.parse` returns null for both "no parser" and "parser rejected the fields" (the parser registry is
off-limits); the probe documents both as unrecognised NMEA. Model assessment (`GltfFacts` already exposes every portable
measurement) was not extracted further: the readiness evaluator's remaining logic is Filament / app policy.

## GNSS source management (decision 2026-11-28)

`FixSwitchboard` (source switching, generation-checked publishing, staleness) stays in SurReal AR. It is tied to app
types (`SourceSettings` / `ProviderChoice`, `PermissionRetryable`, diagnostics) and its policy (which source when) is
the app's; the reusable per-source mechanism already lives in geokit-gnss (`TcpNmeaSource` + `ReconnectingNmeaAdapter`,
`NmeaFuser`, `ReplayAdapter`). A second, generic source-management abstraction would compete with those without a
standalone consumer that needs it. Revisit if another app needs multi-source switching.

## Testing

- Libraries alone (no Android SDK): `./gradlew -p libs test` — includes `geokit-jvm-smoke`, which runs on
  the libraries' runtime classpath only (catches a missing `runtimeOnly` such as org.json).
- From the root: `./gradlew :libs:geokit-core:test` etc.; app: `./gradlew :app:testDebugUnitTest
  :app:assembleDebug :app:compileDebugAndroidTestKotlin`.
- `geokit-jvm-smoke` `ArchitectureGuardTest` enforces the rules above on the sources (no Android / app / DI imports,
  allowed module directions, no vendor names in geokit-gnss code).
- `consumer-check/` (a separate Gradle build) compiles and runs against the locally *published* artifacts
  (`publishAllPublicationsToLocalTestRepository`), so wrong `api`/`implementation` scopes or a missing runtime
  dependency fail as they would for an outside project; it includes a Java interop test.
- CI (`.github/workflows/ci.yml`) runs the library job (tests, local publish, consumer check) without an Android
  SDK and the app job separately.

## Decisions recorded 2026-11-28 (SDK maturation)

Kept in the app (policy or platform, not reusable mechanism): `GnssStatusInterpreter` (headline and warning
precedence), `GnssSourceCoordinator` / `SourceRoutingDecisions` (persisted source choice), `ReceiverTiltMonitor` and
`FirmwareMemory` (settings flows, Android clock, device-info polling), `GeoAnchorGate`, `ArGnssGate`, `ArViewQuality`,
`AltitudePolicy`, `LevelHysteresis`, `CameraRecoveryPolicy`, readiness thresholds and Filament rules,
`CoordinateStatsCalculator`. Deferred: a reusable GNSS source multiplexer (the switchboard's publish race was only
fixed on this date; it needs more concurrency coverage first). The app readiness `GltfFacts` keeps a Float-bounds
copy of the library facts because geokit-models and geokit-ar stay independent.

## Control-point calibration (design note)

Goal: align ARCore's world frame to a surveyed local ENU frame using surveyed control points observed in AR, with
residuals, independent checkpoints, outlier handling and uncertainty, and the option to recalibrate during a session.
Reviewed 2026-11-28: the current APIs do not obstruct it; the points below are the decisions to make first.

- **Frames.** Each geospatial anchor has its own East-Up-South frame at its own lat/lon; a site calibration needs one
  explicit *site ENU ⇄ ARCore world* convention (site origin, axis order, handedness) next to `ArFrames`'s per-anchor
  flip. Meridian convergence between anchors is negligible over a site but should be stated, not assumed silently.
- **Model.** Default: yaw + 3D translation (ARCore's gravity axis is reliable), i.e. a 4-parameter rigid fit;
  optional full 3D rotation; scale fixed at 1 unless a test shows a scale error (estimating scale from a few points
  mostly absorbs noise). With the 4-parameter model, two points fit exactly with no redundancy, so **at least three
  points** are required to report residuals (the geokit-ar README's "two or more" applies only to an exact fit).
- **Numerics.** Solve in `Double` (a new `.calibration` file; render types stay `Float`); centre both point sets
  before the fit (closed-form yaw from the centred cross-covariance), report the condition of the geometry
  (spread / collinearity of control points) and refuse ill-conditioned sets.
- **Quality.** Per-point residuals, RMS, leave-one-out or k·RMS outlier flags, and residuals on independent
  checkpoints not used in the fit (the only independent verification). Propagate control-point accuracy (68 %
  horizontal radius, 1σ vertical) and AR observation noise into parameter covariance; never present fit residuals
  as positioning accuracy.
- **Ownership.** geokit-core supplies `LocalEnu` and datum/epoch handling for the surveyed points; geokit-ar owns the
  solver and its result types; the app owns point selection, AR capture, session state, persistence and applying
  the transform (pre-multiplied onto the anchor world matrix, so `ModelTransform.compose` and move semantics are
  unchanged — renderer work).

Status 2026-11-29: the solver exists in geokit-ar `.calibration` (translation, heading, full 3-D rigid, residuals,
parameter / prediction covariance for translation and heading, leave-one-out, geometry, Huber reweighting), validated
against NumPy / SciPy references (geokit-ar README). The app does not use it; the frame convention and app work above
remain open. Full 3-D rigid covariance (`RigidCalibrationUncertainty`, design in
`geokit-ar/docs/rigid-calibration-covariance.md`) was added 2026-11-29, library-only.

## Application mathematics ownership (registration and geometry)

New geospatial algorithms belong in the owning library before application integration. Reuse existing
APIs rather than duplicating formulas in controllers, renderers, repositories or UI helpers.

- Core: ellipsoidal distance/bearing, circular headings, ordinary persisted extents and explicitly
  wrapped point-set envelopes (`GeographicBounds`, `WrappedGeographicBounds`). Do not silently migrate
  stored footprints or projected-grid viewport semantics.
- AR: `PrecisionAlignment`, `RegistrationComposition`, `RegistrationAssessment`, `RegistrationQuality`,
  `ResidualComparison`, `ModelSurveyTransform`, `PlacementInspection`. Conditional uncertainties are not
  physical accuracy guarantees; fit and independent check controls must remain separate.
- Models: `MeshSnapping`, spatial indexing and world-space hit/snap tolerances.
- GNSS: `NmeaStreamStatistics` counts caller-selected formatters without naming vendors.

Keep renderer/session ownership, frame provenance, settings, persistence and UI in the app. Add a
library unit test for numerical changes, app integration tests for adapters, and a published-consumer
smoke test for new public APIs. Existing dependency guards remain authoritative; app-side guards
also prevent reintroducing selected extracted implementations. Text guards are intentionally narrow,
not a substitute for reviewing mathematical equivalence.
