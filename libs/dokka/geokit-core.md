# Module geokit-core

Geodesy for surveying on the JVM, independent of Android and of SurReal AR: ellipsoids and ECEF, datum and frame
transformations at a coordinate epoch (ITRF2014 ⇄ NAD83(2011) ⇄ ITRF2020; opt-in NSRS 2022 beta frames), projections
(UTM, SPCS83, SPCS2022 beta), geoid models (GEOID18, EGM96, EGM2008, time-dependent GEOID2022 beta), local ENU,
geodesics, accuracy conventions and the unified conversion API.

**Entry points:** `ConversionPipeline` (`convert(SourcePosition, ConversionRequest)` → `PipelineCoordinate`, whose final
values and `heightDetail` are authoritative), `GeodeticDatum.transformTo`, `Geodesic`, `LocalEnu`, `Geoid18Grid`,
`GlobalGeoidModels`, `CrsRegistry`.

**Conventions:** units in names (`latDeg`, `heightM`); `Double` for geodetic values; `null` = unknown, never 0 (0.0 is a
real height). Heights: ellipsoidal h vs orthometric H = h − N; each `HeightDetail` names the frame of its h.
Horizontal accuracy is a 68 % radius, vertical accuracy 1σ. Beta products need `allowBeta = true` and a registry that
contains beta edges; nothing is substituted when a model or transformation is unavailable.

**Errors:** invalid arguments throw `IllegalArgumentException`; unavailable data is a typed result
(`HeightUnavailableReason`, `ModelHeight`, `GeoidResult.Unavailable`). Models and registries are immutable and
thread-safe after construction; tile-backed geoid models load data on first use (callers choose the thread).
