# geokit-core

`io.github.pennstatecs.geokit:geokit-core` · version `GEOKIT_VERSION` (0.1.0-SNAPSHOT) · package `io.github.pennstatecs.geokit` · Gradle project `:geokit-core` in `libs/geokit-core`. Part of the [geokit](../README.md) libraries.

Android-free geodesy for SurReal AR: ellipsoids and geocentric conversions, reference frames with a
registry of verified transformations (ITRF2014 ⇄ NAD83(2011), ITRF2014 ⇄ ITRF2020), State Plane / UTM / transverse Mercator projections, the GEOID18 grid, local ENU
frames, WGS84 geodesics (distance and bearing), the 68 % horizontal-accuracy convention, compass
heading math, running statistics, stakeout guidance, a lat/lon plausibility check and a coordinate
conversion engine that combines them (datum, grid system, unit and height reference in one call). Plain Kotlin/JVM (no Android, ARCore, Room or Hilt), so it can
be reused by other JVM projects and tested on a desktop.

Package root `io.github.pennstatecs.geokit`:

| Package | Contents |
|---|---|
| `.ellipsoid` | `Ellipsoid` (`WGS84`, `GRS80`: `toEcef`, `fromEcef`, meridian / prime-vertical radii), `GeodeticPosition`, `EcefPosition`, `Geodesic` (`distanceM`, `initialBearingDeg`, `northEastDeltaM` on WGS84, via GeographicLib) |
| `.datum` | `ReferenceFrame` (stable persistable ids, EPSG codes, reference epoch, global / plate-fixed), `CoordinateEpoch`, `FrameTransformationRegistry` (`find(source, target, epoch)` → `Available` chain of verified `FrameEdge`s or `Unavailable(UNKNOWN_FRAME / NOT_DEFINED / NOT_VERIFIED)`), `Itrf2014ToNad83` (14-parameter time-dependent Helmert, `forward` / `inverse` at a decimal-year epoch, `decimalYear(epochMillis)`), `Itrf2014ToItrf2020` |
| `.projection` | `Tm` (Krüger series, forward + inverse), `Lcc2`, `HomA`, `Utm`, `SpcsZone` / `SpcsZones` (all 118 SPCS83 zones on NAD83(2011)), `SpcsZoneLocator` / `SpcsZoneSet` / `SpcsZoneSuggestion` (zone suggestion from county-defined zone extents) |
| `.crs` | `CrsRegistry` (catalogs `GEOGRAPHIC`, `UTM`, `SPCS83`, `SPCS2022`; `byId` / `byEpsg` → `Found` / `Unsupported` / `NotFound`, `search`, `atPosition`), `CrsDefinition` (id, EPSG, name, zone code, frame, `ProjectionMethod` + parameters, unit, `AreaOfUse`, dataset, `operational`), `CrsCatalogCsv` (catalog file format for SPCS2022) |
| `.geoid` | `Geoid18Grid` (`fromClasspath()` loads the GEOID18 grid bundled in this jar; or from a `ByteArray` / `InputStream` of a packed SRGT grid); the geoid-model layer `GeoidModel` / `GeoidResult` / `GeoidModelInfo` / `GeoidModelId` with `Geoid18Model`, `GlobalGeoidModels` (`egm2008()`, `egm96()`, `geoid18()`), `Geoid2022Model` (beta), `TiledGeoidModel`, `GeoidTileSource` / `GeoidTilePack` / `CompositeGeoidTileSource`, `GeoidTileCacheLimits` (see [Geoid models](#geoid-models)) |
| `.capability` | `CoordinateCapabilities.discover` → `CoordinateCapabilityReport` (frame reachability, CRS catalogs, supplied geoid models, optional location); built on `FrameTransformationRegistry.reachability`, `CrsCatalog` counts/status and `GeoidModelCapability` (see [Capability discovery](#capability-discovery-capability)) |
| `.grid` | `ProjectedGrid.generate(GridRequest)` → `GridResult.Grid` (constant-easting / constant-northing lines of one projected CRS as lat/lon polylines) or `GridResult.Unsupported(GridUnsupportedReason)`; `GridSpacing` (nice metric spacings 0.5 m … 5 km and their selection) (see [Survey grid](#survey-grid-grid)) |
| `.local` | `LocalEnu` (east/north/up about an origin, for short-range local work: `toEnu`, and its exact inverse `toGeodetic`) |
| `.accuracy` | `HorizontalAccuracy` (horizontal accuracy is a **68 % radius**; vertical is **1σ**) |
| `.heading` | `HeadingMath` (true heading, display-rotation remap, upright detection), `Compass.point8` |
| `.stats` | `RunningStats` (Welford mean / variance) |
| `.stakeout` | `StakeoutGuidance` (status within tolerance, relative arrow angle, heading source, direction word; takes distance and bearing from `Geodesic`), `StakeoutGuidanceState`, `StakeoutFeedbackGate` (arrival fires once, navigation pulses throttled; clock injected) |
| `.validation` | `LatLonValidation.isValidLatLon` (finite, in range, not the 0,0 "null island" placeholder), and its parts `isValidLatitude`, `isValidLongitude`, `isNullIsland` for per-field messages |
| `.convert` | `ConversionPipeline` (legacy and beta horizontal systems and model heights), `CoordinateConverter` (legacy engine), `HeightDetail`, `GeodeticDatum.transformTo` (the one datum step), `SourcePosition`, `OutputSystem`, `GeodeticDatum`, `LengthUnit`, `GeoidLookup`, `Epsg` |

Conventions: angles in degrees, lengths in metres, `Double` everywhere, units in parameter names
(`latDeg`, `heightM`, `epochYear`), `null` means unknown. No `java.time` types in the public API
(pass epoch milliseconds or decimal years).

## Coordinate conversion (`.convert`)

`CoordinateConverter` expresses a measured position in a chosen coordinate system. It only wires the
pieces above together (`Itrf2014ToNad83`, `Utm`, `SpcsZones`, `Geoid18Grid`); there is no second
copy of any algorithm.

```kotlin
val converter = CoordinateConverter(Geoid18Grid.fromClasspath())   // or CoordinateConverter(GeoidLookup { lat, lon -> … })
val out = converter.convert(
    SourcePosition(latDeg = 41.3477, lonDeg = -76.0226, ellipsoidalHeightM = 390.0, receiverMslHeightM = null,
        datum = GeodeticDatum.WGS84_ITRF2014, epochYear = Itrf2014ToNad83.decimalYear(epochMillis)),
    OutputSystem(TargetSystem.StatePlane(6562), unit = LengthUnit.US_SURVEY_FOOT,
        vertical = VerticalReference.GEOID18_ORTHOMETRIC),
)
out.easting; out.northing; out.height          // in US survey feet (eastingM / northingM / heightM in metres)
out.zoneLabel                                  // "SPCS 3701"
out.verticalDatumName                          // "NAVD88"
```

| Input | Options |
|---|---|
| Source datum (`GeodeticDatum`) | `WGS84_ITRF2014` (EPSG 4979/4326), `NAD83_2011` (6319/6318) or `ITRF2020` (9989/9990), plus the observation epoch as a decimal year |
| Horizontal (`TargetSystem`) | `Geographic`, `UtmAuto` (zone from longitude), `StatePlane(zoneEpsg)` (any of the 118 SPCS83 zones; unknown EPSG throws) |
| Output datum | `WGS84_ITRF2014`, `NAD83_2011` or `ITRF2020` for geographic and UTM; State Plane is always NAD83(2011) (`OutputSystem.effectiveDatum`) |
| Unit (`LengthUnit`) | `METRE`, `US_SURVEY_FOOT` (1200/3937 m), `INTERNATIONAL_FOOT` (0.3048 m) |
| Height (`VerticalReference`) | `ELLIPSOIDAL` (output datum), `GEOID18_ORTHOMETRIC` (NAD83(2011) h − N; NAVD88 / PRVD02 / VIVD09), `RECEIVER_MSL` (passed through) |

Rules:

- The GEOID18 undulation is always looked up at the **NAD83(2011)** position, and the orthometric
  height is NAD83(2011) h − N, whatever the output datum.
- A source already in the needed datum is never shifted again.
- `null` heights stay `null`: an unknown ellipsoidal height gives no ellipsoidal or GEOID18 height
  (`HeightUnavailableReason.NO_ELLIPSOIDAL_HEIGHT`), never 0; lat/lon are then shifted at h = 0 m
  (sub-millimetre effect). `0.0` is a real height. A missing geoid value (outside coverage, or the grid
  not loaded yet) gives `OUTSIDE_GEOID18_COVERAGE`; a missing receiver MSL gives `NO_RECEIVER_MSL`.
- `outsideZone` is true when a State Plane position lies outside the zone's EPSG area of use.
- `verticalDatumName` names the GEOID18 datum even when the height itself is unavailable; it is
  `null` for the other references (the caller chooses its own labels).

SurReal AR keeps its persisted settings enums, loading and fallback policies, and display formatting.
Its adapter maps these settings to the GeoKit conversion components. Its
golden test (`CoordinateConverterGoldenTest`) pins the engine's output bit for bit across CONUS, AK,
PR, VI, HI, zone edges, both hemispheres, every system, datum, unit and height reference.

### Unified pipeline and beta products

`ConversionPipeline` combines the existing legacy engine with global-model heights and NSRS2022
beta coordinates. The original `CoordinateConverter` API remains available. Supply models and
registries explicitly; models can load data on first use and callers must arrange their own threading.

```kotlin
val frames = FrameTransformationRegistry.NSRS2022_BETA
val crs = CrsRegistry(frameRegistry = frames)
val zone = (crs.byId("spcs2022:421001") as CrsLookup.Found).definition
val geoid2022 = Geoid2022TimeDependent(Geoid2022Model.bundled())
val pipeline = ConversionPipeline(
    geoid18 = GeoidLookup.of(Geoid18Grid.fromClasspath()),
    betaFrames = frames,
    globalModel = { id ->
        when (id) {
            GeoidModelId.EGM96 -> GlobalGeoidModels.egm96()
            GeoidModelId.EGM2008 -> GlobalGeoidModels.egm2008()
            else -> null
        }
    },
    geoid2022 = { geoid2022 },   // the one GEOID2022 input (a TimeDependentGeoid); null = not available
)
val result = pipeline.convert(
    SourcePosition(40.7934, -77.86, 350.0, null, GeodeticDatum.WGS84_ITRF2014, 2026.886),
    ConversionRequest(HorizontalOutput.Beta(BetaTarget.StatePlane(zone)),
        HeightOutput.Geoid2022, LengthUnit.METRE, allowBeta = true),
)
result.easting; result.northing; result.height
result.modelHeight // ModelHeight.Value or a typed unavailable result
```

In production, reuse model instances instead of constructing them on each lookup. Select
`HorizontalOutput.Legacy` for geographic, UTM, or SPCS83; select `HeightOutput.Legacy`,
`HeightOutput.Global(GeoidModelId.EGM96)` / `EGM2008`, or `HeightOutput.Geoid2022`.
The result includes the source coordinate epoch, actual frame, zone metadata and transformation
dataset provenance. Heights and grid values are also available in metres (`heightM`, `eastingM`,
`northingM`). SPCS2022 requests for US survey feet use international feet, as required by NGS.
`ModelHeight.Value.info` and `ModelHeight.GeoidUnavailable.info` retain the supplied model's version
and provenance for EGM models and GEOID2022. GEOID2022 has a single input, `geoid2022: () ->
TimeDependentGeoid?`, resolved only when a GEOID2022 height is requested for a position with an
ellipsoidal height. A raw `(lat, lon, epoch) -> GeoidResult` lookup is wrapped explicitly with
`TimeDependentGeoid.of(info, lookup)` so its provenance is stated:

```kotlin
val wrapped = TimeDependentGeoid.of(Geoid2022Model.INFO) { lat, lon, epoch -> myLookup(lat, lon, epoch) }
ConversionPipeline(geoid18, betaFrames = frames, geoid2022 = { wrapped })
```

Every request type in one place:

```kotlin
// Legacy: geographic / UTM / SPCS83 with ellipsoidal, GEOID18 or receiver heights (no opt-in needed).
pipeline.convert(src, ConversionRequest(HorizontalOutput.Legacy(TargetSystem.StatePlane(6562), GeodeticDatum.NAD83_2011),
    HeightOutput.Legacy(VerticalReference.GEOID18_ORTHOMETRIC), LengthUnit.US_SURVEY_FOOT))
// Global model height on any legacy output: H = h(WGS84 (ITRF2014)) - N(EGM).
pipeline.convert(src, ConversionRequest(HorizontalOutput.Legacy(TargetSystem.UtmAuto, GeodeticDatum.WGS84_ITRF2014),
    HeightOutput.Global(GeoidModelId.EGM2008)))
// Beta (explicit opt-in + a registry with beta edges): NATRF2022 geographic at the source epoch.
pipeline.convert(src, ConversionRequest(HorizontalOutput.Beta(BetaTarget.Geographic(ReferenceFrame.NATRF2022)),
    HeightOutput.Legacy(VerticalReference.ELLIPSOIDAL), allowBeta = true))
```

Final values are on the result itself: `latDeg`/`lonDeg`, `eastingM`/`northingM`, `heightM`, `unit`, `zoneLabel`,
`verticalDatumName`, `outsideZone`, `frame`, and `epochYear` (the source's coordinate epoch, carried unchanged).
`heightDetail` gives the ellipsoidal height used, its frame (which can differ from the horizontal frame), the
undulation N and the geoid model — from the same calculation, so position and elevation details always agree.
Intermediate engine results are not exposed.

Results never substitute: `heightM == null` comes with `heightUnavailableReason` (legacy heights) or a typed
`modelHeight` (`MissingEllipsoidalHeight`, `MissingModel`, `GeoidUnavailable`, `FrameUnavailable`). A
legacy request needs no opt-in; a beta horizontal system or GEOID2022 without `allowBeta = true` throws
`IllegalArgumentException`, and a beta horizontal system without a verified path in `betaFrames` throws
`IllegalStateException`.

The datum step itself is public as `GeodeticDatum.transformTo(target, position, epoch, frames)`: the same
call `CoordinateConverter` makes, returning the same instance when the position is already in the
target's coordinates. Use it for single positions (e.g. stored NAD83(2011) points shown on a WGS84 map)
instead of calling `Itrf2014ToNad83` directly:

```kotlin
val wgs = GeodeticDatum.NAD83_2011.transformTo(GeodeticDatum.WGS84_ITRF2014,
    GeodeticPosition(lat, lon, h), CoordinateEpoch.fromEpochMillis(captureMillis))
```

Split with SurReal AR: GeoKit owns every number (datum steps, projections, geoid subtraction, unit
division, the SPCS2022 international-foot rule); the app owns settings mapping, model loading and
main-thread policy, labels and wording, the zone-loading fallback, and one display rule (a height that is
not the SPCS2022 frame's ellipsoidal height is shown through the chosen unit when SPCS2022 replaces it).

Beta outputs require both `allowBeta = true` and a registry with the relevant verified beta edges;
the default registry never opts in. GEOID2022 uses ITRF2020 and the coordinate epoch; the supplied
time-dependent lookup must not substitute a static model. `Geoid2022TimeDependent` implements the
NGS day-based model. A missing model, height, data, or frame is not replaced with another model.
Application-specific explanations, background loading and fallback choices stay with the caller.

## State Plane zone suggestion (`SpcsZoneLocator`)

SPCS83 zones are defined in state law mostly by county lines. `SpcsZoneLocator.SPCS83.locate(lat, lon)`
returns a `SpcsZoneSuggestion` (`suggested`, `candidates`, `basis`):

- `COUNTY_BOUNDARY`: the point lies in the zone's extent, built from the counties EPSG lists for the zone
  (Census 1:500,000 cartographic county lines, dissolved per zone and simplified to ~50 m; resource
  `spcs/spcs83_zones.bin`, 356 kB, generated by `tools/coords/gen_spcs_boundaries.py`). 108 of the 118
  zones; the District of Columbia is included in Maryland (NGS convention).
- `AREA_OF_USE_BOX`: no extent contains the point (Alaska zones 1–10, which are defined by meridians and
  parallels; offshore; just outside the modelled coastline; the US Virgin Islands, which are not in the
  Census county file), so the EPSG area-of-use boxes decide — they overlap, so this is a guess.
- `NONE`: no zone covers the point.

Several matches are all returned (`candidates`, smallest box first), e.g. Kentucky North/South and Kentucky
Single Zone, which are both legal. Within `BOUNDARY_MARGIN_M` (250 m) of a zone line the neighbouring
zone is added to `candidates` and `nearBoundary` is set. It is always a suggestion; the user picks the zone.
WGS84 input is fine (the datum difference is far below the line accuracy). `SpcsZone.suggestFor`
returns `locate(...).suggested`.

`SpcsZoneLocator.check(zone, lat, lon)` answers "is this position in the chosen zone?" with `INSIDE`,
`OUTSIDE` (outside the zone's area-of-use box, or clearly inside another zone's extent) or `UNCERTAIN`
(near a zone line, offshore, or Alaska where only the box is known — never a claim). The converter's
`outsideZone` flag and the Settings warnings use it, so they agree with the suggestion. A missing or
unreadable resource falls back to boxes; nothing throws.

Details of the county mapping (independent cities, Broomfield CO, Washington's Grant County split, spelling
aliases) are in the generator's docstring; its county → zone table is `tools/coords/spcs83_county_zones.csv`.
SPCS2022 uses its CRS catalog and area-of-use boxes, rather than the SPCS83 county boundaries; see the
CRS registry below.

## CRS registry (`.crs`)

`CrsRegistry.DEFAULT` lists the coordinate reference systems GeoKit can express positions in, as
structured definitions rather than enum entries. It wraps the existing projections — no number changes:

| Catalog | Ids | Content |
|---|---|---|
| `GEOGRAPHIC` | `geographic:<frame id>` | One per `ReferenceFrame`; operational only where `FrameTransformationRegistry` has a verified path from WGS84 (ITRF2014) (ITRF2014, ITRF2020, WGS84 (ITRF2014), NAD83(2011)). NATRF2022 and the WGS 84 realisations are listed non-operational. |
| `UTM` | `EPSG:32601`…`32660`, `EPSG:32701`…`32760` | WGS 84 / UTM, frame WGS84 (ITRF2014), the cached `Tm` objects `Utm` itself uses |
| `SPCS83` | `EPSG:<zone code>`, e.g. `EPSG:6562` | The 118 `SpcsZone`s (same objects, same EPSG codes = the values the app persists), frame NAD83(2011) |
| `SPCS2022` | `EPSG:<code>` or `spcs2022:<zone code>` | NGS beta zones from `crs/spcs2022_catalog.csv`; operational only with the opt-in beta frame registry |

```kotlin
val reg = CrsRegistry.DEFAULT
when (val l = reg.byEpsg(6562)) {                  // or byId("EPSG:6562"), byId("6562")
    is CrsLookup.Found -> l.definition.forward(lat, lon)   // identical to SpcsZones.byEpsg(6562)!!.projection.forward
    is CrsLookup.Unsupported -> show(l.explanation)        // SPCS2022 ids, non-operational entries
    is CrsLookup.NotFound -> …
}
reg.search("penn north")                           // zone picker: every term must match name / zone code / EPSG / id
reg.search("3701", CrsCatalogId.SPCS83)            // exact id / EPSG / zone-code matches rank first
reg.atPosition(lat, lon, CrsCatalogId.SPCS83)      // SpcsZoneLocator candidates, suggested first
reg.atPosition(lat, lon, CrsCatalogId.UTM)         // the zone of the longitude, hemisphere from the latitude
```

Each `CrsDefinition` carries the projection method (`ProjectionMethod`: EPSG 9807 / 9802 / 9812) and its
named parameters (`lat_0`, `lon_0`, `k_0`, `x_0`, `y_0`, …), unit, EPSG area of use, the dataset
(`EPSG v12.029 via PROJ 9.8.1 (pyproj 3.8.0)`) and `operational`. Only operational definitions are
returned as `Found`, by `search` (unless `includeNonOperational`) and by `atPosition`; a non-operational
definition has no `projection`. Geographic CRSs are looked up by frame (`geographic(frame)`), because
WGS 84 and WGS84 (ITRF2014) share EPSG 4326. The registry is lazy and thread-safe. Tests
(`CrsRegistryTest`) run `spcs83_vectors.csv` and `utm_vectors.csv` through the registry and require
bit-identical results to the direct `SpcsZone` / `Utm` paths.

**SPCS2022.** The default registry does not enable the beta frame transformations, so its SPCS2022
entries are not operational. A `CrsRegistry` constructed with `FrameTransformationRegistry.NSRS2022_BETA`
exposes the 953 verified beta zones. They are preliminary, not authoritative. The catalog file format
(`CrsCatalogCsv` KDoc) is:

```
zone_code,epsg,name,frame,method,parameters,unit,west,south,east,north,dataset,verified_by
3701,,Pennsylvania North,natrf2022,lcc2sp,lat_0=…;lon_0=…;lat_1=…;lat_2=…;x_0=…;y_0=…,metre,-80.53,40.6,-74.7,42.53,NGS SPCS2022 v1,coords/spcs2022_vectors.csv
```

A row is operational only if `verified_by` names checked-in reference vectors **and** method, parameters,
frame ellipsoid and unit are valid; otherwise it loads non-operational with a `statusNote`. Rows that cannot
be represented (column count, unknown frame, malformed numbers, duplicate id, an id already used by UTM /
SPCS83) are skipped and listed in `CrsCatalog.problems`; loading never throws. How to add the real catalog:
`docs/geodesy/reference-frames-roadmap.md` §3.4.

## Survey grid (`.grid`)

`ProjectedGrid.generate` computes map grid lines — constant easting and constant northing on exact multiples
of a spacing — for a geographic viewport, all in **one** projected CRS:

```kotlin
val r = ProjectedGrid.generate(GridRequest(
    GeoViewport(southDeg = 40.79, westDeg = -77.87, northDeg = 40.80, eastDeg = -77.85),
    spacingM = 100.0,
    crs = GridCrs.ViewportCentreUtm,      // default; or GridCrs.UtmZone(18, 'N'), GridCrs.Projected(definition)
    maxLinesPerAxis = 80, coarsenToFit = true,
))
when (r) {
    is GridResult.Grid -> r.eastingLines.forEach { line -> draw(line.vertices) }   // + r.northingLines; r.crs, r.spacingM
    is GridResult.Unsupported -> log(r.reason, r.detail)
}
```

- One CRS for every line and vertex. `ViewportCentreUtm` fixes the zone *and* hemisphere of the viewport
  centre, so a viewport across a zone boundary or the equator stays in one grid (negative northings south of
  the equator in a northern zone). `Utm.forward(lat, lon, zone)` is not enough for that: it still picks the
  hemisphere from each latitude.
- Projected bounds come from sampling all four viewport edges (`edgeSamplesPerSide`, default 17), because
  the edges of a lat/lon box are curves in the projection. Between samples the bounds can fall short by
  the curve's sagitta (sub-millimetre at survey extents, ~2 m for a 2°-wide viewport).
- Each line has `segmentsPerLine + 1` vertices (default 8 segments): projected straight lines are curved in
  lat/lon; a renderer drawing straight segments is off by each segment's chord error.
- Spacing is in grid metres (scale factor included, as for any projected coordinate).
- Unsupported cases return `GridUnsupportedReason`, never a wrong or truncated grid: `INVALID_COORDINATES`,
  `DEGENERATE_BOUNDS`, `ANTIMERIDIAN_CROSSING` (west > east; split the viewport), `INVALID_SPACING`,
  `UNSUPPORTED_CRS` (geographic, non-operational, or Hotine variant A without an inverse),
  `OUTSIDE_PROJECTION_DOMAIN` (more than `domainMarginDeg`, default 1°, outside the CRS area of use, or the
  forward → inverse check fails), `EXTENT_TOO_LARGE` (default 200 km), `TOO_MANY_LINES` (more than
  `maxLinesPerAxis`; with `coarsenToFit` the next coarser `GridSpacing` value that fits is used and
  reported as `spacingM`).
- Invalid configuration (`maxLinesPerAxis < 1`, `segmentsPerLine` outside 1..256, …) throws
  `IllegalArgumentException`.

`GridSpacing` holds the nice-number sequence (0.5, 1, 2, 5 … 5000 m), `nearest(desiredM)` (closest in
ratio, clamped), `step(spacingM, steps)` and `nextCoarser`. SurReal AR keeps its grid modes (Auto = nearest
to 110 dp, Fine = one step finer, Coarse = two steps coarser), labels, colours and drawing. Tests:
`grid/ProjectedGridTest` (zone boundary, equator, southern hemisphere, antimeridian, limits, edge sampling,
PROJ UTM vectors from `utm_vectors.csv` through the grid CRS) and `grid/GridSpacingTest`.

## Capability discovery (`.capability`)

What a configuration can do, read only from the registries' and models' own metadata — no second registry,
no duplicated version strings or zone counts:

```kotlin
val crs = CrsRegistry(frameRegistry = FrameTransformationRegistry.NSRS2022_BETA)   // or CrsRegistry.DEFAULT
val report = CoordinateCapabilities.discover(
    crs,                                            // frames default to crs.frameRegistry
    geoidModels = listOf(GlobalGeoidModels.geoid18(), egm2008),   // models the caller actually supplies
    knownGeoids = listOf(Geoid2022Model.INFO),      // known by metadata only: never reported as installed
    latDeg = 40.79, lonDeg = -77.86,                // optional location
)
report.frames            // FrameReachability per frame: isReachable, status, requiresBetaOptIn, steps, datasetVersions, explanation
report.crsCatalogs       // CrsCatalogCapability: catalog.definedCount / operationalCount / productStatus / operationalFrames, atLocation
report.geoidModels       // GeoidModelCapability: info (dataVersion, coverage, provenance), dataSupplied, availability, coversLocation, usable
report.hasBetaProducts
```

The same answers are available from the existing types directly:
`FrameTransformationRegistry.reachability(source, targets, epoch)` / `reachabilityByIds(...)` (one `find` per
target), `CrsCatalog.definedCount`, `operationalCount`, `productStatus` (weakest status of the operational
definitions, `UNAVAILABLE` when none), `requiresBetaOptIn`, `operationalFrames`, and
`GeoidModelCapability.of(model, lat, lon)` / `known(info)`.

The distinctions it keeps:

| Question | Where |
|---|---|
| Known | listed at all (`catalog.entries`, every `ReferenceFrame`, `knownGeoids`) |
| Verified implementation | status ≠ `UNAVAILABLE` (`FrameReachability.status`, `CrsCatalog.productStatus`, `GeoidModelCapability.isVerified`) |
| Data supplied | `GeoidModelCapability.dataSupplied` (true only for a model instance the caller passed) and its `availability` (`NOT_LOADED` / `AVAILABLE` / `PARTIAL` / `FAILED`; reading it never loads) |
| Available at a location | `CrsCatalogCapability.atLocation` (`CrsRegistry.atPosition`, beta included), `GeoidModelCapability.coversLocation` (area of definition; a covered point can still lack a tile) |
| Requires beta opt-in | `requiresBetaOptIn` on each (status `VERIFIED_BETA`) |

Beta opt-in is unchanged: the default registries report the NSRS 2022 frames and SPCS2022 as unavailable with
the registries' own explanations; only a registry built on `NSRS2022_BETA` makes them reachable (beta).
SurReal AR maps the report to its Settings wording (`Nsrs2022Capabilities`: UI states, labels, selectability,
instructions); tests: `capability/CoordinateCapabilitiesTest`.

## Statistics and uncertainty: numerical domain

`accuracy` (covariances, ellipses, ellipsoids, propagation) and `stats` (running / weighted statistics, least squares) are
checked against NumPy / SciPy reference vectors (`tools/stats/gen_stats_vectors.py`, see the table below). What they
support, and where they stop:

- **Units and meaning.** Variances in m², horizontal `radialRmsM` is DRMS (not a confidence radius); ellipses use χ²(2),
  ellipsoids χ²(3). These describe the supplied error model. Sample spread (`Running*`, `WeightedCartesianStatistics`)
  is repeatability, not absolute accuracy, and GNSS epochs are not independent: a sample covariance is not the
  uncertainty of an occupation mean.
- **PSD validation.** Covariances must be finite and positive semidefinite; a relative roundoff tolerance of 1e-12 is
  allowed on |c| ≤ √a·√b and on the correlation determinant, so singular matrices from rotation or propagation are
  accepted. A joint (A, B) matrix passed to `SurveyUncertainty.difference` is checked as a whole (pivoted elimination on
  the correlation matrix): blocks and pairwise correlations that are each valid do not make an indefinite joint matrix
  acceptable.
- **Magnitudes.** Variances from ~1e-300 to ~1e300 m² are handled by scaling by the largest variance. Eigenvalues and
  minor axes are accurate to ~1e-15 of the **largest** eigenvalue, so an axis whose variance is below ~1e-13 of the
  largest (an eigenvalue spread beyond 1e13) has little relative accuracy; that is inherent to double precision
  (NumPy's `eigh` behaves the same). The ellipsoid's Jacobi iteration stops at off-diagonals ≤ 1e-15 of the largest
  variance (at most 64 rotations; a 3×3 matrix converges in far fewer).
- **Singular and repeated cases.** Rank-deficient covariances keep the full-rank χ² scaling (conservative). Directions in a
  repeated eigenspace are not unique; a circular or zero horizontal ellipse has no bearing (null).
- **Probabilities.** Ellipses: 0 < p < 1 (closed form −2 ln(1 − p)). Ellipsoids: 1e-6 ≤ p ≤ 1 − 1e-12 (bisection of the
  χ²(3) survival function, 1e-10 relative).
- **Online statistics.** Samples are accumulated relative to the first sample, so projected / ECEF offsets do not cost
  precision. Weights are positive relative (reliability) weights; results do not depend on a common weight scale. A
  weight ratio beyond the double range (e.g. 1e-300 then 1e300) is rejected. The reliability correction uses
  2·Σᵢ<ⱼ wᵢwⱼ / Σw, exact where `numpy.cov(aweights, ddof=1)`'s Σw − Σw²/Σw cancels (≈5 digits lost at 1e12 : 1).
  Invalid input is rejected without changing the accumulator.
- **Least squares.** Column-scaled Householder QR on √W·A (no normal equations). Columns whose remaining norm after
  scaling is ≤ 1e-12 are rejected as rank deficient or nearly dependent, so accepted systems have an equilibrated
  condition number up to ~1e12, and the relative parameter error grows like κ·1e-16. Residuals are observed − fitted.
  `knownVarianceCovariance` treats weights as absolute inverse variances; `estimatedParameterCovariance` scales by
  σ̂₀² = Σwᵢrᵢ² / (m − n) and is null without redundancy. Covariances are computed on request: an unrepresentable
  covariance (e.g. design columns ~1e-160) throws `IllegalStateException` from the accessor and never fails the fit.
- **Propagation (`SurveyUncertainty`).** Input covariances are local ENU at the input position; outputs are ENU at the
  transformed point (`datum`), grid E/N + ellipsoidal h (`projected`, including scale and convergence) or E/N +
  orthometric H in the model's vertical datum (`orthometric`). No datum is converted implicitly. Derivatives are central
  differences over ±`stepM` (default 0.5 m), accurate to ~1e-8 at that step (roundoff ~2–4e-9 m / step); a step across a
  discontinuity (zone, hemisphere, antimeridian handled as a jump, tile or model boundary) is rejected, never
  differentiated. Use a fixed projection (`Utm.projection(zone, hemisphere)`, an `SpcsZone`). Transformation and geoid
  model uncertainty are required inputs (`modelCovarianceEnu`, `modelSigmaM`), never assumed zero; agreement of a geoid
  interpolation with reference values is not the model's uncertainty. Missing geoid data, a perturbation outside the
  model or a change of model / vertical datum returns null.
- **Pole and stakeout.** `PoleUncertainty` is a first-order straight-pole model with caller-supplied 1σ length, tilt and
  azimuth errors (degrees in, converted once); no receiver tilt accuracy is assumed, and at zero tilt the azimuth term
  vanishes (use `verticalPole` for two-axis upright errors). `StakeoutErrorPropagation.local` is planar ENU: coincident
  points give null bearing and sigmas, non-finite sigmas are null, and `linearizationReliable` compares distance with the
  largest 1σ axis.

## Verified accuracy

Reference: PROJ 9.8.1 (pyproj 3.8.0), NGS NCAT and the NGS geoid service. The tests that check each
row live in `libs/geokit-core/src/test` unless noted.

| What | Result | How it is checked |
|---|---|---|
| SPCS83, all 118 zones (LCC 2SP, TM, HOM A) | worst 1.5 × 10⁻⁷ m (< 1 µm) | `SpcsZonesTest`: 9 points per zone vs PROJ (`spcs83_vectors.csv`) |
| UTM forward / inverse / round trip | 1.8 × 10⁻⁷ / 5.0 × 10⁻⁸ / 1.6 × 10⁻⁷ m (< 1 mm required) | `UtmProjTest`: 1 134 PROJ vectors, 9 zones, both hemispheres, zone edges (`tools/utm/gen_utm_vectors.py`) |
| ITRF2014 → NAD83(2011) Helmert | worst 1.9 × 10⁻⁹ m vs PROJ at 5 US sites (PA, CA, WA, FL, AK), epochs 2020–2030 | `convert/ReferencePointsTest` (PROJ point + round trip) |
| ITRF2014 ⇄ ITRF2020 Helmert; ITRF2020 → NAD83(2011) chain | worst 8.7 × 10⁻⁸ m horizontal / 4.9 × 10⁻⁷ m vertical vs PROJ (EPSG:7912 ⇄ 9989, 19 points incl. AK/HI/PR, poles, antimeridian × epochs 2010–2026.9); the chain via ITRF2014 within 1.0 × 10⁻⁷ m of PROJ's direct EPSG "ITRF2020 to NAD83(2011) (1)" | `datum/FrameTransformationRegistryTest` (`itrf2020_vectors.csv`, `tools/coords/gen_itrf2020_vectors.py`) |
| Registry routing in the converter | legacy WGS84 (ITRF2014) / NAD83(2011) results bit-identical to the pre-registry converter (> 50 000 combinations) | `convert/LegacyConverterIdentityTest` |
| GEOID18 | worst 0.46 mm on the 600 grid vectors (`geoid18_vectors.csv`, 1 mm tolerance); within 1.3 mm of the 4 NGS geoid-service points; 11 NGS points across CONUS, PR and VI within 5 mm | `Geoid18GridTest` |
| GEOID2022 (beta_v0a) | worst 0.46 mm vs NGS's published test values (63 distinct points in the bundled packs; 0.85 mm tolerance = 0.79 mm mm-storage bound + NGS's 0.05 mm rounding); DGEOID2022 rates within 0.0054 mm/yr; 256 points vs an independent Python interpolation of the raw NGS grids: identical over mm nodes (< 1 µm), worst 0.50 mm vs the raw float grid | `geoid/Geoid2022ModelTest` (`geoid2022_vectors.csv`, `NAPGD2022TestCases.beta_v0a.csv`) |
| EGM2008 2.5′ / EGM96 15′ | worst 0.50 mm (EGM2008, 267 points with a tile) and 0.49 mm (EGM96, 309 points) vs PROJ `vgridshift` on the PROJ-data grids — the 0.5 mm integer-mm storage rounding; 1 mm tolerance. Points include tile corners/edges/nodes, the antimeridian, ±90°, AK, Aleutians, HI, PR/VI, Guam | `geoid/GlobalGeoidModelTest` (`global_geoid_vectors.csv`, `tools/geoid/geoid_reference_vectors.py`) |
| ECEF (GRS80 / WGS84) | NCAT XYZ to 1 mm (NCAT's rounding); merged code within 7.2 × 10⁻⁷ m of the previous implementations | `convert/ReferencePointsTest`, `LegacyEllipsoidComparisonTest` |
| Conversion engine | SPCS (all PROJ vectors) and UTM vectors to 1 µm through the engine; PROJ datum shift to 2 × 10⁻⁹ °; NCAT PA North / UTM 18N to 1–2 mm; NGS GEOID18 heights to 1 cm | `convert/CoordinateConverterTest` |
| Geodesic distance / bearing | GeographicLib (Karney): nanometre-level; stakeout ENU agreement 0.5 mm at 5 km | `GeodesicTest` |
| 2-D covariance / confidence ellipses | semi-major 1e-12 relative, bearing 1e-9° vs numpy `eigh`; χ²(2) scale 1e-13 vs SciPy (p = 1e-9 … 1 − 1e-12); circular, rank-one, zero, near-singular, 1e±200 variances | `accuracy/HorizontalCovarianceReferenceTest` (`stats/horizontal_covariance.txt`) |
| 3-D covariance propagation | ECEF ⇄ ENU, J C Jᵀ, marginals, round trips 1e-13–1e-12 (relative to the largest variance) vs numpy with a geometrically built ENU basis; correlated A − B; invalid joint matrices rejected | `accuracy/CartesianCovarianceReferenceTest` (`stats/cartesian_covariance.txt`) |
| 3-D confidence ellipsoids | χ²(3) quantile 1e-10 vs SciPy (p = 1e-6 … 1 − 1e-12); eigenvalues within 1e-13·λmax of numpy; orthonormality, residuals and reconstruction 1e-13; repeated eigenspaces compared as projectors | `accuracy/ConfidenceEllipsoidReferenceTest` (`stats/confidence_ellipsoid.txt`) |
| Running / weighted statistics | online vs batch 1e-12 relative at ECEF offsets (~5e6 m, 1 cm spread); weighted values vs exact rational arithmetic 1e-12; weight scale invariance over 1e±150 | `stats/RunningStatisticsReferenceTest` (`stats/running_statistics.txt`) |
| Covariance propagation | projection Jacobians vs PROJ (UTM N/S, zone edges, 83.5° N / 79.5° S, both sides of 180°; SPCS LCC, TM, HOM incl. Alaska 10 across 180°) within 3e-9/step; grid scale 1e-8 and convergence 1e-6° vs `Proj.get_factors`; ITRF2014 → NAD83(2011) / ITRF2020 ENU Jacobians at epochs 2010 / 2026.5 / 2035 within 1e-8 at 0.5 m; hemisphere / zone / antimeridian jumps rejected; geoid propagation vs an analytic gradient | `accuracy/SurveyUncertaintyReferenceTest` (`stats/projection_jacobians.txt`, `stats/datum_jacobians.txt`) |
| Pole and stakeout uncertainty | covariances vs numerical derivatives of the pole geometry and of distance / bearing (all octants, correlated errors, 0–90° tilt, 0–10 km poles) within 1e-7 | `accuracy/FieldUncertaintyReferenceTest` |
| Weighted least squares | parameters, residuals, RMS and both covariances vs numpy `lstsq` / SciPy QR within 1e-14·κ + 1e-13 (κ up to 1.9e7 tested); rank deficiency rejected | `stats/WeightedLeastSquaresReferenceTest` (`stats/weighted_least_squares.txt`) |

## Using it from another Gradle project

Now: include the geokit build (`libs/` of a checkout or submodule of this repository) as a composite
build. It needs no Android SDK. See [Using geokit from another Gradle project](../README.md#using-geokit-from-another-gradle-project).

```kotlin
// settings.gradle.kts of the other project
includeBuild("GPS-App/libs")
// build.gradle.kts
dependencies { implementation("io.github.pennstatecs.geokit:geokit-core") }
```

Later: publish through JitPack or GitHub Packages (not set up yet).

## Build and test

```
cd libs
..\gradlew.bat :geokit-core:build     # compiles and runs the module's tests, without Android
```

From the repository root: `.\gradlew.bat :libs:geokit-core:test`.

## GEOID18 grid

The packed GEOID18 grid (CONUS + Puerto Rico / Virgin Islands, about 5.2 MB) ships inside this
library as the classpath resource `geoid/geoid18.srgt` (`src/main/resources/geoid/geoid18.srgt`,
`Geoid18Grid.RESOURCE_PATH`). Load it once, off the main thread:

```kotlin
val geoid = Geoid18Grid.fromClasspath()          // throws IllegalStateException if the resource is missing
val n = geoid.undulation(41.3477, -76.0226)      // metres, null outside GEOID18 coverage
```

On Android the resource is packaged into the APK from the library jar (SurReal AR loads it this way
in `CoordinateSystemService`); don't exclude `geoid/**` in packaging options. `Geoid18GridTest`
loads it from the classpath and fails, rather than skipping, if it is missing.

Data generators (SPCS table, GEOID18 packing, test vectors) are in `tools/` with their own
README; they need Python 3 with pyproj.

## Geoid models

`GeoidModel` is the common interface: `undulation(lat, lon)` returns `GeoidResult.Value` (N in metres, the
model that produced it, the vertical datum name) or `GeoidResult.Unavailable` with a reason
(`INVALID_POSITION`, `OUTSIDE_COVERAGE`, `TILE_NOT_AVAILABLE`, `LOAD_FAILED`, `DATA_LOADING`). H = h − N. A model never
substitutes another one: falling back from EGM2008 to EGM96 is the caller's explicit choice, and the height is
then labelled with the model that produced it.

| Model | `GeoidModelId.token` / label | Horizontal frame | Vertical datum | Data |
|---|---|---|---|---|
| `Geoid18Model` (`GlobalGeoidModels.geoid18()`) | `GEOID18` | NAD83(2011) | NAVD88 / PRVD02 / VIVD09 (by location) | the existing `geoid18.srgt`; numbers identical to `Geoid18Grid` |
| `GlobalGeoidModels.egm2008()` | `EGM2008` | WGS84 | EGM2008 (EPSG:3855) | 2.5′, 1° tiles; bundled US packs (CONUS, Alaska incl. Aleutians across 180°, Hawaii main islands, PR/USVI, Guam/CNMI), ≈ 1.7 MB; other tiles `TILE_NOT_AVAILABLE` unless supplied via `extraSources` |
| `GlobalGeoidModels.egm96()` | `EGM96` (`isFallback = true`) | WGS84 | EGM96 (EPSG:5773) | 15′, whole globe in 5° tiles, ≈ 1.7 MB |
| `Geoid2022Model.bundled()` — **beta** (`ProductStatus.VERIFIED_BETA`) | `GEOID2022` / "GEOID2022 (beta)" | ITRF2020 (`horizontalFrameId = "itrf2020"`) | NAPGD2022 | NGS `beta_v0a`, 1′, bicubic as NGS specifies; static SGEOID2022 at 2020.0 (`undulation`) plus DGEOID2022 (`undulationAt(lat, lon, y, m, d)`, `velocity`); bundled SRGP v2 packs for CONUS, Alaska, Hawaii, PR/USVI, Guam/CNMI, American Samoa, ≈ 5.8 MB |

GEOID2022 expects ITRF2020 positions and ellipsoidal heights; the model never transforms coordinates, so
transform NAD83 / NATRF2022 positions to ITRF2020 first. It is a pre-release NGS product: label it beta with
its `dataVersion`, never make it a default. Sources and validation: `docs/geodesy/nsrs2022-sources-geoid2022.md`.

```kotlin
val egm2008 = GlobalGeoidModels.egm2008()                  // one per process; first lookup loads (off the UI thread)
when (val r = egm2008.undulation(40.79, -77.86)) {
    is GeoidResult.Value -> r.orthometricHeightM(h)          // label "H (${egm2008.info.label})"
    is GeoidResult.Unavailable -> r.reason                    // e.g. TILE_NOT_AVAILABLE
}
```

Tiles are decoded lazily into a bounded, thread-safe LRU (`GeoidTileCacheLimits`, default 128 tiles / 1 MiB).
Installed tiles: write SRGP packs (same generator) to app storage with a `sha256sum`-style manifest and pass
`GeoidTilePack.fromManifest(dir, manifest)` as `extraSources`; packs are SHA-256 verified before use and tile
data is validated as untrusted. No network code lives here. Bundled resources are pinned by SHA-256
(`GlobalGeoidModels.EGM2008_BUNDLED_PACKS`, `EGM96_SHA256`). Sources, format and generators:
`tools/geoid/README.md`.

## Dependencies and licence

- GeographicLib-Java 2.0 (MIT), for geodesics.
- GPL-3.0, like the rest of the repository (see the repository `LICENSE`).


### Horizontal covariance and confidence ellipses

`HorizontalCovariance(eastVarianceM2, northVarianceM2, eastNorthCovarianceM2)`
represents a symmetric covariance in a fixed local east/north frame, in square metres.
`confidenceEllipse(0.95)` returns Gaussian confidence semi-axes in metres and the
major-axis bearing clockwise from north (modulo 180°, null for a circle).
`radialRmsM()` is DRMS, not a confidence radius.

```kotlin
val covariance = HorizontalCovariance(0.0004, 0.0009, 0.00012)
val ellipse = covariance.confidenceEllipse(0.95)
val samples = RunningHorizontalCovariance()
samples.push(0.01, 0.03)
samples.push(0.02, 0.01)
val spread = samples.sampleCovariance()
```

The running accumulator requires offsets in a common frame; sample covariance is
unavailable before two samples. It describes repeatability, not absolute positioning
accuracy or the uncertainty of an average of correlated GNSS epochs. The ellipse
assumes a bivariate Gaussian model. No existing capture weighting, horizontal r68
convention, datum transformation or AR placement is changed.


### Cartesian covariance and weighted linear fitting

`CartesianCovariance(xx, yy, zz, xy, xz, yz)` stores square-metre Cartesian covariance. `ecefToEnu(latDeg, lonDeg)` and `enuToEcef` rotate it at a known origin. `transform` accepts a row-major Jacobian. No datum/model uncertainty is inferred. `WeightedLeastSquares.solve(design, observations, weights)` uses scaled Householder QR for full-rank linear models with positive relative weights; rank-deficient systems are rejected. Residuals are observed minus fitted; RMS is descriptive, not parameter uncertainty.


### Advanced statistics

`RunningCartesianCovariance` estimates sample spread online in a fixed metre frame. `CartesianCovariance.confidenceEllipsoid(p)` returns Gaussian principal semi-axes and corresponding row-major direction vectors (probability 1e-6 through 1-1e-12). `LeastSquaresFit.knownVarianceCovariance()` uses absolute inverse-variance weights; `estimatedParameterCovariance()` uses residual-scaled relative weights and returns null without redundancy. Neither models systematic errors or correlated observations.


### Traditional surveying

`survey.TraverseSurvey` computes plane traverse linear and angular closure, equal-weight interior-angle correction, and Bowditch (length-proportional) or transit (absolute component-proportional) adjustment for loop or link traverses. Supply horizontal distances and grid bearings in a common metre frame; no automatic slope, convergence or scale reduction. `DifferentialLeveling` computes backsight-minus-foresight rise, benchmark closure, distance- or section-proportional correction and caller-defined mm/sqrt(km) tolerance checks. These are traditional closure methods, not rigorous network adjustments or field accuracy certification.


### Point data exchange

`exchange.SurveyPointCsv` reads and writes the fixed `id,x,y,z,description` schema (UTF-8 text, quoted CSV, optional z). `PointWkt` reads/writes explicit 2D and Z POINT geometry. `GeoJsonPoints.encodeWgs84` exports RFC 7946 point features; caller must supply WGS84 longitude/latitude and optional ellipsoidal height. CSV and WKT carry no CRS metadata: retain CRS, units, epoch and vertical reference separately. No format guessing, datum conversion, generic geometry parser, or vendor CSV compatibility is implied. CSV is raw interchange text, not spreadsheet-safe sanitization; treat untrusted text as text when importing into spreadsheets.


`SurveyGeometry` adds planar forward/inverse grid calculations, clockwise/counterclockwise interior-angle bearing reconstruction, simple polygon signed area and perimeter, and slope reduction from elevation angle, zenith angle or signed rise. Use the existing `Geodesic` API for ellipsoidal distance and azimuth. Polygon topology is a caller precondition; no grid-to-ground or atmospheric correction is applied.
