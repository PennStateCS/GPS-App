# Verification report — `feature/ar-model-interaction`

| | |
|---|---|
| Branch | `feature/ar-model-interaction` |
| Starting commit | `3936cbbb` ("Add wrapped geographic bounds and guard GeoKit ownership with consumer tests") |
| Merge base with `origin/main` | `ff64e8e8` |
| Branch scope vs merge base | 109 commits, 110 files, +2404 / −655 |
| Host | Windows 11, JDK 21.0.1, Gradle 9.6.0, AGP 9.5.1, Kotlin 2.4.21 |
| Device | Samsung SM_X940 (Galaxy Tab S10), physically attached |
| Not available | GNSS receiver, RTK corrections, surveyed control points |

`origin/main` has **not** advanced past the merge base: `git merge-base HEAD origin/main` equals
`origin/main`'s own HEAD, and `git rev-list --count HEAD..origin/main` is 0. The branch contains all of
main, linearly, with no merge commits, so there is no integration conflict to resolve. Nothing was merged
into `main` and `main` was not merged into this branch.

## 1. Baseline condition at `3936cbbb`

The branch compiled and produced an APK while **51 of its tests failed**. This is recorded because it is
the central fact about the branch's starting condition, and because `:app:assembleDebug` passing is
exactly the signal that would have made it look healthy.

| Gate | Command | Baseline | Final |
|---|---|---|---|
| geokit libraries | `gradlew -p libs test` | **FAIL** — 4 failed (gnss), 3 failed (emlid) | **PASS** — 1854 run, 0 failed, 5 skipped |
| Public ABI | `gradlew -p libs checkKotlinAbi` | **FAIL** — `:geokit-ar`, exit 1 | **PASS** |
| Local publish | `publishAllPublicationsToLocalTestRepository` | PASS | PASS |
| Standalone consumer | `gradlew -p libs/consumer-check test` | PASS | PASS |
| App unit tests | `gradlew :app:testDebugUnitTest` | **FAIL** — 2362 run, **44 failed** | **PASS** — 2362 run, 0 failed, 2 skipped |
| Debug APK | `gradlew :app:assembleDebug` | PASS | PASS |
| Android lint | `gradlew :app:lintDebug` | not run at baseline | **PASS** |

**4216 tests run, 0 failures.** Every suite was executed on this host; no result below is inferred.
Both runs were serial — the one concurrent attempt produced a build-cache lock failure (§8).

The golden fixtures under `libs/geokit-gnss/src/test/resources` and
`libs/geokit-receiver-emlid/src/test/resources` are **unmodified** (`git status` on both trees is empty),
so `NmeaFixtureGoldenTest` and `EmlidNmeaGoldenTest` now pass against the hashes committed before this
branch. That is the independent evidence that fused NMEA output is byte-identical apart from provenance.

Five of the six failing test classes were **pre-existing and unchanged on the branch** (verified with
`git diff --quiet <merge-base>..HEAD -- <path>` per file), so the branch regressed them rather than
inheriting the failures.

## 2. Defects fixed

### F-1 (P1) — org.json in a pure-JVM domain path broke the entire capture suite — 38 tests

`app/src/main/java/app/surrealar/domain/model/MeasurementSummaryCodec.kt:9-14` built its JSON with a
fluent `JSONObject().put(...).put(...)` chain. `app/build.gradle.kts:149` sets
`unitTests.isReturnDefaultValues = true`, and `app/build.gradle.kts:178-181` excludes `org.json:json`
from **every** app configuration including tests, so pure-JVM unit tests see the mockable `android.jar`
stub, whose `put` returns `null`. The second `.put` therefore threw
`NullPointerException: ... because the return value of "org.json.JSONObject.put(String, int)" is null`.

`CoordinateFactory.kt:205` calls `MeasurementSummaryCodec::encode` on every capture save, so the NPE
propagated through `CaptureCoordinateUseCase` → `CaptureViewModel.save` into
`CaptureViewModelJvmTest` (10), `CaptureReferenceAcknowledgmentJvmTest` (9), `CaptureTiltRulesJvmTest` (9),
`CaptureReceiverDatumJvmTest` (4), `CaptureFeedDatumIntegrationTest` (2), `CaptureReceiverSwitchJvmTest` (1)
and `MeasurementSummaryCodecTest` (2).

On a real device `put` returns `this`, so this was never a field bug — but it made the whole capture
workflow unverifiable, which is worse than a visible failure.

