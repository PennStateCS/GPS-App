# GeoKit Models and SurReal AR — final stabilization pass

Follow-up to [`geokit-models-2026-11-29.md`](geokit-models-2026-11-29.md). Branch `feature/geokit-models-geometry`;
not merged to main.

**Evidence levels.** *Executed* = a test or command ran on this branch and its result is quoted. *Independent
reference* = compared against code that shares nothing with GeoKit (pyproj / PROJ, analytic). *Source review* =
read, not executed. *Device* = observed on the physical tablet. Nothing in this report establishes field
accuracy: independent survey-control validation is still outstanding.

## 1. Repository status

| | |
|---|---|
| Starting commit | `ba6645d72685b8815967f4cb51aa050d93c692ee` |
| Final code commit | `0cf024bc3f28647c18037ce8f390bbd2ccd5ceae` (this report is committed on top of it) |
| Branch | `feature/geokit-models-geometry` (pushed; not merged) |
| main | unchanged since the branch's last merge of main (no new commits to integrate) |

One stray uncommitted edit in `ModelDeviation.kt` (text typed before `package`) was removed with the owner's
approval before building; the file is identical to the committed version.

## 2. Defects found and fixed

| # | Severity | Defect | Root cause | Correction | Regression coverage | Commit |
|---|---|---|---|---|---|---|
| 1 | High | 200,000-level nested JSON crashed 8 public entry points with `StackOverflowError` (detector, reprojector, explicit preparation, declaration reader, prepared reader, prepared-origin recovery, `GltfUris`, `GlbMeshReader`) | recursive org.json parser, no depth bound outside `GlbMeshReader` | shared iterative strict validator `BoundedJson` before every external parse | `BoundedJsonEntryPointTest` (11 entry points × 6 payloads), `BoundedJsonTest` | 0cb9c9fb |
| 2 | High | `GlbMeshReader`'s depth guard bypassed: single-quoted strings and `//`, `/* */`, `#` comments hid brackets from its double-quote scanner while org.json still nested (overflow reproduced) | scanner and parser had different syntax assumptions | strict RFC 8259 validation (non-standard syntax rejected) | same | 0cb9c9fb |
| 3 | Medium | `GltfFactsReader` caught `Throwable`, swallowing `StackOverflowError` | broad catch | `Exception` + explicit `OutOfMemoryError` budget case | same | 0cb9c9fb |
| 4 | Medium | Non-standard JSON (comments, single quotes, duplicate keys, trailing content) accepted by some readers, rejected by others; duplicate names resolved differently by org.json implementations | lenient parsers | rejected consistently (duplicate names included) | `BoundedJsonEntryPointTest` | 0cb9c9fb |
| 5 | Medium | `ModelGeoreferenceCodec.decode` threw `NoSuchElementException` for an empty `utmHemisphere` | `String.single()` | explicit length check → `IllegalArgumentException` | codec fuzz | 561eeaf3 |
| 6 | Medium | `ExplicitGlbPreparation` leaked `org.json.JSONException` (153 of 10,812 fuzz cases) | unwrapped JSON access | mapped to `IllegalArgumentException` | `GeoreferenceFuzzTest` oracle | 561eeaf3 |
| 7 | High | Prepared-model placement compatibility used the SOURCE origin: an ITRF2014 → NAD83(2011) prepared model was reported compatible with ITRF2014 | only a source-metadata check existed | `PreparedModelReference.placementCompatible` on the prepared target frame / epoch | `PreparedProvenanceTest` scenarios 1–9 | da26775e |
| 8 | Medium | `PreparedReferenceReader` exposed a subset of the recorded provenance (no schema version, operation, status, dataset versions) and threw `ClassCastException` / `JSONException` / `EOFException` / `NoSuchElementException` | untyped field access | complete typed provenance, strict schema, consistency checks, `IllegalArgumentException` only, `matchesCurrentRegistry()` | `PreparedProvenanceTest` (round trips, 36-case malformed matrix), fuzz oracle | da26775e |
| 9 | High | Metric-space normals ACCEPTED on every surface sloped < 45° (legacy degrees + metres, explicit US feet + metres, strips): written wrong by the slope angle | the vote only checked the coordinate interpretation against a 45° bound | a vertex votes "coordinate" only when also closer than the metric interpretation (only tightens) | `NormalConventionReviewTest` | 94f1ec13 |
| 10 | Medium | Unreferenced / degenerate-only vertices counted as disagreeing and rejected valid models | no-geometry vertices counted in the denominator | they do not vote; points / lines alone still fail closed | same | 94f1ec13 |
| 11 | Low | Normal check computed every Jacobian twice and held 24 B/vertex of evidence | separate pre-pass | single pass (staged output, discarded on rejection), float evidence (12 B/vertex) | all direction tests | 94f1ec13 |
| 12 | Low | Import cancelled before the Add dialog (rotation / navigation) left the staged bundle until the next start's sweep | no cancellation cleanup | removed at once (NonCancellable) | source review; sweep tests | 9688c1ff |
| 13 | Low | Failed Room insert left the imported bundle until the next start's sweep; `addModel` / `deleteModel` swallowed `CancellationException` | catch-all handlers | insert failure removes the bundle (not on cancellation: the row may exist); cancellation rethrown | source review | 9688c1ff |
| 14 | Low | Import diagnostics recorded only the rendered size | — | render / source / prepared / bundle bytes (`ModelBundleStorage`) | `ModelBundleStorageTest` | 9688c1ff |

