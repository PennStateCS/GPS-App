# GeoKit Models and SurReal AR — verification and stabilisation report

Branch `feature/geokit-models-geometry` (start: `acd70967`), 2026-11-29. Not merged to main.

**Evidence levels used in this report.** *Executed* = a test or command ran on this branch and its result is
quoted. *Independent reference* = compared against an implementation that shares no code with GeoKit (pyproj /
PROJ, NumPy, a 60-digit solver, analytic formulas, the Khronos glTF Validator). *Source review* = read, not
executed. No field, device or survey-grade accuracy is claimed anywhere in this report: everything below is
desktop JVM and synthetic data.

## 1. Build summary

All executed on this branch (Windows 11, PowerShell, final run after merging the geometry work):

| Task | Result |
|---|---|
| `-p libs test` | pass — core 547, gnss 552 (3 skipped), receiver-emlid 268 (1 skipped), ar 156, models 233 (1 skipped: opt-in benchmark), jvm-smoke 14; 0 failures |
| `-p libs checkKotlinAbi` / `updateKotlinAbi` | pass; regeneration produced no diff |
| `-p libs publishAllPublicationsToLocalTestRepository` | pass (local repository only) |
| `-p libs/consumer-check test` (Kotlin + Java consumer) | pass |
| `-p libs dokkaGenerate` | pass |
| `:app:testDebugUnitTest` | pass — 2,261 tests, 0 failures |
| `:app:assembleDebug` | pass (`app-debug.apk`) |
| `:app:compileDebugAndroidTestKotlin` | pass |
| `:app:lintDebug` | **fail, pre-existing** — 4 errors in files this branch does not touch (`InternalNmeaSource` MissingPermission ×2, `NavLogger` RestrictedApi, `DiagnosticExportUi` SupportAnnotationUsage). CI does not run lint. Not changed here (`InternalNmeaSource` is off-limits GNSS code). |

Baseline at `acd70967`: **did not compile** (`geokit-models:compileKotlin`: android-json's `JSONObject.keys()` is a
raw `Iterator`, so keys were `Any?`). That blocked publish, consumer check and the app. Fixed in `ed141c4d`.
The ABI dumps were regenerated with `updateKotlinAbi` only (no hand edits).

## 2. Numerical verification

| Area | Reference | Cases | Worst error | Tolerance (why) |
|---|---|---|---|---|
| Legacy reprojection positions (lat −80…84) + explicit geographic, UTM N/S, SPCS 6562 (LCC) / 6536 (TM) in m and US ft, ECEF; 3 output axis conventions | pyproj 3.8.0 / PROJ 9.8.1, `tools/georef/gen_direction_vectors.py` | 71 | 3.7e-6 m | 1 mm (float32 output ≤ 6e-5 m within 1 km) |
| Normals / tangents, same cases | pyproj central-difference Jacobian; normal = unit(J·d1 × J·d2), no inverse transpose | 71 | 1.3e-7 rad | 2e-5 rad (finite-difference reference) |
| Cross-frame `prepareInFrame` (ITRF2014 / ITRF2020 / NAD83(2011), 4 sites), every vertex | PROJ time-dependent transformation at the declared epoch, `gen_cross_frame_vectors.py` | 24 | 1.9e-6 m; 9.9e-8 rad; target origin ≤ 1e-9° | 1 mm; 2e-5 rad |
| Ray–triangle distance | independent 60-digit Cramer solve | 42,127 | 1.8e-14 rel | 1e-9 rel |
| BVH vs brute force (aimed, at-`maxDistance`, soup, grazing rays; nearest point) | same kernel, exact identity | > 35,000 | 0 (bit-identical) | exact |
| PlacedMesh (non-uniform scale, reflection) | brute force on the mesh transformed in double | > 3,000 hits | ≤ 1e-9 rel | 1e-9 rel |
| closestPoint | independent Ericson Voronoi-region implementation | 10,000 | 3.2e-13 (× triangle size) | 1e-7 |
| Earthwork (pyramid, paraboloid), elevation / slope / aspect, contours, sections | analytic / closed-form integrals | ~4,000 | 1.6e-12 rel; ≤ 1e-9 m | 1e-9 – 1e-10 |
| Procedural geometry (box, cylinder, extrusion, ellipsoid) | analytic area / volume | > 500 | ≤ 1.25e-8 rel (cylinder, coordinate rounding at 5e6 m) | documented per case |
| GLB scene flattening (TRS, matrix, reflection, instancing, 3 index widths, stride 52) | NumPy / SciPy flattening | 10 triangles | 5.3e-15 m | 1e-9 |