**Fix.** `testImplementation(libs.android.json)` for the app module — the repo's own documented pattern
(`libs/geokit-models/build.gradle.kts:27`, `libs/geokit-receiver-emlid/build.gradle.kts:35`: "compile and
test against Android's own org.json API … same API and behaviour as the device"). `org.json:json` stays
excluded; `com.vaadin.external.google:android-json` is a different coordinate and was already in the
version catalogue. Separately, `encode` was rewritten to statement-style `put` calls matching
`CoordinateBackup.kt:78-81`, so the hazard cannot recur; key insertion order is unchanged, so encoded
bytes are identical.

### F-2 (P1) — an architecture guard that could never fail

`app/src/test/java/app/surrealar/architecture/ArchitectureGuardTest.kt:239` wrote its pattern as
`Regex("""\\b(?:class|object)\\s+(?:MeshSnapping|…)\\b""")`. Kotlin raw strings perform no escape
processing, so the regex engine received `\\b` — an escaped backslash followed by `b` — and required a
literal backslash in the scanned source. Every sibling rule in the same file (`:101`, `:174`, `:230`) uses
single backslashes.

Verified from the **committed object**, not the working tree:
`git show HEAD:…/ArchitectureGuardTest.kt | grep` returns `"""\\b(?:class|object)\\s+…`. Compiling the
as-committed pattern matches 0 of the real declaration forms; the corrected pattern matches all of them.

Consequence: `libs/ARCHITECTURE.md:234` claims "app-side guards also prevent reintroducing selected
extracted implementations". They did not. Any of the seven extracted algorithms could be pasted back
into the app with CI green.

**Fix.** Single-backslash escapes. The corrected rule finds 0 violations in `app/src/main/java` today, so
it now passes honestly rather than vacuously.

### F-3 (P1) — the one schema version the field tablet starts from was never tested

`app/src/test/java/app/surrealar/data/local/db/MigrationsRobolectricTest.kt:95` looped `for (v in 3..13)`
and was not widened when the chain gained v15. No test ever created a database at the **v14** schema —
the exact version on the tablet holding real survey data.

**Fix.** `for (v in 3..14)`.

The migration itself is correct: `AppDatabase.kt` `version = 15`, `MIGRATION_14_15` registered, and
`Migrations.kt:205-209` is a single `ALTER TABLE coordinates ADD COLUMN measurementSummaryJson TEXT` —
additive, nullable, no default, no table rebuild, no back-fill. A v14 database upgrades without data loss.

### F-4 (P2) — Room schema 15 was never committed

`app/schemas/.../{3..14}.json` are tracked and `app/schemas` is not gitignored, but `15.json` existed only
as build output. **Fix.** Committed the generated schema (version 15, adds `measurementSummaryJson` to
`coordinates`) and added the missing `// v15:` line to the version history in `AppDatabase.kt`.

### F-5 (P1) — CI never ran the public-ABI guard, so the dumps had rotted

`libs/build.gradle.kts:54` wires `tasks.named("check") { dependsOn("checkKotlinAbi") }`, but
`.github/workflows/ci.yml` ran `./gradlew -p libs test jacocoTestReport`. `test` does not trigger `check`,
so the guard never executed in CI. Confirmed by execution, not inference: `gradlew -p libs checkKotlinAbi`
exits 1 with `:geokit-ar:checkKotlinAbi FAILED`.

Approximately 20 public declarations added on this branch were absent from the committed dumps, including
all of `ar/calibration/{PrecisionAlignment, RegistrationComposition, RegistrationAssessment,
RegistrationQuality, ResidualComparison, ModelSurveyTransform}`, `ar/model/PlacementInspection`,
`ellipsoid/{GeographicBounds, WrappedGeographicBounds}`, `HeadingMath.angularDistanceDeg`,
`models/spatial/MeshSnapping`, and the new gnss capture/accuracy/provenance types.

**Fix.** `ci.yml`'s libraries job now runs `test jacocoTestReport checkKotlinAbi`, with a comment recording
why the task must be named explicitly. Dumps regenerated with `updateKotlinAbi`.

### F-6 (P2) — a public value type with no value equality, used in a staleness check

`CalibrationPoint` (`libs/geokit-ar/.../ControlPointCalibration.kt:17`) was a plain `class` of three
`Double`s with no `equals`/`hashCode`. `ControlPointCorrespondenceManager.Pairing` is a `data class`
holding one, so `Pairing` equality fell through to identity — and
`RegistrationPreview.isCurrent`/`verify` compare control sets with `manager.snapshot() == pairs` to decide
whether a registration preview is still valid. That comparison was therefore by reference.

It is latent rather than live today, because `snapshot()` returns the same `Pairing` instances while the
map is untouched. It fails the moment any code rebuilds a `CalibrationPoint` with identical numbers.
The branch's own new test `explicitReplacementCannotDuplicateAnotherTarget` exposed it.

**Fix.** `CalibrationPoint` is now a `data class`. Nothing depends on its `toString`.

### F-7 — two test updates for intended changes (not weakening)

- **Readiness wording.** `ModelReadinessEvaluator.kt:227` now reads "(50% of its height is below the
  point)" instead of "(50% of the model is underground)", and the computation moved to the extracted
  `PlacementInspection.belowReferenceHeightPercent`. The new wording is more accurate: it is a height
  fraction, not a statement about the whole model. Four stale expectations updated; the numeric formula is
  unchanged and still asserted.