## 3. Task completion matrix

| Priority | Status | Evidence |
|---|---|---|
| 1 Shared bounded JSON parsing | **Implemented, executed** | defects 1–4; every external parse in geokit-models routed through `BoundedJson` (audit list in the models README) |
| 2 Direct georeferencing fuzz | **Implemented, executed** | §5 |
| 3 Target-frame placement compatibility | **Implemented, executed** | defect 7; nine required scenarios |
| 4 Prepared provenance recovery | **Implemented, executed** | defect 8 |
| 5 Normal convention review | **Implemented, executed** | defects 9–11; §6 |
| 6 Managed bundle lifecycle | **Implemented; partially executed** | defects 12–14; sweep / deletion / storage tests executed; cancellation and insert-failure cleanup verified by source review and compilation only (no ViewModel / Fragment harness) |
| 7 Device smoke testing | **Partially executed** | install, cold start, no crash on the tablet; georeferenced import / picking checklist outstanding (§9) |
| 8 Final regression and ABI | **Executed** | §4 |

## 4. Build results

Environment: Windows 11 Education (10.0.26200), PowerShell 5.1, Gradle 9.6.0 wrapper, AGP 9.5.1, Kotlin 2.4.21,
JDK 21 (JBR) toolchain targeting Java 17 for the libraries. Commands, in order, all from the repository root:

```
.\gradlew.bat -p libs updateKotlinAbi
.\gradlew.bat -p libs test checkKotlinAbi --continue
.\gradlew.bat -p libs publishAllPublicationsToLocalTestRepository
.\gradlew.bat -p libs/consumer-check test
.\gradlew.bat -p libs dokkaGenerate
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin --continue
.\gradlew.bat :app:lintDebug
```

| Task | Tests | Passed | Failed | Skipped | Previous report |
|---|---|---|---|---|---|
| geokit-core | 547 | 547 | 0 | 0 | 547 |
| geokit-gnss | 552 | 549 | 0 | 3 | 552 (3 skipped) |
| geokit-receiver-emlid | 268 | 267 | 0 | 1 | 268 (1) |
| geokit-ar | 156 | 156 | 0 | 0 | 156 |
| geokit-models | 260 | 259 | 0 | 1 | 233 (1) — +27 new tests |
| geokit-jvm-smoke | 14 | 14 | 0 | 0 | 14 |
| consumer-check (Kotlin examples + Java interop) | 29 | 29 | 0 | 0 | passed |
| app unit tests (Robolectric included) | 2,265 | 2,263 | 0 | 2 | 2,261 — +4 new tests |
| `updateKotlinAbi` / `checkKotlinAbi` | — | pass | — | — | geokit-models dump: 27 lines added, none removed (new public API only) |
| local publish | — | pass | — | — | local repository only |
| dokka | — | pass | — | — | |
| `assembleDebug` | — | `app-debug.apk` built | — | — | |
| `compileDebugAndroidTestKotlin` | — | pass | — | — | |
| `lintDebug` | — | 0 errors | — | — | 0 (after the earlier lint fix) |
| instrumented tests | — | not executed | — | — | blocker: `connectedAndroidTest` uninstalls the app afterwards, erasing the field data on the only test tablet |

Skipped tests (all pre-existing): opt-in performance baselines (`GeometryPerformanceBaseline`,
`SimulationPerformanceBaseline`, `BoundedNmeaLinesTest` throughput), placeholders (`NmeaComprehensiveTest`,
`GnssGraphTest`), an `@Ignore`d GSV merge test in `NmeaFuserTest`, and `ModelOrphanSweeperTest`'s symbolic-link case
(symlink creation needs a privilege this Windows account lacks; runs on Linux CI).

## 5. Georeferencing fuzz (Priority 2)

