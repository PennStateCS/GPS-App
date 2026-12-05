# GeoKit Phase 3–6 foundations (PR #51): local final verification

Local (on-device-class desktop) verification of branch `feature/geokit-phase3-6-foundations` (draft PR #51), closing the
gaps the cloud sessions could not: Android **release** compilation, Android **runtime-API** compatibility at `minSdk 24`,
the **IFC** specification check (blocked in the cloud by a network proxy), and an independent **projection** cross-check
with a local PROJ. It builds on, and does not repeat, the cloud verification recorded in
[`geokit-phase3-6-foundations-validation.md`](geokit-phase3-6-foundations-validation.md).

"Merge-ready" here means the libraries are correct and tested on the JVM **and** that the new code is compatible with the
Android runtime the app targets. It is **not** field- or device-verified: no Android device or emulator was available, so
nothing ran on ARCore/Filament/a GNSS receiver or on Android Runtime. No survey-grade accuracy is claimed.

## 1. Repository state

| Item | Value |
|---|---|
| Branch | `feature/geokit-phase3-6-foundations` |
| PR | https://github.com/PennStateCS/GPS-App/pull/51 (draft, not merged) |
| `main` at review | `ef1a458c` (PR #50). `main` had **not** advanced; the branch is cleanly mergeable on it (`MERGEABLE`, `CLEAN`). |
| Branch HEAD at start | `6992aa1b` (matches the handoff) — 36 commits, 67 files vs `main` |
| Scope of the branch | **Library only.** `geokit-core` (30 src), `geokit-models` (25 src), `geokit-ar` (3 src), regenerated `.api` dumps, docs. **No `app/` changes**, so no off-limits app system (NMEA/GNSS math, receiver connection, AR rendering, Room schema, coordinate capture, model import) is touched. |
| Local corrections (this session) | The fixes in §4 are in commit `4ee13fd3`, ahead of `6992aa1b`; this report (docs only) is committed on top. CI runs on push (§9). |

## 2. Local environment

| Item | Value |
|---|---|
| OS | Windows 11 Education, build 26200, x64 |
| Memory | 32 GB |
| JDK | Temurin/OpenJDK 21.0.1 LTS (build runs with `release`/`-Xjdk-release` 17) |
| Gradle | 9.6.0 (wrapper) |
| Android SDK | `C:\Users\jdc308\AppData\Local\Android\Sdk`; `local.properties` has `sdk.dir` + `GOOGLE_MAPS_API_KEY` |
| Android device / emulator | **None attached** (`adb devices` empty) — instrumentation and device smoke tests could not run |
| Python | 3.15.2 |
| PROJ / pyproj | PROJ 9.8.1 / pyproj 3.8.0 (the same toolchain the reference vectors were generated with) |
| NumPy / SciPy | **Not installed** — the independent rigid-solver cross-check used in-repo dual-eigensolver equivalence + exact truth instead |

## 3. Local-only verification

| Check | Command / method | Result | Notes |
|---|---|---|---|
| Library suite + ABI + local publish | `gradlew -p libs test checkKotlinAbi publishAllPublicationsToLocalTestRepository` | ✅ BUILD SUCCESSFUL — 2257 passed, 0 failed, 13 skipped; ABI matches regenerated dumps | reproduces the cloud counts (+4 new tests) on JDK 21/Windows |
| External consumer check | `gradlew -p libs/consumer-check test` | ✅ BUILD SUCCESSFUL — 34 passed | builds against the locally published artifacts |
| App unit / Robolectric | `gradlew :app:testDebugUnitTest` | ✅ BUILD SUCCESSFUL — 2484 run, 0 failed, 4 skipped | |
| Debug APK | `gradlew :app:assembleDebug` | ✅ `app-debug.apk` (71 MB) | |
| **Release compilation** (gap: CI does debug only) | `gradlew :app:compileReleaseKotlin :app:compileReleaseJavaWithJavac` | ✅ BUILD SUCCESSFUL | no production signing credentials used or needed |
| Android lint | `gradlew :app:lintDebug` | ✅ BUILD SUCCESSFUL — 9 warnings above baseline, 0 new (same as pre-edit baseline) | see §5 on lint's coverage of the libraries |
| Instrumentation (`connectedDebugAndroidTest`) | — | **Not run** | no device/emulator available |

## 4. Findings and corrections

Severity: **High** — would crash or give a wrong answer through the normal API. **Medium** — wrong/misleading on valid
but unusual input, or an unsafe implicit contract. **Low** — naming/documentation.

| # | Severity | Component | Finding | Correction | Regression test |
|---|---|---|---|---|---|
| 1 | **High** | `survey/Fresnel` (core) | The clothoid/Fresnel code called `java.lang.Math.fma`, which exists on Android **only from API 30**. At `minSdk 24` it throws `NoSuchMethodError` on API 24–29 devices when a spiral is evaluated. Compiles clean on the desktop JVM; core-library desugaring does **not** cover `java.lang.Math`. | Replaced with a Dekker two-product (Veltkamp split) that computes the exact square-rounding error without a hardware FMA, bit-identical to `Math.fma(a,a,-a·a)`. | `FresnelSquareErrorTest` (equals `Math.fma` to the bit over 200k values; reconstructs the exact product). Existing `FresnelSpiralTest` unchanged and still passing. |
| 2 | Medium | `georef/FrameCompatibility` (core) | The epoch `MATCH` branch (`dt ≤ EPOCH_MATCH_YEARS`) short-circuited **before** the `bound ≤ tolerance` check, so for an unusually small tolerance two epochs ~9 h apart were reported compatible even though their motion exceeded tolerance. | `MATCH` now also requires `bound ≤ tolerance`, so `MATCH ⟹ within tolerance`; sub-tolerance motion falls through to `DIFFERS_BEYOND_TOLERANCE`. No change at ordinary tolerances. | `GeoreferenceFailSafeTest.epochMatchWindowStillRespectsAnUnusuallySmallTolerance` |
| 3 | Medium → doc | `georef/FrameCompatibility` (core) | `MAX_SITE_SPEED_M_PER_YEAR = 0.1` was documented as a **guaranteed** physical bound ("the fastest site motion in any frame", "at most 0.1·Δt m"). Episodic displacement — coseismic offsets, rapid subsidence/uplift, landslides — exceeds it by orders of magnitude. | Reworded as an **assumed steady-motion allowance**, not a guarantee, with the exclusions named; renamed `ASSUMED_SITE_SPEED_M_PER_YEAR` so the name no longer implies a hard maximum. `.api` regenerated. Not made caller-configurable (left as documented future work to avoid feature creep). | Covered by the existing epoch-severity tests (value unchanged); doc/semantics. |
| 4 | Medium → doc | `georef/GeoreferenceValidation` (core) | The single-affine distortion bound is measured over the `modelExtent` passed to `validate`, but `placementPipeline(embedded=…)` applies the embedded/model-file transform **after** validation. An embedded transform that enlarges or shifts the model past the validated extent is not covered — an implicit, misusable contract. | Made the contract explicit on both `modelExtent` and `embedded`: the extent must be the one the georeferencing consumes (post-embedded), and the bound does not apply if `embedded` moves the model past it; re-validate. | `GeoreferenceFailSafeTest.embeddedTransformOutsideTheValidatedExtentNeedsRevalidation` (pipeline still composes as affine∘embedded — conversions applied once — but the enlarged extent no longer keeps the small bound). |
| 5 | Low | `georef/IfcGeoreferencing` (core) | The KDoc stated `H = OrthogonalHeight + z` (height unscaled) and that "the IFC specification text was not consulted". | Corrected to the verified spec form `H = OrthogonalHeight + Scale·z` (Scale is a unit conversion applied to x, y **and** z); recorded that the implementation is spec-consistent and that `IfcMapConversionScaled` is deliberately unsupported. See §6. | `IfcGeoreferencingTest.matchesTheIfcEquationsForUnitConversion` strengthened to assert the spec `H` positively. |

No existing test was weakened and no numerical tolerance was loosened.

## 5. Android runtime-API compatibility (§6)

Every `java.*` import in the 29 changed library source files is `java.math.BigDecimal` / `java.math.RoundingMode`, both
present since Android API 1 and used only with API-1 methods (`setScale(RoundingMode)`, `stripTrailingZeros`,
`toPlainString`, arithmetic — no `BigDecimal.sqrt`, which is API 31). No `java.time`, `java.nio.file`, `java.util.stream`,
concurrency, reflection, or serialization anywhere in the new code.

`java.lang.Math`/`StrictMath` usage: `PI`, `toDegrees`, `toRadians` (API 1), `scalb` (API 9), `multiplyExact` (API 24) —
all safe at `minSdk 24` — and **`fma` (API 30)**, the one incompatibility, now fixed (finding 1).

**Lint blind spot (recommendation, non-blocking):** `:app:lintDebug` does not analyze the `includeBuild` geokit libraries
— the lint report contains no `geokit` path and no `NewApi` entry for `Math.fma`. So CI's lint could **not** have caught
this; the `Math.fma` crash would have shipped. Recommend guarding library new-API usage (run Android lint against the
libraries, or add a bytecode API-level scan to the `geokit-jvm-smoke` architecture guard). Not implemented here to avoid
introducing a new system during a verification pass.

## 6. External specification verification

| Spec | Version / source (accessed 2026-12-04) | Finding | Correction |
|---|---|---|---|
| IFC `IfcMapConversion` | buildingSMART **IFC4 ADD2 TC1** (released): `…/IFC/RELEASE/IFC4/ADD2_TC1/HTML/schema/ifcrepresentationresource/lexical/ifcmapconversion.htm` (HTTP 200); and IFC4.3 **working-draft** pages (`standards.buildingsmart.org/IFC/DEV/IFC4_3/…`, reached via redirect from the `ifc43-docs` RELEASE URLs) for the explicit equations and `IfcMapConversionScaled`. | Scale is a **units conversion** applied equally to x, y, z (released IFC4 text: "the length unit for the 3 axes … not identical with … this project"); Eastings/Northings/OrthogonalHeight are in the **map** unit; θ = atan2(XAxisOrdinate, XAxisAbscissa). GeoKit's numeric result matches (`H = OrthogonalHeight + Scale·z`, via the project→metre unit step); the KDoc misstated the z term and claimed the spec was unread. `IfcMapConversionScaled` (axis-dependent FactorX/Y/Z) is anisotropic and cannot be represented by `ProjectedGrid`'s single horizontal scale; equal factors reduce to the common Scale. | KDoc corrected; `IfcMapConversionScaled` documented as unsupported; test asserts spec `H`. GeoKit's safety deviation (reject an omitted Scale with differing units rather than apply the literal 1.0 default) retained and documented. |
| GeoJSON | **RFC 7946** (§3.1.1 position order, §3.1.6 right-hand rule, §5.2 bbox) — reviewed at code level | `GeoJsonWriter` is correct: `[lon, lat]` order; exterior rings CCW / holes CW enforced on **rounded** coordinates; rings/lines that collapse under rounding refused; collection bbox is the smallest longitude interval with west > east across the antimeridian. Matches the cloud's corrections. | None needed. |
| LandXML (TIN, units) | LandXML 1.x conventions — reviewed at code level (full schema not re-fetched; IFC was the prioritized blocker) | `LandXmlSurface` reads `P` as **"N E Z"** and swaps to (east, north, elev) — the classic ordering trap handled correctly; unit conversion applied once; faces re-oriented CCW with manifold/fold validation. `foot` (international) and `USSurveyFoot` are distinguished; unknown units rejected. | None needed. |
| SPCS83 projection | **PROJ 9.8.1 / pyproj 3.8.0** (local), EPSG foot CRS definitions | The committed `spcs83_feet_vectors.csv` reproduces under the local PROJ to ≤ 5×10⁻⁷ ft (the file's write precision), Pennsylvania North (EPSG:6563) rows to ~1×10⁻⁷ ft. With the passing `SpcsFeetReferenceTest` (geokit ÷ foot ≡ reference to ≤ 1 mm over 936 points / 104 zones), this confirms **geokit ≡ PROJ** here, PA included. | None needed. |

## 7. Mathematical / API spot-checks (§9–§12)

- **Fail-safe placement (§9):** confirmed from source and `GeoreferenceFailSafeTest` — any ERROR makes `plan` `Blocked`,
  `executablePlan` and `placementPipeline()` null, with the unvalidated calculation kept only as `diagnosticPlan`. Frame
  and epoch comparisons are typed (`FrameCompatibility`), labels resolved without guessing, ensembles flagged.
- **Shared tolerance budget (§10):** reviewed. The epoch motion bound, the ensemble accuracy and the extent-distortion
  error are each reported as a **separate** issue; the API makes no single "total within tolerance" claim, so it does not
  represent several contributions as collectively guaranteed. Documented; no code change.
- **Embedded transform & extent (§11):** finding 4 — contract made explicit; units, axes and grid→ENU are each applied
  exactly once (pinned by `pipelineFromPlanMatchesTheExactMapWithFeetAndNonTrivialAxes` and the new embedded test).
- **Rigid solver & covariance (§12):** `AbsoluteOrientation` (core) and `RigidCalibration` (ar) use different
  eigensolvers and are held to the same optimum and to exact truth (incl. the near-collinear case) by
  `RigidSolverEquivalenceTest`. An independent NumPy/SciPy cross-check was not possible (not installed); the dual-solver +
  exact-truth coverage stands in. Similarity-registration covariance remains **deferred** (not implemented, per decision).

## 8. Performance and resource limits (§17–§19)

Local synthetic spatial-index benchmark (`SyntheticSpatialBenchmark`, `GEOKIT_SYNTHETIC_BENCH=1`), JDK 21, 20 CPUs,
**512 MB forked test heap** — a memory-constrained run, not just a desktop maximum:

| Triangles | Index build (ms) | Nearest query, median (µs) | First-hit, median (µs) | Surface compare ×1000 (ms) |
|---:|---:|---:|---:|---:|
| 10,082 | 104 | 22.2 | 7.5 | 94.2 |
| 100,352 | 81 | 17.7 | 4.3 | 20.4 |
| 1,002,528 | 406 | 21.5 | 6.0 | 24.4 |

A ~1 M-triangle mesh indexes in ~0.4 s and answers nearest/first-hit queries in ~6–22 µs within a 512 MB heap, with no
OutOfMemoryError and no resource-guard trip; the first row's higher compare time is JIT warm-up. The Samsung tablet target
has far more than 512 MB, so these sizes are comfortable in the field.

Resource guards are unit-tested fail-closed before allocation: `MeshTiling` `maxCellVisits` (10⁸), `SurfaceEarthworks`
plan-grid `Long` count (> 10⁸ refused), terrain-grid cap, and corridor offset-beyond-radius — each has a regression test
(cloud §2). A count limit bounds work, not resident memory, but the 1 M-triangle run above shows the live footprint of the
index and comparison stays within 512 MB; estimated primitive storage for 1 M triangles is tens of MB (vertex/index
arrays + BVH nodes). The remaining mesh/terrain/registration benchmarks are **reused** from the cloud run: the local
corrections touched only `Fresnel`, `FrameCompatibility` and documentation, none of which those benchmarks exercise, so
the algorithms are byte-identical (per §17, prior evidence is reused for unchanged code). Timing is not compared across
environments as a regression signal.

## 9. Final regression

Run locally post-edit (JDK 21 / Windows), in order: `gradlew -p libs updateKotlinAbi` → `gradlew -p libs test
checkKotlinAbi publishAllPublicationsToLocalTestRepository` → `gradlew -p libs/consumer-check test` → `gradlew
:app:testDebugUnitTest :app:assembleDebug :app:compileReleaseKotlin :app:compileReleaseJavaWithJavac :app:lintDebug`. All
`BUILD SUCCESSFUL`. Counts read once per module from its JUnit XML (no double counting).

| Suite | Passed | Failed | Skipped | Result |
|---|---:|---:|---:|---|
| geokit-core | 771 | 0 | 1 | ✅ (+4 vs cloud: Fresnel two-square ×2, epoch-match-tolerance, embedded-extent) |
| geokit-ar | 276 | 0 | 0 | ✅ |
| geokit-gnss | 560 | 0 | 4 | ✅ |
| geokit-models | 347 | 0 | 7 | ✅ |
| geokit-receiver-emlid | 267 | 0 | 1 | ✅ |
| geokit-jvm-smoke | 2 | 0 | 0 | ✅ |
| consumer-check | 34 | 0 | 0 | ✅ |
| **Library total** | **2257** | **0** | **13** | ✅ |
| app `testDebugUnitTest` | 2480 | 0 | 4 | ✅ |

ABI: `checkKotlinAbi` passes against the regenerated dumps; the only `.api` change is the `MAX_SITE_SPEED_M_PER_YEAR` →
`ASSUMED_SITE_SPEED_M_PER_YEAR` rename (the new private/internal Fresnel members are correctly not in the public ABI).
Local publication and the external consumer check succeed. Debug APK built; release Kotlin + Java compilation succeed; no
new lint findings. The 13 library skips and 4 app skips are the pre-existing opt-in benchmarks and placeholders, unchanged
by this branch.

### 9.1 CI

A file cannot record the CI result of the commit that contains it. CI will run on push; its result on the final HEAD is
the one outstanding automated gate before merge. No local production change was made outside the libraries and docs.

## 10. Remaining limitations

1. **Merge blockers:** none identified.
2. **Not verified on Android Runtime / device:** no emulator or device was available, so instrumentation and app smoke
   tests did not run. The new library APIs are not yet adopted by the app, so launching the app would not exercise them.
   Source review + release compilation + the runtime-API audit (§5) establish compatibility for a **library-only** merge.
3. **External specs:** IFC verified against the released IFC4 ADD2 TC1 text and IFC4.3 working-draft (the Scaled subtype
   and explicit equations are from the working draft, labelled as such). The full released IFC4.3 and LandXML schemas
   were not re-fetched.
4. **Deferred by decision:** similarity-registration covariance; frame/velocity transformations between frames;
   antimeridian segment splitting; a guaranteed (non-sampled) single-affine error bound.
5. **Independent numerical tooling:** NumPy/SciPy unavailable locally.

## 11. Determination

**Merge-ready with documented non-blocking limitations**, once CI is green on the pushed HEAD (§9.1).

Basis. The branch is library-only and cleanly mergeable on current `main`. The full local suite — library tests, ABI
check, local publication, external consumer check, app unit/Robolectric, debug APK, **release compilation** and lint —
passes post-edit (2257 + 2484 tests, 0 failed). The one Android runtime incompatibility that compiled clean but would
crash on API 24–29 (`Math.fma`) is fixed and regression-tested, and the review showed no other new-API usage in the
libraries. IFC map-conversion is verified against the buildingSMART specification and the implementation is consistent
with it; the epoch-motion assumption is corrected (small-tolerance leak) and no longer presented as a physical guarantee;
the embedded-extent contract is made explicit; and the SPCS projection reproduces against a local PROJ, Pennsylvania
included.

The §10 limitations do not affect the correctness of what the libraries provide: no Android device was available (so
instrumentation and device smoke tests were not run, acceptable for a library foundation the app does not yet call);
similarity-registration covariance and inter-frame velocity transforms are deferred by decision; the full released IFC4.3
and LandXML schemas were not re-fetched (the released IFC4 text and the IFC4.3 working draft were). Final integration into
`main` remains the maintainer's decision.