- **Coincident-target geometry.** `RegistrationCalculationTest.shortOrCoincidentGeometryRejectsHeadingButNotTranslation`
  built two controls with byte-identical targets, which the branch's new 1 mm duplicate rule
  (`ControlPointCorrespondenceManager.add`) now refuses, so the scenario was unreachable through `add()`.
  Targets are now 6 mm apart — above the 1 mm floor, far below `MIN_HEADING_RADIUS_M` (0.10 m) — so the
  target frame still has no observable heading geometry and the test's intent is preserved exactly.

No tolerance was changed anywhere, and no exception was caught and discarded to make a test pass.

## 3. NMEA measurement provenance (owner-approved behaviour change)

`NmeaFuser.kt:683-691` now attaches a non-null `FixProvenance` to every fused fix and stamps the origin of
each measurement the sentence supplied. Previously provenance was null unless an arrival time or
connection generation was passed in. The owner confirmed this is intended; the fusion logic was **not**
reverted.

**Why it broke seven tests.** `Fix` is a data class, so `toString()` changed. The replay goldens
deliberately exclude provenance, but they did it by stripping the *literal* text `", provenance=null)"`
(`NmeaFixtureGoldenTest.kt:82`). Once stamping became unconditional that suffix never matched:
normalisation silently stopped, the whole provenance object entered the SHA-256, and a stray `)` was
appended. The fix counts (898 / 885 / 181) and the GSV and sky hashes were identical throughout, which
already indicated the fusion numerics were untouched.

**Independent confirmation that fusion output is unchanged.** The normalisation now matches the
`provenance=` property **by name** (`provenance` is the last property of `Fix`, so everything from its name
onward is that field). The committed golden fixtures were **not regenerated**. Their continued agreement is
therefore evidence, not assumption: every other byte of fused output — fix count, per-fix field values,
GSV, sky snapshots, timing stats — still hashes to the value recorded before this branch.

**Contract documented.** `Fix.provenance`'s KDoc now states that `null` means nothing was recorded, that a
non-null provenance is **not** a claim the reference frame is known, and that every field stays
independently nullable, so a consumer must test the field it needs rather than the presence of the object.
Recorded in `libs/CHANGELOG.md` under Unreleased.

**New tests.** `NmeaFuserMeasurementProvenanceTest` covers absent link metadata, preservation of supplied
arrival time and connection generation, stamping only the fields a sentence actually supplies (asserted as
a biconditional, so it fails both on a fabricated tag and on a dropped one), and that no datum, epoch or
transformation is invented. `NmeaFuserProvenanceTest`'s contract test was rewritten to pin what must still
be absent — link metadata the fuser was never given.

### Downstream consumers do not over-read a non-null provenance — verified

All 11 reads of `.provenance` in `app/src/main` and `libs/*/src/main` go through a specific field with
`?.`; **none** tests the object's presence as a proxy for "known":

| Site | Reads | Still correct |
|---|---|---|
| `ReceiverFeedDatum.kt:40` | `?.takeIf { it.normalized }?.sourceDatum` | yes — gates on `normalized`, which is `outputDatum != null` and still false for fused fixes |
| `ReceiverTiltMonitor.kt:152,156` | `?.arrivalMonotonicMs` | yes — the field stays null when not supplied, so the same branch is taken |
| `ObservationSession.kt:269` | `?.measurements` | yes |
| `FixDatum.kt:48` | `?.normalized != true` | yes — null-safe |
| `InternalFixEnrichment.kt:17-18` | `?.outputDatum`, `?.sourceDatum` | yes |
| `TcpNmeaSource.kt:113`, `EmlidTiltAssociator.kt:75,143` | `?.arrivalMonotonicMs` | yes |

### Open defect found during this check: accuracy provenance IS fabricated

`NmeaFuser.kt:632-636` computes `val hAccM = gstH ?: acc?.hAccM` and
`val vAccM = gst?.stdDevAlt ?: acc?.vAccM`, where the fallback is — per the code's own comment on line
632 — "Location (internal source) or estimated from DOP × UERE". Lines 686-690 then stamp both as
`MeasurementOrigin.NMEA`.

