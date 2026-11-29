# geokit-models

`io.github.pennstatecs.geokit:geokit-models` · version `GEOKIT_VERSION` (0.1.0-SNAPSHOT) · package `io.github.pennstatecs.geokit.models` · Gradle project `:geokit-models` in `libs/geokit-models`. Part of the [geokit](../README.md) libraries.

glTF 2.0 / GLB processing for SurReal AR's model import, without rendering: the GLB container, facts
about a model file (bounds, triangles, textures, extensions, missing resources), the external files a
`.gltf` references, and models with WGS84 coordinates baked into their vertices (detect, reproject).
Plain Kotlin/JVM: no Android, Filament, Hilt or app types. Depends on [`:geokit-core`](../geokit-core/README.md)
(`LocalEnu`, `Ellipsoid`) only.

## Contents

| Package | Type | What it does |
|---|---|---|
| `.glb` | `GlbContainer` | The one GLB parser: header + chunks in memory, fully validated (`parse`, or `check` for the `Problem`), rebuild with a new JSON chunk (`rewriteJson`), and a streaming header read (`readHead`) for callers that only need the first chunk. Constants for the magic, version and chunk types. |
| `.gltf` | `GltfFactsReader`, `GltfFacts`, `GltfBounds` | Facts from a `.glb`/`.gltf` file, reading only the JSON, chunk headers and image headers. Never throws: failures are `GltfFacts.parseError`. |
| `.gltf` | `GltfUris` | External resource URIs (`externalResourceUris`), decoding (`decode`, `relativePath`), safe resolution next to the model (`resolve` → `Resolution`), and the `isInside` folder check. |
| `.gltf` | `GltfSidecars` | Importing a `.gltf` with its external files: the relative paths it references (`resourcePaths`, `?query`/`#fragment` dropped) and copying them from the source folder into a destination folder with the same layout (`copy` → `CopyReport` of missing / unsafe / failed paths). |
| `.gltf` | `Base64Decoder` | Base64 for `data:` URIs with Android `Base64.DEFAULT` leniency. |
| `.georef` | `GlbGeoreferenceDetector` | Is this GLB's first POSITION accessor a plausible WGS84 location? Reads the header and JSON only. Returns `Result.NotGlb / Rejected / NotGeoreferenced / Found`, each with a reason. |
| `.georef` | `GlbGeoreferenceReprojector` | Rewrites such a GLB into local ENU metres about its origin. Bytes in (never modified), `Result.NotGlb / Malformed / NotGeoreferenced / Rejected / Failed / Reprojected` out. |
| `.georef` | `GeoreferenceRules`, `GeoreferencedOrigin`, `GeoreferenceConfidence`, `PositionSpan` | The shared plausibility thresholds and result types. |

## API sketch

```kotlin
val facts = GltfFactsReader.read(file)                 // GltfFacts; check parseError first

when (val r = GlbGeoreferenceDetector.detect(file)) {
    is GlbGeoreferenceDetector.Result.Found -> r.origin   // latitudeDeg, longitudeDeg, heightM + confidence
    else -> Unit                                          // NotGlb / Rejected / NotGeoreferenced: see r.reason
}

if (GlbGeoreferenceReprojector.isCandidate(file.name, file.length())) {
    val r = GlbGeoreferenceReprojector.reproject(file.readBytes())   // input array is not modified
    if (r is GlbGeoreferenceReprojector.Result.Reprojected) file.writeBytes(r.bytes)
}

val uris = GltfUris.externalResourceUris(json).getOrElse { emptyList() }
when (val res = GltfUris.resolve(modelFolder, uri)) { is GltfUris.Resolution.Found -> res.file; else -> null }

val report = GltfSidecars.copy(pickedFolder, bundleFolder, GltfSidecars.resourcePaths(json).getOrThrow())
// report.missing / unsafe / failed (relative paths), report.firstError; the caller logs
```