`GeoreferenceFuzzTest`, seed `0x6E0C0001`, full run (`GEOKIT_FUZZ_CASES_PER_BASE=900`): **10,812 cases** from 12
representative GLBs (legacy with normals / tangents / UVs / colours / indices; golden fixtures compass, triangle,
interleaved, stride0-asset, overrun; embedded explicit declarations — geographic with normals, ITRF2014, UTM;
v1 and v2 prepared outputs; a legacy prepared output), **325 s**, slowest case **161 ms**, **0 violations**.
The default suite runs 150 per base (1,812 cases). Codec fuzz, seed `0x6E0C0002`: 6,000 cases, 291 accepted (each
round-trips), 5,709 rejected with `IllegalArgumentException` only.

| Mutation | Cases | Mutation | Cases |
|---|---|---|---|
| JSON leaf (any) | 4,020 | metadata leaf (declaration / provenance) | 1,925 |
| BIN float (NaN, ±∞, 1e30, −0, subnormal, out-of-range degrees) | 1,590 | byte flips | 1,130 |
| invalid / truncated JSON | 257 / 257 | deep nesting (129–2,128) | 190 |
| duplicate key | 190 | inject marker (legacy / prepared / declaration) | 201 |
| wrong structure | 188 | remove field | 176 |
| oversize JSON (> 8 MiB) | 170 | chunk length / total length / truncate / extend | 138 / 125 / 112 / 131 |

Outcomes reached past container validation (not only early rejection): reprojector `Rejected` 2,399,
`NotGeoreferenced` 5,308, `Reprojected` 396, `Failed` 2,095 (container `Malformed` 574, `NotGlb` 40); declarations
`Declared` 1,079 → explicit preparation succeeded 320 times (each round-tripped through the reader) and rejected
759 times; prepared provenance read 718, rejected 2,934; prepared-origin recovered 473.

Asserted for every case: no JVM Error; no case > 5 s; source bytes never modified; staged `ModelPreparation`
publishes a file iff it reports success and leaves no temp file; a GLB carrying a declaration or prepared marker
is never reprojected heuristically; a declaration is never read as `Absent`; only `IllegalArgumentException` from
explicit preparation and `PreparedReferenceReader`; reprojector output ≤ 2 × input + 64 KiB.

## 6. Normal convention review (Priority 5)

Reproduced before the fix: metric normals accepted at 2° (and every slope < 45°) in the legacy convention and at
20° for an explicit UTM model in US survey feet; triangle strips likewise; a valid model with 3 of 12 unreferenced
vertices rejected. After: metric normals rejected at 2°–60°; coordinate normals accepted at 0°–80° and reproduce the
geometry within 0.05°; smooth-shaded domes accepted at 4×8 to 24×48 tessellation; strips and fans decide like
lists; points / lines with sensitive normals rejected; inconsistent normals (80° off) rejected; degenerate-only
triangles do not vote (never displayed). Thresholds (1° sensitivity, 45°, 90 %) unchanged; the change only adds a
condition.

Remaining limitations (documented): heuristic, not proof; strongly bent / artist-authored normals on sensitive
vertices can be rejected; convention errors below 1° are not detected (normals within 1° of an axis, nearly flat
terrain). Recommendation: an explicit normal convention field in a future declaration version.

## 7. Independent numerical results (compared with the previous report)

| Suite | Previous | This pass | Tolerance |
|---|---|---|---|
| Positions vs PROJ (71 cases: legacy, geographic, UTM N/S, SPCS LCC/TM m & US ft, ECEF, 3 axis conventions) | 3.7e-6 m | 3.7486601e-6 m (identical) | 1 mm |
| Normals / tangents vs PROJ Jacobians | 1.3e-7 / 1.2e-7 rad | 1.3160349e-7 / 1.2013700e-7 rad (identical) | 2e-5 rad |
| Cross-frame per vertex (24 cases) | 1.9e-6 m, 9.9e-8 rad | 1.9139168e-6 m, 9.8843121e-8 rad (identical) | 1 mm, 2e-5 rad |
| Golden inputs | unchanged | unchanged (no expected value edited) | exact |

No numerical regression: the single-pass normal transform performs the same operations per vertex.

**Accuracy terms, kept separate.** (1) *Source quantization*: float32 GLB coordinates — longitude in degrees
≈ 0.64 m east–west at 41° N, UTM northings ≈ 0.5 m; unrecoverable. (2) *Conversion error*: ≤ 3.7 µm against PROJ.
(3) *Output rounding*: float32 local metres, ≤ 6e-5 m within 1 km. (4) *Model surveying accuracy*: not measured —
depends on how the model was produced. (5) *AR registration accuracy*: not measured; device AR_VS_GNSS logs from
the earlier smoke test are diagnostics, not validation.

## 8. Managed bundles (Priority 6)