So an accuracy that was *estimated* is recorded as receiver-reported NMEA provenance.
`MeasurementProvenance`'s KDoc warns "never infer that a missing tag means NMEA"; the converse now fails
too. The height fields are correct — they come straight from the GGA — which is why the new tests assert
the biconditional for heights only and explicitly do not pin accuracy tagging, since doing so would cement
the defect.

This was **not fixed**: it is fusion logic, which the project places off-limits without scoped approval,
and the right replacement constant (`PLATFORM`, `DERIVED_MIXED` or `UNKNOWN` — the enum already has all
three) is a policy choice, not a mechanical one.

**Proposed fix.** Tag from the source actually used, not from the resulting value:
`horizontalAccuracy = hAccM?.let { if (gstH != null) NMEA else <owner's constant> }`, and likewise for
`vAccM` against `gst?.stdDevAlt`. **Effort** ~1 hour plus the constant decision. **Regression test
required:** feed GGA+GST and assert both accuracy origins are `NMEA`; feed a GGA with no GST while a DOP
estimate is available and assert the origins are **not** `NMEA` — the test that would have caught this.

## 4. Public ABI review (item 6)

Regenerating the dumps records the change; it does not make it compatible. Both incompatible changes are
**additions of a parameter to a published Kotlin `data class`**, which rewrites the JVM constructor
descriptor, `copy`, `copy$default` and the `componentN` count:

| Type | Change | Why binary-incompatible |
|---|---|---|
| `FixProvenance` | gained `measurements: MeasurementProvenance? = null` (7th) | `<init>` 6→7 args; `copy`/`copy$default` descriptors change; `component7` added |
| `CaptureResult` | gained `measurementSummary: CaptureMeasurementSummary?` (30th) | `<init>` 29→30 args; same for `copy`; `component30` added |

A pre-compiled caller of the old 6-arg `FixProvenance` constructor would fail with `NoSuchMethodError`.
Kotlin **source** compatibility is preserved, because both new parameters have defaults.

**Can compatibility reasonably be preserved?** It could be, by adding secondary constructors at the old
arity — but `copy()` would still change, so the preservation would be partial, and it would leave permanent
API cruft.

**Assessment: do not preserve; declare instead.** There is no deployed binary consumer to break:

- `libs/CHANGELOG.md:3-4` states the modules are a developer preview with "no API stability promise before
  1.0", and `GEOKIT_VERSION` is `0.1.0-SNAPSHOT`.
- Publishing is local-only, to `libs/build/local-repo`, and `libs/README.md` forbids external publishing
  without approval.
- The only consumers are the app (an `includeBuild` source dependency, recompiled every build) and
  `libs/consumer-check`, which republishes from current source on every run. Neither can hold a stale
  binary.

Both changes are now recorded in `libs/CHANGELOG.md` with the incompatibility stated explicitly, which is
what the committed ABI dumps plus the now-enforced `checkKotlinAbi` exist to surface. `CalibrationPoint`
becoming a `data class` (F-6) only *adds* members and so is binary-compatible; it does change `equals`
semantics from identity to value, which is the point of the fix and is recorded here.

## 5. Deferred findings — actionable, with effort and test requirements (item 8)

Both are documented rather than fixed. Neither has a defensible threshold that this stabilisation pass
could choose without inventing one.

### DF-1 (P2) — a model scale error can pass acceptance and then grow without bound

**Where.** `libs/geokit-ar/.../calibration/RegistrationAssessment.kt:36-37` computes `source` and `target`
`ControlGeometry`, each carrying `rmsRadiusM`. Lines 48-65 build eight warnings. **None compares the two
radii**, and `RegistrationQuality.Criteria` has no scale tolerance.