The app keeps thin wrappers that add its logging and map to its own types:
`util/GlbGeoreferenceDetector` and `util/GlbGeoreferenceReprojector` (→ `EmbeddedModelLocation`),
`ui/models/GltfResources` (logs unparseable JSON), and `ui/models/readiness/GeokitGltfFacts`
(`GltfBounds` → the readiness `Bounds` of float `Vec3`).
The importer (`ui/models/ModelsFragment`) calls `GltfSidecars` directly and logs its `CopyReport`.

## Conventions

- **Never logs, never throws** across the public API: results and reasons are returned, and the caller
  logs (the app's wrappers write the same lines as before the move). Diagnostics must never contain
  coordinates, so results carry them only in typed fields.
- **Georeference heuristic** (Metashape Y-up export): X = longitude, Y = height (m), Z = −latitude, taken
  from the centre of the first POSITION accessor's `min`/`max`. Plausible when lon ∈ ±180, lat ∈ ±90,
  height ∈ −1000..9000 m, not null island (|lat|, |lon| < 1e-6), and both spans ≤ 0.05°. HIGH confidence
  for spans of 1e-7..0.005° on both axes, otherwise MEDIUM. Method label `GLB_POSITION_WGS_LIKE`.
- **Reprojection output** is float32 local ENU metres about that origin (`LocalEnu`, WGS84 ellipsoid)
  in the renderer's model convention: **east → −X, up → +Y, north → +Z**. Accessor `min`/`max` are
  rewritten and `asset.extras.surrealarReprojection = "wgs84-enu-north+z-v2"` is added. The output bytes
  are pinned by `GlbGeoreferenceGoldenTest` (same hashes as the app's golden test recorded before the
  move); a change there changes how existing imports look, so treat it as a format change.
- **GLB validation** (`GlbContainer.check`, used by the reprojector): declared total length = byte
  count; complete chunk headers; unsigned chunk lengths that fit the remaining bytes (no Int
  wrap-around); the first chunk is a non-empty JSON chunk whose length is a multiple of 4; one JSON
  chunk; BIN, if present, second. A BIN chunk of unaligned length and unknown chunks after it are
  accepted (the golden `interleaved` input has both; the rewrite pads the BIN). The detector and
  `GltfFactsReader` read only the start of the file, so they check that the declared length is in the
  file and that the JSON (and, for facts, BIN) chunk ends inside it, and ignore bytes after it.
- **Reprojection is two-phase**: every POSITION accessor is validated first (FLOAT `VEC3`, not
  `normalized`, not sparse, bufferView in range of buffer 0 and the BIN chunk, buffer `byteLength` ≤ BIN,
  stride 0/absent = 12 or a multiple of 4 ≥ 12, `byteOffset + (count − 1)·stride + 12 ≤ bufferView.byteLength`
  in overflow-checked `Long`), and accessors that overlap are rejected unless they describe exactly the
  same vertices (transformed once) or interleave without sharing bytes. Only then are vertices
  transformed, into separate arrays, and written into the new output GLB. The caller's array is never
  modified, whatever the result.
- **URIs**: `data:` is embedded; other URIs are percent-decoded with `+` kept literal; a scheme or an
  absolute path is not a file next to the model; resolution must land strictly inside the folder
  (prefix plus separator, so `models2/` is not inside `models/`).
  `GltfSidecars.copy` applies the same check on both sides: a source outside the source folder (or
  absent) is *missing*, a target outside the destination folder is *unsafe*, an I/O error is *failed*;
  one bad resource never stops the others. Unlike `GltfUris.resolve` (used by the facts reader),
  `resourcePaths` drops a `?query`/`#fragment` before decoding, as the app's viewer does.
- Units and names follow geokit (`latitudeDeg`, `heightM`), `Double` for measurements, `null` = unknown.

## org.json

The module compiles against Android's own `org.json` API through `com.vaadin.external.google:android-json`
(`compileOnly`, plus `testImplementation` for the JVM tests), the same arrangement as
`geokit-receiver-emlid`. At runtime a plain JVM consumer gets `org.json:json` 20240303 (`runtimeOnly`;
public domain since 20231013). It is excluded from this module's `testRuntimeClasspath` so the tests
run against android-json only, and the app excludes it everywhere so the APK uses the platform's
`org.json`. `libs/geokit-jvm-smoke` checks that a plain JVM consumer works with just the declared runtime
dependencies.

**Key order differs between implementations.** android-json is an old snapshot of Android's
implementation whose `JSONObject` keeps keys in a `HashMap`; current Android uses a `LinkedHashMap`
(insertion order), and `org.json:json` uses a `HashMap` again (its own hashing, so not necessarily the
android-json order either). So the reprojector's re-serialised JSON has the same content but a
different key order in this module's JVM tests, on a device, and in a desktop JVM consumer. The exact output bytes are therefore pinned by the app's
`GlbGeoreferenceGoldenTest` (Robolectric = Android's org.json); this module's golden test checks a
key-order-independent digest (`GlbDigest`: every chunk header, every non-JSON byte, the JSON content and
its padded length) whose expected values the app test records from the byte-pinned outputs. Anything
here that compares serialised JSON text must allow for this.

### Bounded, strict JSON parsing

Every externally supplied JSON document is validated by the internal `BoundedJson` before org.json sees it: glTF
JSON in `GlbMeshReader`, `GltfFactsReader` (GLB and `.gltf`), `GltfUris` / `GltfSidecars`, the georeference detector,
reprojector, `ExplicitGlbPreparation`, `ModelDeclarationReader`, `PreparedReferenceReader`, `PreparedModelOrigin`
and `ModelGeoreferenceCodec`. The validator is iterative (no recursion) and accepts only strict RFC 8259 text with
a root object, at most **128** levels of array/object nesting, unique member names, and nothing after the root
except whitespace or NUL padding. org.json implementations are recursive and lenient (single-quoted strings,
comments, unquoted names, `;` separators, trailing content, duplicate names resolved differently by android-json,
Android and `org.json:json`); text that passes the validator means the same thing to all of them and cannot
overflow the parser's stack. Size limits are unchanged: GLB JSON chunks 8 MiB (detector, reprojector, explicit
preparation, readers), mesh reader 8 MiB, glTF facts and URIs 64 MiB, metadata text 64 KiB.

Failure semantics: `GlbMeshReader`, `ExplicitGlbPreparation`, `ModelGeoreferenceCodec.decode` and
`PreparedReferenceReader.read` throw `IllegalArgumentException` (the reader also `IOException` for I/O);
`GlbGeoreferenceDetector.detect` returns `Rejected(JSON_PARSE_ERROR)`; `GlbGeoreferenceReprojector.reproject`
returns `Failed`; `ModelDeclarationReader.read` returns `Rejected` (never `Absent` for a malformed declaration);
`PreparedModelOrigin.read` returns null; `GltfFactsReader.read` returns facts with `parseError`;
`GltfUris.externalResourceUris` returns a failed `Result`. No entry point catches `StackOverflowError`.

### Prepared models: provenance and placement

`PreparedReferenceReader.read` recovers every field explicit preparation records (schema version, operation,
source declaration, source fingerprint, source and target origin, frames, epoch, axes, height reference, vertical
datum, geoid model and version, tolerances, `referenceAssumed`, and for version 2 the transformation, its registry
status and dataset versions). Fields a version does not record are null, never defaulted. Unknown versions,
unknown fields, wrong types and inconsistencies (operation vs version, source vs target epoch, identical frames
in a cross-frame record, non-established status, tolerances, fingerprint disagreement, conflicting markers) are
rejected. The result is **structurally validated provenance, not proof**: nothing in a GLB shows that its geometry
came from the recorded source. `matchesCurrentRegistry()` re-checks a recorded transformation against the current
default registry.

`PreparedModelReference.placementCompatible(frameId, epochYear)` decides placement on the PREPARED target frame
and epoch (after cross-frame preparation the source origin no longer describes the geometry). Frames must be
known and identical, except for the one declared labelling alias `wgs84-as-itrf2014` ⇄ `itrf2014` (same ITRF2014
coordinate numbers); epochs must both be known and equal; output axes must be `WEST_UP_NORTH`. Plain `wgs84` is
never equivalent to an ITRF frame and no epoch is propagated. `ExplicitGlbPreparation.placementCompatible` is the
source-declaration check and is meaningful only for same-frame preparation.

Base64: the app's `minSdk` is 24 and `java.util.Base64` needs API 26, so main code uses `Base64Decoder`
(an app Robolectric test, `Base64CompatTest`, checks it against `android.util.Base64.DEFAULT`). Tests may
use `java.util.Base64`.

## Known limitations

Documented, not changed (changing them would change how existing or new imports behave):

- **Node transforms are ignored** by the reprojector and the detector: only the dense POSITION data and
  the accessor `min`/`max` are used. A model whose georeference lives in a node translation/matrix is
  not detected. Sparse POSITION accessors are rejected by the reprojector (the file is left as it is).
- **Whole file in memory**: the reprojector reads the entire GLB onto the heap and builds one output
  array of about the same size, plus the transformed positions (12 bytes per vertex), so peak memory is
  about 2× the file size plus the position data.
- **Stricter than the old in-app code**: files it used to rewrite despite a spec violation (declared
  length ≠ file size, misaligned JSON chunk, BIN not the second chunk, bufferView/accessor ranges past
  their bufferView, embedded data in a buffer other than 0, stride < 12) are now left unreprojected
  (`Malformed` / `Rejected`). The old code either wrote outside the accessor's data or relied on bytes
  the spec does not guarantee.
- **Size caps differ**: reprojection is skipped above 128 MB (`GlbGeoreferenceReprojector.MAX_FILE_BYTES`)
  while the app imports up to 150 MB (`ModelFileIo.MAX_IMPORT_BYTES`). A georeferenced GLB of 128–150 MB
  imports unreprojected (and renders as a far-away sliver).
- **Detector LOW confidence is unreachable**: spans ≥ 0.05° are rejected before confidence is assigned,
  so the detector returns only HIGH or MEDIUM (the reprojector has no LOW branch at all).
- **The detector does not check the reprojection marker**: it runs on stored, already-reprojected files,
  where the vertices are local metres centred near (0, 0, 0), so such files normally read as not
  georeferenced (span or null-island checks) rather than "reprojected, origin = …"; a model under about
  5 cm across whose centre is not within 1e-6 of zero could read as a bogus location near (0°, 0°).
  The origin is kept on the model row at import instead.
- **Normals must follow the coordinate-space convention** when the source units are anisotropic (legacy
  degrees + metres; explicit feet + metres). The convention is inferred, not declared: per position + normal
  accessor, every vertex whose two interpretations differ by more than 1° and that a rendered triangle uses votes
  "coordinate" only when its coordinate interpretation is within 45° of the area-weighted geometric normal and
  closer to it than the metric interpretation; ≥ 90 % must vote "coordinate", otherwise `INVALID_DIRECTION`.
  Vertices nothing renders do not vote; sensitive normals on points or lines alone are rejected. Limitations: it
  is a heuristic consistency test, not proof; it rejects legitimately authored normals that deviate strongly from
  the geometry (bent or artist normals on sensitive vertices); convention errors below 1° (normals within 1° of an
  axis, nearly flat terrain) are not detected. An explicit normal convention in the declaration would replace it.
- **Distance-bearing material extensions are rejected** under reprojection (`KHR_materials_volume`); allowed
  extensions are unitless, UV-space or tangent-space only.
- The detector looks at the first primitive of the first mesh only; the reprojector takes its origin
  from the first POSITION accessor and rewrites every POSITION accessor (`FLOAT`/`VEC3`, embedded BIN).

### Geometry, exchange and spatial limits (verified 2026-11-29)

- `GlbMeshReader` / `GlbMeshWriter` are **geometry only**. The writer keeps positions, indices and an optional
  uniform colour; textures, UVs, normals and materials are dropped, so it is not a format converter. The reader
  rejects external buffers, sparse or quantized accessors, any `extensionsRequired`, any extension on a node or
  primitive, skins, morph targets and animations; JSON nested deeper than 128 levels; malformed JSON
  (`IllegalArgumentException`). Without a `scene` property it uses scene 0.
- `signedShellVolume` is an algebraic sum (two overlapping closed boxes count twice), never a certified solid
  volume. `pipeRoute` returns separate, unjoined segments. `OverlayGeometry.box` is wound inward on purpose.
- Terrain functions assume one surface per location: overlaps, gaps and stacked surfaces are reported, not
  resolved; projected areas count each triangle separately. Aspect is meaningless on nearly flat facets.
- Ray hits whose computed point lies off the triangle by more than 1e-9 (relative) — only nearly parallel rays —
  are misses; this bound makes the BVH's padded culling exact (indexed results equal brute force, ties included).
  The ray–triangle test is not guaranteed watertight for oblique rays through shared edges.
- `PlacedMesh` takes a float32 renderer matrix: translations near 6e6 m resolve to about 0.5 m, so rebase
  (`MeshFrames.rebase`) before placing or writing GLB / STL. The OBJ parser accepts Java number syntax; the STL
  reader rejects non-zero attribute bytes. BVH build is about 2.3 s for 1 M triangles on a desktop JVM.

## Tests

`..\gradlew.bat :geokit-models:test` from `libs/` (plain JUnit, no Robolectric or Android), or `.\gradlew.bat :libs:geokit-models:test` from the repository root. Fixture: `src/test/resources/models/surreal-test-cube-1m.glb`
(also in the app's test resources). Golden inputs are built in code by `GoldenGlbs`, kept byte-identical
with the app copy (`app/src/test/java/app/surrealar/util/GlbGeoreferenceGoldenTest.kt`); their SHA-256 is
asserted too.


## Mesh geometry (development branch)

`TriangleMesh` owns packed double XYZ coordinates and indexed triangles; `MeshMeasurements` reports surface area, surface centroid, indexed-edge topology and conditional algebraic signed shell volume. `MeshQueries` supplies two-sided ray/triangle and ray/box queries, linear first-hit and nearest-point searches. All units and axes follow the caller's frame. No implicit georeferencing, welding or solid validity certification; self-intersection and nested shells are not checked. Static geometry only. GLB extraction and accelerated spatial indices are separate follow-up work. Physical validation against independent control points remains outstanding.


`GlbMeshReader.read(bytes, maxVertices, maxTriangles)` extracts embedded static uncompressed triangle primitives from the selected scene, applies node transforms, corrects reflected winding, and fails closed on unsupported geometry or invalid ranges. Explicit output budgets include instantiated primitives; positions are float VEC3, indices unsigned byte/short/int. External buffers, sparse/quantized/compressed geometry, animation and morphing are outside this initial reader. `MeshSpatialIndex(mesh, leafSize)` builds a median-partitioned BVH and provides accelerated first-hit and nearest-point queries. Regression tests compare against linear queries; full build and independent validation pending.


### Terrain and model inspection

`TerrainSurface` requires an explicitly transformed ENU metre mesh (X east, Y north, Z up), not raw glTF Y-up vertices. It exposes highest/lowest elevation, all vertical triangle intersections (with duplicates along shared edges), face slope/downhill aspect, and uniformly sampled profiles preserving misses. `TerrainMeasurements.projectedAreaM2` sums projected triangle areas, not a union footprint. `ModelDeviation` compares identified surveyed points in the same frame to nearest 3-D surface points or a selected vertical surface, preserving unmatched points and reporting signed vertical bias and RMS statistics. No coordinate conversion or physical accuracy is inferred. `MeshSpatialIndex.allHits` returns all forward triangle hits with an explicit hit budget. Full build, independent numerical and field verification remain pending.


### Model frames and exact sections

`MeshFrameTransform` applies explicit orthogonal axes, positive uniform scale and source/target origins with double precision; reflected transforms reverse winding. `MeshFrames` includes explicit east-up-south and existing west-up-north model conventions, rebasing, and international/US survey foot factors. These operations do not establish georeferencing or change a height datum. `MeshSections` intersects triangles with arbitrary planes, reporting coplanar faces and isolated touches. `TerrainSections` extracts elevation contour segments and finite vertical baseline cross-sections in ENU metres. Segments retain original triangle indices; shared edges can duplicate, coplanar patches are not filled, and segments are not stitched. Output budgets fail closed. Verification pending.


### Earthwork and contour stitching

`TriangleClipping` clips a triangle to either half-space without capping. `Earthwork.againstElevation` integrates positive and negative vertical differences exactly over individual planar triangles in ENU metres, splitting at the reference elevation. A caller must establish a single-valued terrain and intended footprint; overlaps are counted multiple times, gaps are not filled, no physical stockpile or solid validity is certified. `SectionStitching` joins section endpoints with an explicit tolerance, removes duplicate/collapsed edges, stops at ambiguous branches, and exposes polyline lengths. No transitive welding or coplanar-patch reconstruction. Verification pending.


### Procedural geometry and GLB export

`MeshGeneration` creates outward-oriented boxes, faceted cylinders with optional caps, independent cylinder routes, strictly convex XY extrusions, and combined indexed meshes with explicit budgets. Routes are visualization envelopes, not joined or hollow pipe solids. `GlbMeshWriter` emits a static position-only indexed GLB in caller-supplied glTF-compatible metre axes. It checks Euclidean float32 rounding error and rejects collapsed or reversed originally nondegenerate triangles; rebase before export if necessary. No materials, textures, normals, geographic metadata or application placement are emitted. Round-trip and analytic tests added; compilation, ABI and independent validation pending.


### Explicit model coordinates

`ModelCoordinateMapper` converts declared geographic, fixed-zone WGS84-ellipsoid UTM, supported NAD83(2011) State Plane, and terrestrial ECEF vertices to same-frame ENU metres. Source axes and length units are explicit; unknown heights are rejected and orthometric heights require a caller-supplied matching undulation model. State Plane inverses currently support Lcc2 and Tm only. No frame transformation, epoch propagation, material preservation or edge subdivision is implied. A local-radius budget limits mesh extent. Reference declarations are not evidence of actual source accuracy. Verification pending.


`ModelGeoreferenceCodec` stores versioned declared CRS, origin, axis labels, optional source SHA-256, and mandatory orthometric geoid identity/version. The legacy heuristic now rejects previously marked models and writes a numerical origin explicitly labelled assumed, not verified. No new application placement workflow is enabled. Full verification pending.


### Mesh preparation

`MeshDiagnostics` reports packed geometry byte counts (not peak heap), actual float32 rounding and triangle collapse/orientation changes. `MeshCleanup` optionally welds exact positions, removes degenerate and duplicate faces under an explicit winding policy, compacts unused vertices and labels vertex-connected components. Geometry only: do not use it to preserve material, normal or UV seams. Verification pending.


`EllipsoidGeometry` generates closed faceted visualization meshes from explicit positive principal semi-axes and orthogonal directions; it does not estimate statistical confidence. `GlbMeshWriter.writeColored` accepts a uniform linear RGBA material. Verification pending.


### Geometry exchange

`ObjMesh` reads/writes the position-only triangular OBJ subset (including relative negative indices), with bounded input lines and geometry budgets. It rejects materials, texture/normal records, polygons and unsupported face syntax. `BinaryStlMesh` reads/writes binary STL, verifies record length, rejects nonzero facet attributes, and checks float32 export precision and triangle orientation. STL vertices are independent per facet; exact welding is opt-in. Neither format establishes axes, units, datum or geographic placement. Verification pending.


Explicit source declarations use asset.extras.geokitSourceReference (no enclosing-file hash) or a separately supplied JSON sidecar with the exact source SHA-256. Conflicting or invalid declarations fail closed. SurReal AR currently preserves embedded declarations and suppresses heuristic reprojection; explicit conversion and frame-compatible placement are not enabled.