Lifecycle guarantees: only a Room row makes a model installed, and it is inserted after all files are complete;
source, prepared file and provenance live in one bundle folder; deletion removes the bundle folder and nothing
else; the orphan sweep works per top-level entry (a referenced prepared file keeps its whole bundle), ignores
entries younger than 10 minutes and never follows symbolic links; an import cancelled before naming, or whose
insert fails, removes its staged bundle; provenance and prepared files are written via temp file + rename.

Storage: a prepared bundle occupies roughly twice the source plus provenance. `sizeBytes` on the model row and the
150 MB import limit describe the rendered file, not total bundle storage; the import diagnostics line now records
render / source / prepared / bundle bytes. **Recommendation (not implemented):** decide a total bundle storage
policy and surface bundle size in the model details.

Backup scope: the coordinate backup exports model metadata, not model files; restoring it on another device
yields model rows without their assets. Bundle export / restore is not implemented.

## 9. Device verification (Priority 7)

Physical tablet: Samsung Galaxy Tab S10 (SM-X940), wireless adb. **Executed on device:** install of the final
debug APK (`install -r`, data kept) in 3.9 s; cold start to `MainActivity` 1,050 ms (`am start -W`); process
running, no crash or app error in logcat after start; 302 MB PSS at the home screen.

Earlier session (same branch before this pass, device, owner-driven): AR with RTK FIX over external TCP, six
terrain anchors resolved, two linked 1 m models and the test cube placed at true scale, model move, AR exit /
re-entry, model viewer overlays — no crash, no ANR. No georeferenced model was available, so the following are
**outstanding** and form the owner's checklist:

1. Import an ordinary GLB, a georeferenced (legacy convention) GLB, a textured photogrammetry GLB, a previously
   prepared GLB, and a GLB with explicit embedded metadata. Expect: import completes; georeferenced → bundle with
   source + `prepared.glb` + `preparation.json`; explicit metadata → retained (`georeference.json`), not treated as
   legacy WGS84, not placed; thumbnail and details available.
2. Viewer: orbit, portrait / landscape, bounding box / axes / grid overlays, origin offsets, scale, thumbnail framing.
3. AR: anchoring, default placement and per-point overrides, scale / yaw / pitch / roll, E / N / U move, preview vs
   renderer, visibility.
4. AR selection: two overlapping models (one small ≤ 4 MB GLB = exact BVH pick, one larger = bounding-box pick), tap
   the front one, the back one, screen edges, empty sky (miss); remove / replace a model; repeat. Selection uses the
   mesh for indexed models and the world bounding box for the others: a hollow or irregular non-indexed foreground
   model can still be selected through its empty space (approximate picking is not rendered occlusion).
5. Rotate the screen during an import: the staged bundle must disappear (log: "Model import cancelled before
   naming"); cancel the Add dialog: the bundle is removed.
6. Record (logcat MODEL lines): import / preparation duration, `renderBytes / sourceBytes / preparedBytes /
   bundleBytes`, memory (`dumpsys meminfo app.surrealar`) in AR with models loaded.

## 10. Remaining risks

| Risk | Class | Merge blocker? |
|---|---|---|
| Georeferenced import, prepared-model rendering and mixed indexed / approximate AR picking not yet exercised on the tablet (owner has no georeferenced test model yet) | Medium | No — recommended before merge |
| App `CoordinateBackup` parses a user-selected backup file with unbounded org.json recursion (outside geokit-models; deeply nested file could crash the import) | Medium | No — deferred, small follow-up |
| Normal-convention inference is heuristic (see §6) | Medium | No — documented; explicit field recommended |
| Total bundle storage policy undecided; prepared bundles ≈ 2 × source | Low | No |
| Cancellation / insert-failure cleanup verified by source review only | Low | No |
| Instrumented tests compiled, not executed (would uninstall the app and erase field data on the only tablet) | Low | No |
| Symbolic-link sweep test skipped on this Windows machine (runs on Linux CI) | Low | No |
| Field accuracy against survey control | — | Out of scope; still outstanding |

## 11. Recommendation

**Ready to merge after physical-device smoke testing.** Every executed check passes: 1,797 library tests and
29 consumer tests, 2,265 app unit tests, ABI, publish, dokka, lint (0 errors), APK and instrumented-test
compilation, with 0 failures. This pass found and fixed 14 defects, four of them High (JSON stack exhaustion at eight entry
points, a bypassable depth guard, prepared placement checked against the wrong frame, metric normals accepted
on slopes < 45°), each with regression tests reproduced before the fix. Georeferencing fuzzing (10,812 + 6,000
cases) found no crash, hang, source modification or unsafe fallback after the fixes. Independent numerical results
are identical to the previous report. What keeps this from "ready to merge" is unexercised device behaviour for the
paths this branch changes: georeferenced import and prepared rendering, and mixed exact / approximate AR picking
(§9 items 1, 4, 5). No merge blocker exists in code. Nothing here establishes field accuracy.