**Why it matters.** The fit is deliberately scale-preserving (`ControlPointCalibration`: "No scale, tilt or
datum fitting"), so a mis-scaled model produces residuals that grow *linearly* with distance from the
weighted centroid while staying small inside the control hull. Closed form, confirmed numerically:
`fit 3D RMS = R·k/(1+k)` for controls on a circle of radius `R` with scale error `k`.

| Control radius | Scale error | Fit 3D RMS | Error at 2R |
|---|---|---|---|
| 100 m | 1000 ppm | **0.0999 m** — passes the 0.10 m default | 0.1998 m |
| 50 m | 2000 ppm | 0.0998 m — passes | 0.1996 m |
| 200 m | 500 ppm | 0.0500 m — passes comfortably | 0.0999 m |

A survey-grid scale factor left in, a CAD export at 1:1.001, or a legacy auto-normalised GLB therefore
registers cleanly and then mis-positions geometry by ~0.2 m at 200 m and ~1 m at 1 km, with no warning in
the dialog, the archive or the history record. Gross unit errors are safe: feet-as-metres (k = 2.2808) on a
50 m network gives 34.76 m RMS and is rejected by any limit.

**Proposed solution.** Compare the two already-computed radii and report the discrepancy in ppm as an
assessment warning. For enforcement, add a `maxScaleRatioDeviation` field to
`RegistrationQuality.Criteria`, surfaced in `RegistrationCriteriaStore` alongside the existing limits.

**The threshold is an owner decision and is deliberately not proposed here.** It must come from what real
site models carry — which needs field data, not a round number.

**Effort.** Warning only: ~1 hour (one `buildList` entry, one library test, one string). With an enforceable
criterion: ~4-6 hours, because `Criteria` gains a field, which touches the SharedPreferences round-trip in
`RegistrationCriteriaStore` (all-or-nothing load), the criteria dialog, the archive JSON, and the ABI dump.

**Regression tests required.** Fit controls at source `(±100,0,0),(0,±100,0)` with target = source / 1.001
exactly: assert `headingDeg == 0.0 ± 1e-9`, translation ≈ 0, `fitResiduals.spatialRmsM ==
0.0999000999000999 ± 1e-12` (the closed form), `sourceGeometry.rmsRadiusM / targetGeometry.rmsRadiusM ==
1.001 ± 1e-12`, and — the point of the test — that a check control at `(200,0,0)` → `(199.8001998,0,0)`
yields `maxSpatialM == 0.1998 ± 1e-12`, which **also** passes the 0.20 m default. Second case `R = 50,
k = 2e-3` → RMS `0.0998003992015968`. Once DF-1 lands, assert the warning is present.

### DF-2 (P1) — the on-demand geometry reservation consumes the whole budget, evicting every other model's pick index

**Where.** `ArFilamentRenderer.kt:256-261` reserves `GeometryIndexBudget.estimate(limits.first,
limits.second)` and calls `admitGeometry(key, reservation, allowEviction = true)`, with
`GeometryIndexBudget.kt:6,10,14-21`.

**Why it matters.** `limits(capacity)` is *defined* to consume the whole capacity, so
`estimate(limits(capacity)) ≈ capacity` by construction. Measured headroom:

| Heap | Capacity | Headroom left for all other indexes |
|---|---|---|
| 128 MiB | 16 777 216 B | **96 B** |
| 192 MiB | 25 165 824 B | **96 B** |
| 256 MiB | 33 554 432 B | **64 B** |
| 512 MiB | 64 MiB (clamped) | 30 860 288 B |

`AndroidManifest.xml` sets no `android:largeHeap`, so `maxMemory()` is `dalvik.vm.heapgrowthlimit` —
commonly 128-256 MB, i.e. the normal case. In `admitGeometry` the requested key is excluded from `entries`
while `protectedGeometryKey` equals that same key, so nothing is protected and the LRU loop evicts
everything else. The first geometry request in a Move/registration session therefore wipes every other
model's pick index; `captureCorrespondence` then gets `pickDistance(other, ray) == null`, falls back to the
AABB test and returns `POSSIBLE_FOREGROUND` → "Another model may block this surface; hide it or change
viewpoint". On a multi-model site the surveyor cannot capture control points without hiding models one at a
time, and each re-request repeats a ≤32 MiB file read, a SHA-256 and a full BVH rebuild.

A related, separately-measured concern: the branch raised the extraction ceiling from 20 000/30 000 to
200 000/300 000, and `MeshSpatialIndex` allocates ~72 objects per triangle (21 687 229 `triangle()` calls
at 301 088 triangles, 76 % from `key()` being recomputed inside the bounded quickselect). That is
~3.15 GiB of transient allocation for one index, against a budget that prices only the ~18 MiB retained.
**Desktop JVM measurement (Windows 11, HotSpot 21.0.1); not an Android figure**, and the resulting GC or
frame-time impact on a 128-256 MB ART heap is unmeasured.

**Proposed solution.** Size the reservation from the actual file rather than the global ceiling: a GLB of
`n` bytes cannot yield more than `n/12` vertices or `n/6` triangles, so reserve
`estimate(min(limits.first, n/12), min(limits.second, n/6))`. These bounds come from the GLB vertex and
index stride, so they are derived, not invented. Equivalently, reserve with `allowEviction = false` and
allow eviction only on the second, true-cost `admitGeometry`, so other indexes are released only when the
real size demands it. The separate allocation problem is fixed inside `MeshSpatialIndex` with no API
change, by precomputing per-triangle centroid keys and AABBs into primitive `DoubleArray`s before `build()`.

**Effort.** Reservation sizing: ~2-3 hours plus device verification. `MeshSpatialIndex` precomputation:
~4-6 hours, and it must be proven output-identical.

**Regression tests required.** (a) For heaps in {96, 128, 192, 256, 268, 281, 512, 1024} MiB, admitting an
on-demand request must evict **nothing**: `evictionPlan(capacity(heap), reservation, listOf(oneEagerEntry))
== emptyList()`. The existing `GeometryIndexBudgetTest` asserts only `estimate(v,t) <= capacity`, which is
precisely the assertion that hides this. (b) `limits`/`estimate` consistency across a swept capacity range
including {0, 1, MIB−1, MIB, MIB+127, 2·MIB}. (c) For the allocation fix, build over a deterministic
300 000-triangle mesh and assert `getCurrentThreadAllocatedBytes()` growth stays under a fixed budget —
allocation bytes are reproducible on a fixed JVM, unlike wall time — paired with an assertion that
`firstHit` results are byte-identical before and after.

## 6. What the audit cleared

Stated as explicitly as the defects, because these were the highest-risk questions.

- **Independent check points never influence the fitted transform.** Proven structurally: role is a single
  field of `Pairing` in one map, so a reference cannot be both FIT and CHECK; `snapshot()` builds two
  disjoint defensively-copied lists; every estimator in `RegistrationAssessment.calculate` and
  `RegistrationQuality.calculate` receives `fit` only, and `check` appears solely as the second argument of
  `evaluate(fixedTransform, check)`, which does no refitting. One documented nuance: a check point's
  *location* can gate acceptance through the propagated-uncertainty criterion under `enforce = true`, but it
  never touches an estimated parameter.
- **Robust fitting does not pass OLS covariance off as robust uncertainty.** `RegistrationQuality.Robust`
  has no covariance field at all; `RegistrationQuality.kt:98-100` passes `uncertainty = null` with the
  comment "Ordinary least-squares covariance is not valid for a robust M-estimator", which makes `failures`
  add "Conditional uncertainty unavailable" and skip the heading-σ check. The archive writes no
  `uncertainty` key under `robust`. It refuses to report a sigma rather than reporting an invalid one.
- **Predicted-vs-actual residual comparison matches signed vectors by ID.**
  `ResidualComparison.compare` requires unique expected IDs, equal counts and equal ID sets, then compares
  `distanceM` between the two *delta vectors*. A magnitude-only comparison would score expected (3,4,0) vs
  actual (−3,−4,0) as 0.0; this scores 10.0.
- **The solver-to-renderer composition is exact.** Independent Python reference (built from the documented
  conventions, not transcribed): max error **1.296e-11 m** over 20 000 realistic cases, against
  **1509 m** for the naive "add the translation and heading directly" rule. An adversarial sweep to
  3.75e9 m magnitudes gives 2.6e-3 m absolute at 7.2e-13 relative — double cancellation, not formula error.
  A fully hand-derived fixture reproduces the repo's own `deltaMatchesHandDerivedGroundTruth` digit for digit.
- **`WrappedGeographicBounds` is numerically correct.** Agreement with a brute-force
  smallest-enclosing-arc reference on 24 hand cases and 40 000 randomised point sets: 0 width mismatches,
  0 order-invariance mismatches, max |Δwidth| 5.7e-14°; `contains` 0 disagreements over 2.88 M probes.
- **`NmeaStreamStatistics` is bit-identical** to the classifier it replaced over the test corpus, and names
  no vendor sentence.
- **The bounding-box substitution changed no persisted semantics.** `domain.coordinates.BoundingBox` is now
  a typealias to `GeographicBounds` with byte-identical helper bodies and the same field order; it is not in
  any Room column, converter or JSON field. `MapCameraController` builds `LatLngBounds` with named
  properties, so the (south, west, north, east) order is applied correctly.
- **Module boundaries hold.** Zero Android/ARCore/Filament/Room/Hilt imports across all five library
  `src/main` trees; dependency directions and acyclicity verified by import tally and build files; no
  package split between library and app.
- **Background computation operates on immutable snapshots.** Every background path was traced; none can
  reach `ControlPointCorrespondenceManager` or `ModelCoordinateResolution` off the main thread.

## 7. Remaining known issues, not addressed in this pass

Carried forward deliberately. The larger public-API redesigns were deferred with the owner's agreement.

- **Library carries application policy.** `RegistrationQuality.Criteria` holds `enforce`, which no library
  code reads (every reader is app code), plus field-tuned acceptance defaults that `ARCHITECTURE.md` assigns
  to the app. `RegistrationAssessment` has two uncontrollable magic numbers (`spreadRatio < .1`,
  `minimumHeadingRadiusM * 3`) and a hardcoded 128-control leave-one-out cap whose value the app hardcodes
  into a user-visible string.
- **User-facing English strings are produced by the library** (8 + 7 + 3 of them), shown verbatim in dialogs,
  persisted into archives, and asserted on by four tests. Replacing them with structured enums plus an
  app-side mapping table would preserve output byte-for-byte but is a wide change.
- **`GeographicBounds` and `WrappedGeographicBounds` are inconsistent siblings** in the same package added
  in the same commit: unsuffixed vs `Deg`-suffixed field names, getter functions vs vals, no validation vs
  strict `require`, and constructor orders of (lat, lat, lon, lon) vs (lat, lon, lat, lon) — a positional
  mix-up between them is type-clean and silent.
- **`contains` vs `fromPoints` disagree on out-of-range longitude.** `contains` returns `false` for a
  longitude outside [-180, 180] *before* canonicalising, so with W=179/E=−179, `contains(0.0, 181.0)` is
  false although 181° ≡ −179° is inside; `fromPoints` throws for the same input.
- **`PlacementInspection.inspect` accepts non-finite geometry** and returns `Contact.ON_REFERENCE` for
  `bottomM = -Inf`, which `ModelReadinessEvaluator` renders as a green "It sits on the point", and offers
  "Set the vertical offset to NaN m" for a NaN extent. Faithfully preserved from the pre-extraction code, so
  not a regression — but now a library contract.
- **`ObservationSession` averaging admission silently tightened.** `ObservationSession.kt:234` now delegates
  to `CaptureAdmission.rejection`, adding lat/lon validation, a vertical-accuracy-validity gate and a
  finite-altitude requirement. Epochs are dropped inside the session, where nothing counts or reports them,
  bypassing `HeightAdmission`'s `Interrupted`/`Resumed(excludedSoFar)` reporting. A long occupation can now
  finish `TIMEOUT_NO_ACCEPTED_FIXES` with no stated reason.
- **`SolutionQualityClassifier` moved the reported-accuracy boundary** from `>= 0.0` to `> 0`. The single
  differing input is an RTK FIX with a non-estimated hAcc of exactly 0.000, which now reads
  "Fix (unverified)" instead of "High accuracy". The new direction is the safer one, but it is undocumented
  and has no test at the boundary.
- **`withModelLocationProvenance()` discards the UTM snapshot in one of three call sites.**
  `AddCoordinateDialogFragment.kt:873` calls it last, nulling `easting`/`northing`/`utmZone` with nothing to
  restore them, while `CoordinateDetailFragment` and `EditCoordinateDialogFragment` recompute and re-apply.
  The same user action stores two different records depending on where it was started. Not on the capture path.
- **`CoordinateSpatialQueries` drops `crsEpsg IS NULL` rows**, which this branch newly creates
  (`CoordinateProvenance.kt:85`), while every other consumer treats null as WGS84. No production callers today.
- **`appliedRenderSnapshot` is cleared at the top of every choreographer callback** and only restored on a
  successful submit, so whenever Filament declines a frame the registration overlay clears and redraws and
  taps are rejected with "Model frame not ready".
- **The EUS⇄ENU flip exists in a second copy.** `ModelTransform.nudge` performs it inline rather than
  through `ArFrames.enuToAnchor`, in the path `RegistrationComposition.delta` depends on. Correct today;
  a sign change in `ArFrames` would not propagate, and the renderer-residual verification would still pass
  because both sides use the same `nudge`.
- **Criteria enforcement is inverted at the edges.** Untouched criteria default to `enforce = false`
  (advisory) while a *corrupted* store falls back to `enforce = true`. Out of the box, a registration with
  zero check points and metre-level fit RMS can be previewed and applied.
- **No float32 resolution floor is surfaced.** Authored glTF positions are float32, so a model carrying
  absolute projected coordinates (easting ~5e5) has vertices quantised at `ulp(500000f)` = 0.03125 m, while
  the dialog prints model-local XYZ to 6 decimals and the clipboard copy to 9.
- Accuracy provenance fabrication (§3), and the two deferred findings in §5.

## 8. Device verification (Samsung SM_X940, physically attached)

### Verified on the real field database

The tablet's own database was read and found to be in exactly the state F-3 identified as untested:

| | |
|---|---|
| `PRAGMA user_version` | **14** — the version the branch migrates from |
| Data present | 6 `coordinates` rows, 2 `models` rows (real field captures) |
| `coordinates` columns | 62, with **no** `measurementSummaryJson` |

`sqlite3` is not present on the device, so the three database files were copied to the host with
`adb exec-out run-as app.surrealar cat` (read-only; device-side sizes 57344 / 32992 / 32768 match the
host copies byte for byte). That copy is retained as a restorable backup.

`MIGRATION_14_15`'s exact statement was then applied to a copy of that real database, with these results:

- the 62 pre-existing `coordinates` columns hash **identically** before and after (SHA-256 `37ec91c4…`);
- `models` hashes identically (`056a1f84…`);
- row counts preserved (6 and 2);
- the new column is `TEXT`, `notnull = 0`, no default, and **NULL on all 6 existing rows**;
- the resulting 63 columns match the committed `15.json` exactly, in the same **order**.

So the migration is verified against the actual field data, not against a synthetic fixture.

### Verified on the device itself (owner-approved install)

The APK was rebuilt at `bdd1e492`, its signing certificate confirmed against the committed shared debug
keystore (SHA-1 `873ea29eadbf4d8178175eb221500d64327e4076`, an exact match, so the install is an in-place
update), and installed with `adb install -r` in 7.2 s. `firstInstallTime` stayed `2026-11-19 11:17:56`,
confirming an update rather than a reinstall.

**Room ran `MIGRATION_14_15` on the real field database, and the result is byte-for-byte what was
predicted:**

| | Before | After |
|---|---|---|
| `PRAGMA user_version` | 14 | **15** |
| `coordinates` / `models` rows | 6 / 2 | **6 / 2** |
| `coordinates` columns | 62 | **63**, `measurementSummaryJson` present |
| 62 pre-existing columns (SHA-256) | `37ec91c4a8ecb69c` | **identical** |
| `models` (SHA-256) | `056a1f8466fc1bef` | **identical** |
| New column on existing rows | — | **NULL on all 6** |

Both hashes equal the host-side trial's, so Room's migration produced exactly the same bytes as the
hand-applied `ALTER TABLE`. Re-read after a full app run: still v15, still 6 and 2, 62 original columns
still `37ec91c4a8ecb69c` — no drift from the app exercising the schema.

**Runtime.** Two cold starts, 1220 ms and 1279 ms; process alive after each; `TOTAL PSS` 284 764 KB;
**zero** FATAL/AndroidRuntime/ANR lines and no `IllegalStateException`, Room schema-mismatch or downgrade
errors in logcat. These are two single-run observations, not a measured comparison against any other build.

**Operational consequence to be aware of.** `AppDatabase` keeps destructive fallback opt-in (default off),
so the tablet is now on schema 15 and a later v14 build — including current `main` — would **fail to open
this database** rather than downgrade. The tablet is effectively pinned to this branch until it merges. The
pre-migration copy of all three database files is retained on the host and is byte-size-verified against
the device, so this is recoverable.

**What the device did NOT verify.** Only install, migration, cold start and crash-freedom. No registration
or AR workflow was exercised: that needs the GNSS receiver and surveyed control points below.

### Requires hardware this session does not have

Nothing below is verified, claimed or estimated anywhere in this report:

- **An external GNSS receiver (Emlid RS2+/RS4) over TCP/NMEA** — live fusion, correction age, the
  `ObservationSession` admission tightening (§7), tilt/antenna reference handling, and whether the
  accuracy-provenance defect (§3) actually mislabels a real receiver stream.
- **RTK corrections** — fix-quality transitions, the `SolutionQualityClassifier` boundary change at an
  hAcc of exactly 0.000 (§7), and capture admission under real correction interruptions.
- **Surveyed control points** — any statement about *field accuracy*. Everything measured in this report is
  numerical self-consistency or conditional uncertainty; neither is accuracy. DF-1's practical severity
  depends on what scale error real site models carry, which only field data answers.
- **ARCore tracking on site** — anchor pose quality, the EUS axis realisation of a real anchor, drift
  between control capture and registration, DF-2's eviction behaviour at the tablet's actual heap, and the
  frame-decline rate behind the `appliedRenderSnapshot` issue (§7).
- **Tablet performance figures.** The allocation and timing numbers in DF-2 are desktop HotSpot 21 and are
  labelled as such throughout; no Android frame time, GC pause or ANR figure exists in this report.

## 9. Process notes

Two mistakes of mine are recorded because they affected the evidence.

1. **I edited files while the read-only audit agents were still running.** Workstream B read the *repaired*
   `ArchitectureGuardTest.kt` and reported the vacuous-regex defect (F-2) as a false alarm it had caught
   itself. Its corroboration — "0 matches over `app/src/main/java`" — cannot distinguish a dead regex from a
   live one with nothing to find. Settled from the committed object, which no working-tree edit can reach.
2. **I ran two Gradle builds concurrently**, and the second failed with
   "Failed to store cache entry … Timeout waiting to lock Build cache … Owner PID: 5696". That is a lock
   conflict, not a compile error, and it initially looked like the `CalibrationPoint` change had broken
   `:geokit-ar:compileKotlin`. Validation was re-run serially.