**Quantisation, reported separately (§8).** *Input:* a GLB stores float32. Longitude in float32 degrees has an ulp of
7.6e-6° (≈ 0.64 m east–west at 41° N); a UTM northing near 4.5e6 m has an ulp of 0.5 m. This is in the source file
and no conversion can recover it; the references above start from the float32 inputs, so it is excluded from the
conversion error. *Conversion:* ≤ 3.7e-6 m (table). *Output:* float32 local metres within 1 km of the origin,
≤ 6e-5 m. Users should know that coordinate-valued GLBs carry metre-to-decimetre input quantisation by construction.

## 3. Defects found and fixed

| # | Severity | Defect | Root cause | Fix | Regression test | Commit |
|---|---|---|---|---|---|---|
| 1 | Critical | Branch did not compile | android-json `keys()` is a raw Iterator | cast to `String` | build | ed141c4d |
| 2 | High | Normals silently wrong for models whose normals are metric (not coordinate-space) under anisotropic units | the two conventions differ under degrees+metres / feet+metres; the code assumed one | per-vertex comparison with the triangle geometry; reject (`INVALID_DIRECTION`) when stored normals follow the other convention | `DirectionReferenceTest` (metric normals rejected) | 9081490f |
| 3 | Medium | `KHR_materials_volume` allowed under reprojection | its distances are model units; units change on reprojection | removed from the allowed list | `ContentPreservationTest` | b924101f |
| 4 | Medium | Malformed declarations threw `JSONException`, not `IllegalArgumentException` | unwrapped org.json calls | wrap; `requireNotNull` for required objects | `GeoreferenceMetadataMatrixTest` | b5e2924b |
| 5 | High | BVH could return a different hit from brute force (face-coincident hits, inclusive `maxDistance`, ties) | exact ray–box culling with rounding | bounded hit-point check + provably safe padded culling | `SpatialVerificationTest` | ea097191 |
| 6 | High | Deeply nested GLB JSON → `StackOverflowError` (escapes `catch(Exception)`) | recursive parser, no depth bound | iterative pre-scan, depth ≤ 128 | `GlbMeshVerificationTest` | eac5a4f2 |
| 7 | Medium | `GlbMeshReader` leaked `JSONException` | unwrapped extraction | rethrow as `IllegalArgumentException` | same + fuzz | eac5a4f2 |
| 8 | Low | `barycentric()` threw on overflow, aborting nearest-point queries | scaling overflow for tiny remote triangles | return null; edge fallback | `MeshVerificationTest` | 9289dc99 |
| 9 | Medium | AR tap: a BVH-exact hit beat a model without a pick index that was in front of it | exact path skipped the distance comparison | `ModelPick.choose` compares world distances along the tap ray | `ModelPickTest` | 66120b81 |
| 10 | Low | Bundle manifest / sidecar could be left partial on interruption | plain `writeText` | fsynced temp file + rename, never overwrite | `ManagedGlbImportTest` | 66120b81 |
| 11 | Test defect | State Plane test used EPSG 32128 (NAD83 1986) | wrong code; the table is NAD83(2011) | 6562 | — | 9081490f |

## 4. Verification by spec area

- **§4 Geometry / §5 exchange (executed, independent references):** see the table above. Khronos glTF Validator
  2.0.0-dev.3.10: all 7 GeoKit writer outputs 0 errors / 0 warnings / 0 infos; `rich-scene.glb` 0 errors (5 infos:
  unused attributes); 22 of 25 rejection fixtures are invalid glTF, 3 are valid but outside the reader's static
  subset (Draco-required, LINES, morph targets). The writer is geometry-only and is not a converter.
- **§6 Legacy reprojection (executed + source review):** convention X = lon°, Y = h m, Z = −lat° → WEST_UP_NORTH is
  a proper rotation (positive Jacobian determinant); origin = centre of the first POSITION accessor's bounds;
  0.05° span and −1000…9000 m height gates; marker `wgs84-enu-north+z-v2` unchanged.
- **§7 Normals / tangents (executed, independent):** J⁻ᵀ for normals, J + Gram–Schmidt for tangents, w kept.
  Ambiguous convention is rejected, not guessed (defect 2).
- **§8 Explicit CRS (executed):** positive cases in the table. Negative matrix (`GeoreferenceMetadataMatrixTest`):
  UTM zone 0 / 61, bad hemisphere, non-WGS84 UTM, unknown frame, non-positive / NaN unit scales, infinite epoch,
  NAD83(1986) and non-NAD83(2011) State Plane, scaled degrees, ECEF with orthometric height or unequal units,
  orthometric without datum or geoid, ellipsoidal with a datum or a geoid, unknown height reference, epoch
  mismatch, HOM zones (no inverse), out-of-zone and out-of-area points, NaN input, missing undulation; H + N
  conversion verified.
- **§9 Cross-frame (executed, independent):** per vertex against PROJ; rejects epoch mismatch, unknown epoch,
  WGS84 ↔ ITRF and beta (NATRF2022) requests; source untouched; no epoch propagation.
- **§10 Preservation (executed):** legacy and explicit outputs differ from the input only in POSITION / NORMAL /
  TANGENT xyz bytes, the POSITION accessor bounds and `asset.extras` provenance; materials, textures, samplers,
  image bytes, UVs, colours, indices, names, extras and unrelated BIN bytes are identical; tangent w kept.
- **§11 Metadata / provenance (executed):** strict codec (version, types, fields, size); absent / embedded /
  sidecar / conflicting / wrong-SHA / unbound / malformed declarations; v1 and v2 prepared provenance recovered;
  tampered status or version throws; repeated preparation refused by the explicit, legacy and declaration paths.
- **§12 Goldens:** all input hashes unchanged. One expected output changed: `interleaved` is now rejected
  (`UNSUPPORTED_LAYOUT`) instead of rewritten — it has a non-identity node translation (ignored by reprojection, so
  a translation in source units would be applied after positions became metres) and a primitive with a NORMAL but
  no POSITION (cannot be transformed). Rejecting is the correct, fail-closed behaviour. Other goldens compare the
  legacy output after stripping only the new `surrealarReprojectionOrigin` provenance, whose values are asserted.
- **§13 App (executed tests + source review):** `ResolvedModelTransform` replaces the inline transform chain;
  `ModelTransformGoldenTest` still pins it. Picking: ray unprojected through the same view-projection as the
  existing selection; the screen-space bbox broad phase is conservative (16 dp slack; a corner behind the camera
  counts as a hit), so it does not drop valid hits; defect 9 fixed. Pick indices are built off the main thread,
  only for GLBs ≤ 4 MB and ≤ 4 at a time. Readiness: `GeometryInspector` runs on `Dispatchers.IO`, is advisory
  (INFO/WARN, never FAIL) and its memory line says it excludes textures and renderer overhead.
- **§14 Managed bundles (executed):** source retained byte for byte; prepared file is separate; manifest records
  both SHA-256s and `referenceAssumed: true`; budget overrun and rejected reprojection leave only the source;
  already-prepared files are recovered, not re-prepared; atomic provenance writes. Bundle backup is **not** claimed
  and export is not implemented.
- **§15 Performance (desktop JVM only, OpenJDK 21, Windows 11, 20 logical CPUs; not device):** BVH build 8 ms /
  162 ms / 2.3 s for 2 k / 100 k / 1 M triangles; first hit 2–9 µs; GLB read 31 ms and inspection 1.35 s at 1 M
  triangles. Tablet timings have not been measured.
- **§16 Fuzz (executed, deterministic seeds):** GLB 16,000 cases, OBJ / STL / constructors 4,000 each — every case
  returned a bounded mesh or threw `IllegalArgumentException`; slowest 24 ms. Georeference parsing is covered by
  the strict-codec matrix and the GLB reader fuzz (the reprojector shares `GlbContainer`).
- **§17 Docs / ABI:** CHANGELOG, `geokit-models/README.md` (limitations) updated; ABI regenerated by the tool.

## 5. Risks

- **Critical:** none open.
- **High:** none open. Pre-existing lint errors (4) block `lintDebug` but not CI.
- **Medium:** float32 input quantisation of coordinate-valued GLBs (inherent; document to users). BVH build time
  at 1 M triangles (the app caps pick indices at 4 MB files). `PlacedMesh` float32 matrices need rebasing far from
  the origin. Normal-convention detection needs triangle geometry; point-only normals under anisotropic maps are
  rejected.
- **Low:** ray–triangle not watertight for oblique rays through shared edges; OBJ accepts Java number syntax; STL
  rejects non-zero attribute bytes; `GeometryInspector` does not catch `OutOfMemoryError`.
- **Not verified:** on-device performance, AR rendering on the tablet, field placement accuracy.

**Merge blockers:** none in code. On-device smoke test of model import, AR placement and tap selection is
recommended before merging.

## 6. Recommendation

**Ready to merge after an on-device smoke test** (of the four options: ready to merge / ready after on-device
smoke test / needs fixes / not ready). Every executed check passes except the pre-existing lint errors, which are
unrelated to this branch; eleven defects were found and fixed with regression tests; numerical behaviour agrees
with independent references well inside tolerance. What remains unverified is behaviour on the tablet: import of a
real georeferenced GLB, AR placement and tap selection, and performance. No field accuracy claim follows from
this report.
