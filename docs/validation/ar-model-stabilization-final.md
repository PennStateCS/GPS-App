# Branch validation — `feature/ar-model-stabilization-final`

Living document. Updated as the audit proceeds; committed at checkpoints.

| | |
|---|---|
| Branch | `feature/ar-model-stabilization-final` |
| Starting HEAD | `9f557131` (34 commits ahead of `main`) |
| Current HEAD | see §8 checkpoint log (`9f557131` + 6 remediation commits) |
| Base | `4f54f60c` — `main` is a strict ancestor, 0 commits behind |
| Audit opened | 2026-11-29 |
| Host | Windows 11 Education 26200, JDK 21.0.1, Gradle 9.6.0, AGP 9.5.1, Kotlin 2.4.21 |

## 0. Executive summary

**The branch as delivered was not merge-ready, and not marginally so: it did not compile.** Four
independent failures had to be cleared in sequence before any judgement about its content was even
possible — two unrelated compilation errors, a failing data-compatibility test, and 20 lint errors
that would crash model deletion on a `minSdk` device. All four are fixed here. The root cause of all
four is D-13: this branch has never run CI, because `ci.yml` does not fire on feature-branch pushes
and no pull request exists.

**The content itself, once it compiles, is good work.** The numerically sensitive changes hold up
under independent checking rather than merely passing their own tests: `ModelTransform.nudge` is
bit-identical to the inline flip it replaces, the BVH precomputation preserves exact centroid keys
and bounding boxes, `HeadingMath.normalize360` and `ResidualComparison.distanceM` are the same
expressions, the antimeridian refactor is equivalent across every boundary case I could construct,
and `GeographicBounds` carries the same parameter order as the type it replaced. The branch also
resolves both deferred findings from the previous audit (DF-1 and DF-2) and most of its
carried-forward list, and its own new tests are well-aimed rather than coverage padding. It is
binary compatible: four additive API members, nothing removed or changed.

**After remediation:** 4235 tests, 0 failures, 8 pre-existing skips; `assembleDebug`, `lintDebug`
(0 errors) and `checkKotlinAbi` across all five modules all pass.

**Confidence and limitations.** High confidence in the host-verifiable work: compilation, tests,
lint, ABI, and the numerical equivalences, each checked against the source rather than inferred from
a passing test. CI has since confirmed the branch on a Linux runner (run `46343417798`, both jobs
green). The branch was also built, installed and benchmarked on the physical tablet against `main`
([device-memory-benchmark.md](device-memory-benchmark.md)): **no startup, steady-state, background or
sustained-AR regression**, and a single long AR session is stable and does not throttle. That work
also found a pre-existing AR teardown leak, equally present on `main`, recorded there as B-1 and
deliberately left unfixed.

**Still no confidence either way** about the things that need a moving tablet and real assets:
ARCore tracking and anchor placement, Filament submission refusal, geometry builds under realistic
model complexity, and any capture through the external receiver. The tablet holds only a
12-triangle test cube and never tracked a scene, so none of those were exercised. Desktop JVM
timings in §5 are not tablet performance, and no benchmark was run for the BVH change — it was
verified for correctness and bit-identical keys only.

**Behaviour changes an owner should know about before merging**, all deliberate and defensible but
none purely internal: ITRF2020 points are now transformed (~1.4 mm) rather than plotted as stored;
legacy unrecognised `correctionSource` values now read as `UNKNOWN` instead of `null`, changing how
already-captured points are described; an oversized geometry index is now **refused** rather than
evicting other models' indexes, which changes the failure mode a surveyor meets on a multi-model
site; and `glb`/`gltf` files are now classified `MESH_MODEL` instead of `OTHER`.

### Merge recommendation

**Ready to merge after the specified manual validation below.** Not "ready to merge": three of the
four behaviour changes above are only verifiable on hardware, and the geometry change deliberately
swaps one failure mode for another whose field acceptability is a judgement, not a test result.
Not "not ready": nothing is known-broken, every confirmed defect is fixed, and the remaining open
items (D-10, a missing regression test; D-13, a CI process gap) do not block correctness.

The specified validation, in priority order:

1. On the tablet, a multi-model site: confirm an on-demand geometry build still succeeds for real
   models under a real heap, and that a refusal (`MEMORY_LIMIT`) is an acceptable outcome where
   eviction used to happen silently. This is the one change with a deliberate behaviour trade-off.
   *Partly addressed:* the device's real budget is now known — no `largeHeap`, 256 MiB growth limit,
   so `capacity()` is **32 MiB**, admitting ~114 k vertices / 171 k triangles with an empty cache.
   Still needs a model of realistic complexity; the tablet holds only a 12-triangle cube.
2. On the tablet, delete a model and a thumbnail, and let the orphan sweeper run, against real
   storage — the deletion path was rewritten twice (once by the branch, once here). **Still open.**
3. ~~With an external receiver, run a capture and read the new session-exclusion suffix.~~
   **Done for the accepted-fix path (2026-11-30); the rejection path could not be induced.**
   A Quick topo capture was run on the tablet against the connected Emlid Reach RS2+ at RTK **Fix**
   (25/25 sats, HDOP 0.7, base 1116): 25 fixes accepted in 5 s, spread H ±0.00 m / V ±0.01 m,
   dialog reporting "Ready to save". The new counter agreed exactly with the pre-existing,
   independently computed fix summary:

   ```
   Capture fix summary  capture=cap1 received=25 accepted=25 rejected=0
   Capture completed    capture=cap1 mode=EXTERNAL samples=25 duration=5s rtk=FIX rejected=0/25
   Session exclusions   capture=cap1 count=0
   ```

   So `ObservationSession.rejectionCounts` is wired correctly end to end, and the empty map renders
   **no** suffix rather than clutter — the "not noisy" half of this item. The capture was cancelled,
   not saved: the coordinate count is still 6.

   What this could **not** check is reason *accuracy* under exclusions. The capture policy requires
   Fix+ and the receiver was holding FIX, the highest tier, so no fix could be rejected for quality;
   corrections, height and vertical accuracy were all valid too. Inducing a rejection would mean
   degrading the receiver or switching the active source to internal GPS, neither of which was done
   to a tablet mid-session on real field data. Reason accuracy remains covered by
   `ObservationSessionTest.actualRejectionCountsAreExclusiveAndResetOnRestart`, which pins the exact
   RTK / CORRECTIONS / HEIGHT / HOST_ADMISSION counts.
4. ~~Confirm the new CI `lintDebug` step passes on the Linux runner.~~ **Done** — run
   `46343417798` on `2c3b4586`: both jobs green, the `Android lint` step ran and succeeded.
5. Registration against surveyed control, to see whether the scale-discrepancy ppm tracks reality.
   This can follow the merge; the diagnostic is advisory and corrects nothing automatically.

Items 1–3 exercise this branch's own changes and should precede merging. Item 5 is field research
and does not block. The pre-existing AR teardown leak (benchmark B-1) is explicitly **not** a
blocker: it is present on `main` to the same degree, and this branch measures marginally better.

## 1. Premise corrections

Three statements in the task description did not match the repository. Recorded because they
change what the audit had to do.

1. **HEAD is `9f557131`, not `9da16e8`.** `9da16e8` is real but seven commits behind the tip
   (`67284881`, `7e5eeac2`, `5e8597b2`, `0f8680ac`, `a27df651`, `667b67aa`, `9f557131` follow it).
   The whole branch to `9f557131` was validated, per the instruction to validate the entire branch.
2. **`18a45db` is on the branch, 26 commits from the tip** — it is the GeoKit-audit starting point,
   not the branch base.
3. **No `main` comparison worktree was needed.** `git merge-base main HEAD` = `4f54f60c` =
   `origin/main`, and `main..HEAD` is 34 commits with 0 in the reverse direction. `main`'s baseline
   was established in this repository earlier the same day (4216 tests, 0 failures, lint and
   `checkKotlinAbi` clean, recorded in `docs/verification/ar-model-interaction-2026-11-29.md`).
   Any failure observed on this branch is therefore introduced by this branch, not pre-existing.

Scope of the diff: 141 files, +1378 / −1254. 4 files added, 9 deleted, 0 renamed.

## 2. Correction to a previously reported defect

`docs/verification/ar-model-interaction-2026-11-29.md` reported that `NmeaFuser` stamps
`MeasurementOrigin.NMEA` on an accuracy value that came from a DOP × UERE estimate
(`NmeaFuser.kt:632-636` vs `:686-690`). **That report was wrong and is withdrawn.**

`acc` at `NmeaFuser.kt:633` is `lastAccuracy`, parsed from the receiver's proprietary
`$..ACCURACY` (MediaTek) sentence — a *receiver-reported* value. The comment above it states that
a still-missing value is filled "Downstream ... or estimated from DOP × UERE"; the earlier audit
read that sentence as describing `acc` itself. It describes the opposite. Confirmed by inspection:
`AccuracyEstimator.estimate` — the only DOP × UERE path — is called from
`ObservationSession.kt:298`, `ArGnssGate.kt:29` and `GnssToolbarStateMapper.kt:379`, all downstream
of fusion, and never from `NmeaFuser`. Both of the fuser's accuracy sources (standard GST and the
proprietary sentence) are NMEA sentences, so tagging them `NMEA` is correct.

This branch reaches the same conclusion independently and rewrites the contract comment in
`NmeaFuserMeasurementProvenanceTest` accordingly, adding two tests that pin it
(`GGA with DOP alone does not invent reported accuracy`, `GST accuracy values carry NMEA origins`).
No fuser change was needed and none was made.

## 3. Defects found by this audit

### D-1 — Critical — the branch HEAD does not compile *(fixed)*

`:app:compileDebugKotlin` failed at `9f557131` with 11 errors. One root cause, repeated: a type was
moved into GeoKit and the app-level declaration deleted, but call sites kept the **old
fully-qualified name**, so they still resolved against the deleted package.

| Site | Stale reference | Deleted by |
|---|---|---|
| `ModelReadinessEvaluator.kt:109,195` | `app.surrealar.ui.openinar.PlacementResolution` | `e5d86971` |
| `ArPlacementPreview.kt:51,55` | `app.surrealar.ui.openinar.PlacementResolution` | `e5d86971` |
| `HomeFieldStatusMapper.kt:154,364` | `app.surrealar.gnss.status.CorrectionAgeState` | `4276bd8b` |
| `HomeFieldStatusInputsTest.kt` (20 sites) | `app.surrealar.gnss.status.CorrectionAgeState` | `4276bd8b` |

The six `Unresolved reference 'f'` errors at `ModelReadinessEvaluator.kt:197-200` were a cascade
from `val f = <stale>::finite` on line 195, not independent defects.

In the `CorrectionAgeState` case the author renamed the *type* (`CorrectionHealth` →
`CorrectionAgeState`) while leaving the *package* as `app.surrealar.gnss.status`; the type now lives
in `io.github.pennstatecs.geokit.gnss.accuracy`. In the `PlacementResolution` case the correct
`import` had already been added, so only the redundant qualifier had to go.

**Consequence.** No APK could be built from the branch tip and no app unit test could run, so none
of the 34 commits had been validated past the library boundary. Seven other files already used the
bare, imported `CorrectionAgeState` correctly, which is why the mistake survived review.

**Fix.** Dropped the stale qualifiers and added
`import io.github.pennstatecs.geokit.gnss.accuracy.CorrectionAgeState` where it was missing.
No behaviour change: every site resolves to the same GeoKit declaration the rest of the app
already used.

**Regression test.** Covered by compilation itself; additionally
`ArchitectureGuardTest`/`Wgs84PositionPathsGuardTest` style scanning is a candidate for a guard that
fails on any `app.surrealar.*` qualifier naming a declaration that no longer exists — see §7.

### D-2 — Low — stale documentation reference to a deleted class *(fixed)*

`GnssToolbarStateMapper.kt:328` documented `correctionHealth` as coming from
`[app.surrealar.gnss.status.CorrectionHealthTracker]`, deleted in `904dc208`. KDoc links do not
break compilation, so this survived. Repointed to
`[io.github.pennstatecs.geokit.gnss.accuracy.CorrectionAgeMonitor]`, which now owns the
classification and hysteresis.

### D-3 — withdrawn (not a defect)

Initially filed as dead API: `CaptureViewModel.sessionRejectionCounts()` appeared to have no
callers. It does — `AddCoordinateDialogFragment.sessionExcludedSuffix()` calls it to build the
capture-dialog exclusion summary. The first search was case-sensitive on `rejectionCounts` and so
missed `sessionRejectionCounts`. No action needed.

### D-4 — Low — new compiler warnings in added library tests *(open)*

Seven `Unnecessary non-null assertion (!!)` warnings introduced by this branch:
`NmeaFuserMeasurementProvenanceTest.kt:112` (×2), `:123` (×2),
`ObservationSessionTest.kt:195`, `:285` (×2).

### D-5 — Low — test class named after a deleted class *(open)*

`app/src/test/.../gnss/status/CorrectionHealthTrackerTest.kt` still carries the name of the tracker
deleted in `904dc208`, though its contents were migrated to `CorrectionAgeState`.

### D-6 — Critical — second compilation failure: smart cast impossible *(fixed)*

`c44997f0` moved the phase-centre offset onto `EmlidReachModel`, turning
`ExternalReceiverProfile.phaseCenterOffsetM` from a constructor `val` into a computed property:

```kotlin
val phaseCenterOffsetM: Double? get() = emlidModel?.phaseCenterOffsetM
```

Kotlin cannot smart-cast a property with a custom getter, because two reads may differ. Two call
sites relied on the old smart cast and failed to compile:

- `ReceiverSettingsController.kt:318` — `profile.phaseCenterOffsetM != null -> … format(profile.phaseCenterOffsetM)`
- `ReceiverSettingsController.kt:422` — `profile.phaseCenterOffsetM != null && abs(meters - profile.phaseCenterOffsetM) < 0.0005`

**Consequence.** Independent of D-1: fixing D-1 alone still left the branch uncompilable. Beyond the
compile error, both sites evaluated the getter twice per decision, so the compiler's objection was
substantively right rather than merely pedantic.

**Fix.** Read the property once into a local `val` at each site and compare against that. Behaviour
is unchanged for all four profiles (`REACH_RS4_PRO` and `GENERIC_NMEA_TCP` still yield `null`,
verified against `AntennaSetupTest`).

### D-7 — Low — dialog shows a literal `\n` instead of line breaks *(fixed)*

`OpenInARFragment.kt:4329` contained `\\n` in the model-reference readout, which Kotlin parses as an
escaped backslash followed by `n`. The dialog therefore rendered

```
Model-local X: 1.234000\nY: 5.678000\nZ: …
```

on one line. Pre-existing on `main`, but in a statement this branch edits (it appends the new
float32 spacing note, which correctly uses a real `\n` — so the same dialog mixed working and
broken line breaks). A whole-repository scan found exactly two occurrences of the three-character
sequence; the other, `RawNmeaMetadataJson.kt:136` (`c == '\n' -> append("\\n")`), is correct JSON
string escaping and was left alone.

### D-8 — High — refactor silently widened provider-token semantics, and two tests now contradict *(fixed)*

`e701b603` consolidated provider parsing: `Converters.toProvider` and `ProviderTokens.fromDomain`
both now call a single `ProviderTokens.parse`, whose alias table is the **union** of the two it
replaced. That changed `fromDomain` for three tokens:

| token | `fromDomain` before | after the refactor |
|---|---|---|
| `"external"` | `OTHER` | `EXTERNAL_TCP` |
| `"external_gnss"` | `OTHER` | `EXTERNAL_TCP` |
| `"model_embedded"` | `OTHER` | `MODEL` |

**The asymmetry was deliberate, documented, and pinned.** `ProviderLegacyValuesTest` carries the
comment *"Unchanged quirk of this path: these were never external here, so they stay OTHER."* The two
readers cover different namespaces: the Room `provider` column stored the enum `name`
(`Converters.fromProvider(p) == p.name`), while the domain token stored the lowercase hyphenated form
(`ProviderTokens.toDomain(EXTERNAL_TCP) == "external-tcp"`). Every legacy *domain* spelling is an
`rs2-…` form; `"external"` was never written there, so resolving it to a receiver is an assumption
about data this path never produced.

**Consequence.** `ProviderTokens.fromDomain` and `isExternal` feed `CoordinateBackup`,
`PointsCsvExporter`, `CoordinateText`, `CoordinateDetailFormatter`, `CoordinateDetailUiMapper` and
`CoordinateListFormatter` — so this changes how already-captured field points are *described* in
exports and backups, not merely an internal enum. `testDebugUnitTest` failed on
`ProviderLegacyValuesTest > every legacy domain token maps to the matching new value` (the branch's
only test failure).

**Also: the branch added a conflicting test.** `ProviderMappingTest.sharedProviderParserPreservesRoomAndDomainSemantics`
asserted `Converters.toProvider(t) == roundTripProvider(t)` for exactly those three tokens — i.e. it
pinned the *new* behaviour while the older test pinned the old. Both cannot pass. The author did not
update or delete the older test, which is consistent with the suite never having been run on this
branch.

**Fix.** Kept the shared parser — that was the point of the commit — and restored the documented
contract: `fromDomain` maps a small, named `COLUMN_ONLY_TOKENS` set to `OTHER` before delegating.
The commit was a refactor, so behaviour preservation is the correct default, and the assignment
forbids speculative changes; nothing asked for provider semantics to change.

**Regression test.** Rather than deleting the branch's test, it was rewritten to assert the real
intent and now covers *more* than before: tokens common to both readers must agree, and each
column-only token must be `OTHER` on the domain path while remaining non-`OTHER` on the column path.
`"model_embedded"` was previously unpinned on the domain side and is now covered.

### D-9 — Critical — new file-deletion safety code cannot run on `minSdk` devices *(fixed)*

`lintDebug` failed with **20 errors, all in `ModelFileCleaner.kt`**, all `NewApi`. `main` passes lint
clean, so every one is introduced by this branch. The symlink hardening added in `9da16e8f` /
`67284881` uses `java.nio.file.Files`, `File.toPath`, `Path.startsWith`, `Path.normalize` and
`Path.getParent` — all API 26 — while `app/build.gradle.kts:57` sets `minSdk = 24`.

**Consequence.** Two separate failures:

1. **Runtime.** On API 24–25 every one of these calls throws `NoSuchMethodError` /
   `NoClassDefFoundError`. `deleteModelFile` and `deleteThumbnailFile` wrap their bodies in
   `catch (e: Exception)`, and these are `Error`s, so they are **not** caught — deleting a model
   crashes the app on Android 7.x. (`ModelOrphanSweeper` uses `runCatching`, which catches
   `Throwable`, so it would instead silently never sweep.)
2. **CI.** Lint errors abort the build, so `:app:lintDebug` fails for everyone, not just old
   devices.

**Fix.** Reimplemented the same guarantees with API-24-safe `java.io.File` operations, no behaviour
change:

- `isLink(file)` — canonicalize the *parent* first (so it holds no links of its own); any remaining
  difference between the entry and its canonical form is then the entry's own link.
- `strictlyInside(child, root)` — canonical-path comparison, requiring a trailing separator so a
  sibling such as `models2` cannot match `models`, and excluding equality with the root.
- `deletionTarget` now takes canonical containment first (which resolves `..` as well as links, so
  it subsumes the old lexical `normalize()` check) and then walks file→root rejecting any link on
  the way, including one pointing back inside the root, which canonical containment alone would
  accept.

`java.nio.file` is not covered by core library desugaring, so desugaring was not an option, and
raising `minSdk` is a product decision outside this audit's scope. All four `ModelFileCleanerTest`
cases were traced by hand against the new implementation; the symlink test is guarded by
`Assume.assumeNoException`, which is why it is one of the three skips on Windows. The test source
legitimately keeps using `java.nio.file` to *create* the link — it runs on the JVM, not Android, and
lint does not apply `NewApi` to unit tests.

### D-12 — High — CI never ran Android lint, which is why D-9 could land *(fixed)*

The `Android app` job ran `:app:createDebugUnitTestCoverageReport` and `:app:assembleDebug` and
nothing else. `assembleDebug` compiles against `compileSdk`, so a `NewApi` call compiles and packages
cleanly and only fails on a `minSdk` device at runtime. That is exactly D-9: 20 errors, in a file
touched by two commits, with CI green.

**Fix.** Added an `Android lint` step running `:app:lintDebug` between the unit tests and the APK
assembly, plus a lint-report artifact uploaded on failure. The module deliberately has no lint
baseline, so an error already fails the build locally — CI simply was not asking. This directly
satisfies the brief's requirement that CI "not report success solely because an APK can be
assembled".

The libraries job was already adequate: `test jacocoTestReport checkKotlinAbi`, then a local publish
and the standalone `consumer-check`.

### D-13 — High — the branch never ran CI at all *(reported; needs an owner decision)*

This is the structural reason the preceding findings could accumulate. `ci.yml` triggers on
`push` **only for `main`**, plus `pull_request` and `workflow_dispatch`:

```yaml
on:
  push:
    branches: [ main ]
  pull_request:
  workflow_dispatch:
```

No pull request exists for `feature/ar-model-stabilization-final` (`gh pr list --head … --state all`
is empty), and the repository's run history shows no run for this branch. So across 34 commits
nothing ever compiled it, ran its tests, or linted it — which is exactly how a tip that fails to
compile for two independent reasons, fails a data-compatibility test, and carries 20 crash-level
lint errors came to be tagged as the last confirmed HEAD.

Pushing the remediation commits does **not** change this: the push above triggered no CI.

Options, in increasing cost: open a draft PR, which makes `pull_request` fire on every later push and
is the smallest change that gives this branch continuous coverage; or add feature branches (or a
`feature/**` glob) to the `push` trigger; or dispatch the workflow manually per checkpoint. The first
is the usual answer, but opening a PR is an owner decision and was not part of this task, so none was
opened.

Note also that the `lintDebug` step added for D-12 has **not** been exercised in CI — only locally on
Windows. A dispatched run or a PR would confirm it behaves on the Linux runner.

### D-10 — Low — a safety invariant lost its regression test *(open)*

`CoordinateMappersTest` previously asserted
`toEntityFromFix_missingAltitude_throwsInsteadOfStoringZero` — "a fix without ellipsoidal height
must not be silently saved as altitude 0.0", which for a surveying app is a real corruption
("indistinguishable from a true sea-level measurement"). The factory was removed in `e701b603` and
the test went with it, correctly. But nothing replaced the guarantee's coverage:
`CoordinateValidator` only rejects *non-finite* altitude (`CoordinateValidator.kt:42`), and `0.0` is
finite. The invariant now rests solely on capture-site gating
(`AddCoordinateDialogFragment` returns early when `altitude == null`), which no test exercises. The
`Coordinate.altitude` KDoc was updated to drop the `toEntityFromFix` reference, so the documentation
is consistent — only the test is missing.

Recommended: a test on the save path asserting a null altitude is refused rather than persisted.
Not added here because the remaining enforcement point is inside a Fragment with no seam; extracting
one is a change of shape rather than a fix, and belongs in its own commit.

### D-11 — Low — documentation still describes deleted classes as current *(fixed, one deferred)*

Scanned every `.md` in the repository for the 20-odd declarations this branch deletes. Three were
genuinely stale and are fixed:

- `libs/ARCHITECTURE.md:73,76` — described `CorrectionHealthTracker` as the app adapter over
  `CorrectionAgeMonitor`, and said `CorrectionHealth` / `EpochReference` "are typealiases of the
  library enums". The adapter is now `CorrectionMonitorPolicy.newCorrectionAgeMonitor` and both
  typealiases are gone.
- `app/dokka/module.md:209` — listed "the developer `SelfTestDisplay`" as part of the settings UI.
- `docs/design-system.md:331` — a remediation-table row pointing at `ui/settings/SelfTestDisplay.kt`;
  marked as since removed rather than deleted, so the audit history is preserved.

Three apparent hits were checked and are **correct**, so they were left alone:
`docs/gnss-toolbar.md:172` names `CorrectionHealthTrackerTest`, which still exists (that is D-5, a
stale *test* filename, not a stale doc); `docs/receiver-selection.md:254` states the
`SelfTestDisplay` / `EmlidDeviceInfo` classes "have been removed", which is the point; and the
remaining matches are inside this document and the previous audit's report, where they are history.

**Deferred for the owner:** `CLAUDE.md:88` reads "`CorrectionAgeMonitor` (app:
`CorrectionHealthTracker`)" and is now wrong by the same rename. It was left unedited because
`CLAUDE.md` is the repository's authored instruction file rather than generated documentation; the
correction is to replace the parenthetical with `CorrectionMonitorPolicy.newCorrectionAgeMonitor`.

No diagnostic or validation script references any removed declaration.

## 4. Verified correct (reviewed, no defect)

These were examined closely because they are numerically or safety sensitive.

- **`ModelTransform.nudge`** now calls `ArFrames.enuToAnchor(east, north, up)` instead of flipping
  the axes inline. `enuToAnchor` returns `(east, up, −north)`, so the result is
  `(nudge.x+east, nudge.y+up, nudge.z−north)` — **bit-identical** to the code it replaces
  (IEEE 754 makes `a − b` and `a + (−b)` the same value). This removes the duplicated East-Up-South
  ⇄ ENU conversion carried forward from the previous audit; `ArFrames` is now genuinely the single
  place that flip happens.
- **`ObservationSession` accuracy origins.** `AccuracyEstimator.estimate` never mixes: its early
  return passes through only receiver-reported values and leaves the other axis `null`, and the
  fallback path returns `reported = false`. So `reported` is never attached to an estimate, and
  tagging an estimated value `DERIVED_MIXED` while leaving a reported one as the fix's own origin is
  correct. A receiver that reports horizontal but not vertical accuracy yields a `null` vertical
  origin rather than a fabricated one.
- **`ObservationSession.rejectionCounts` thread safety.** `rejected` is a plain `LinkedHashMap`
  mutated inside the flow pipeline, but the class contract (pre-existing KDoc) requires a
  single-threaded dispatcher, and `CaptureViewModel:416` passes `viewModelScope`. Mutation and both
  reads are therefore main-thread confined. `toMap()` copies, so no live map escapes.
- **CSV escaping delegation.** `PointsCsvExporter.csv` keeps the app's own spreadsheet
  formula-injection prefix (`FORMULA_STARTS` → `'`) and delegates only literal quoting to
  `SurveyPointCsv.quoteField`. The quote trigger set is identical (`,` `"` `\r` `\n`), so the
  exported bytes are unchanged. The injection defence was **not** lost.
- **`MeshSpatialIndex` BVH precomputation.** The centroid key is still `a/3 + b/3 + c/3` evaluated in
  the same order, and per-triangle min/max folded into node bounds is mathematically and in
  floating-point identical to the previous per-vertex fold. `geometry` is indexed by triangle id and
  `order` is still the identity permutation when it is filled, so the indexing is consistent.
  `Math.multiplyExact` guards the allocation. The scratch array is local to the initializer and is
  not retained.
- **`GeometryIndexBudget`.** `buildEstimate` adds exactly `72 × triangles` — the nine doubles per
  triangle that `MeshSpatialIndex` holds during construction — so the budget accounts for the
  transient build spike and not just the retained index. `buildLimits` re-checks
  `buildEstimate(v,t) <= available` after scaling and returns `0 to 0` rather than guessing.
  `evictionPlan` is deterministic (`lastUsed`, then `key`), skips protected entries, and returns
  `null` instead of over-evicting. This addresses DF-2 from the previous audit.
- **`PlacementInspection.inspect` input validation.** The new `require`s reject non-finite and
  inverted extents and catch `height`/`tolerance` overflow (`-MAX..MAX` → `height = ∞` → rejected).
  Callers do not crash: `ModelReadinessEvaluator` gates on `validBounds` before building `Geo`, and
  wraps both `place` and `inspect` in a narrow `catch (IllegalArgumentException)` that produces a
  visible `FAIL` readiness check with a fix hint. `isFlat` is unguarded but is only reachable through
  the `else` branch of the `validBounds` gate, so it cannot see non-finite input.
- **`CoordinateSpatialQueries` antimeridian handling.** The hand-rolled wrap test was replaced by
  `WrappedGeographicBounds`. Constructor order is `(south, west, north, east)` and the call passes
  `(minLat, minLon, maxLat, maxLon)` — correct. `contains` canonicalizes the *query point*
  internally, so the explicit ±180 equivalence clauses were genuinely redundant. Worked through
  `[170,180]`, `[-180,-170]`, the global box, a wrapped `[170,-170]`, the degenerate `±180` meridian
  and the reversed `[180,-170]`: all behave as before. The `global` special case is load-bearing —
  without it a whole-world query would construct `west == east == -180` and collapse to the single
  −180 meridian.
- **`ProviderTokens.parse` consolidation.** The merged parser is the **union** of the two tables it
  replaces, so no stored token changes meaning. It also fixes a latent disagreement: the Room
  converter mapped `"external"`, `"external_gnss"` and `"model_embedded"` correctly while
  `ProviderTokens.fromDomain` degraded them to `OTHER`. All 18 legacy tokens (hyphen and underscore
  spellings) still resolve to the same `Provider`, and the dropped `valueOf` fallback was redundant
  because every enum name is covered by an explicit lowercase token.
- **`GeographicBounds` migration.** `GeographicBounds(minLat, maxLat, minLon, maxLon)` has exactly
  the parameter order of the deleted app `BoundingBox`, which already delegated to it with that
  order. Persisted model bounds JSON is unaffected. `GeographicBounds` (min/max, non-wrapping) and
  `WrappedGeographicBounds` (south/west/north/east, wrapping) use different conventions
  deliberately, each documented — this clears a concern carried forward from the previous audit.
- **`ModelFileCleaner` deletion safety.** `safeTree` refuses a bundle containing a symbolic link
  anywhere, refuses anything whose canonical path is the root or escapes it, and refuses an
  unreadable directory. `deletionTarget` additionally walks file→root checking every ancestor for a
  link. `deleteTree` re-checks each entry immediately before unlinking (narrowing the
  check-to-use window) and deletes in reverse pre-order, which is correct: a node is appended before
  its children are pushed, so every descendant has a higher index and is removed first.
  `deleteThumbnailFile` now requires a root and, via `target != file.canonicalFile`, deletes only a
  file sitting *directly* in it — a nested path resolves to its parent folder and is refused rather
  than taking the folder with it. Thumbnails are written to `File(filesDir, "thumbnails")` by both
  producers, matching the root the deleter is given, so nothing silently stops being deleted.
- **`AzimuthFormat.normalize`.** `HeadingMath.normalize360`'s body is identical for finite input, and
  the app wrapper returns `NaN` for non-finite rather than inheriting the library's `0.0` — which
  would have rendered an invalid azimuth as due north. Deliberate and correct.
- **`DataHealthChecker` null-island check.** `LatLonValidation.NULL_ISLAND_EPSILON_DEG` is `1e-7`,
  the same value and the same comparison as the deleted local constant. Only *both* ordinates near
  zero are flagged, so a legitimate zero latitude or longitude is still accepted.
- **`profileFor` / `modelFor` delegation.** `ExternalReceiverProfile.fromEmlidModel` reproduces the
  removed `when` blocks exactly for all five inputs, including `RS2 → null` (an RS2 cannot be told
  from an RS2+) and `GENERIC_NMEA_TCP → null`, because only the three Emlid profiles carry a
  non-null `emlidModel`.
- **The branch's own new tests are substantive, not coverage padding.** `RenderSubmissionStateTest`
  pins the safety property directly — a `HOLD` keeps the overlay while leaving `pickFrame` null — and
  covers `CLEAR` on each distinct cause (new frame identity, invalid state, no prior submission,
  viewport resize, and one nanosecond past `MAX_OVERLAY_HOLD_NS`). `GeometryIndexBudgetTest`'s new
  case is a proper DF-2 regression test: across eight heap sizes spanning the 128–256 MB range named
  in that finding, with an existing 1 MiB index present, it asserts the build limits stay positive
  *and* that the resulting reservation needs no eviction, plus the degenerate 0 / 1 MiB refusals.
  `CoordinateSpatialQueriesTest` targets exactly the changed guard (null CRS admitted, unsupported
  non-null CRS rejected, null CRS with a conflicting explicit frame rejected) and the dateline cases
  independently derived above. `PlatformFallbackTest`'s addition pins that enrichment tags only the
  field it supplied, leaves an NMEA-sourced value alone, and fabricates no datum or epoch.
- **Removed tests match removed code; nothing surviving lost coverage.** Every deletion in
  `AppDatabaseRoomTest` (`getRecent`, `getBetween`, `deleteOlderThan`, `getByRtkStatus`,
  `countByRtkStatus`, `getWithMaxAccuracy`, `getWithMaxHdop`, `searchByName`) targets a DAO method
  this branch removed, and the `CoordinateMappersTest` deletions target the removed fix-to-entity
  factory (but see D-10). `SettingsLocalDataSourceTest` was rewritten to write DataStore keys
  through the **pre-existing** production `editAll` (`Preferences.kt:174`, present on `main` too)
  while keeping every read-side assertion, so default and sanitization coverage is unchanged — the
  removed setters genuinely had no production callers, which is why they were test-only.
  `CorrectionHealthTrackerTest` changes are the rename alone, with identical assertions, now
  exercising the GeoKit monitor through the app's `newCorrectionAgeMonitor` policy.
- **`StoredDatum` plotting unified — and it is a deliberate behaviour change.** The previous audit
  flagged that `plottedPosition` transformed ITRF2020 while `plotted`/`toWgs84` deliberately did
  not. This branch resolves it by deleting `toWgs84`/`plotted` and standardizing on a transforming
  `plot`, so an ITRF2020 point is now shifted to WGS84 (ITRF2014) at its recorded epoch instead of
  being plotted as stored. The positional effect is the EPSG Helmert step — about 1.4 mm — and the
  two paths now agree. `plot` also returns a `GeodeticPosition` rather than a rewritten
  `Coordinate`/`CoordinateEntity`, which makes the old KDoc warning ("use for plotting only, not for
  re-saving over the stored record") structurally impossible to violate. `StoredEpochAndFrameTest`
  gained coverage in the process: the recorded epoch, and the fallback for both a null and a NaN
  `coordinateEpoch`, plus a new case asserting an unknown (NaN) height stays NaN rather than
  becoming 0.0. The assertions it lost (output EPSG, epoch passthrough) no longer exist to assert.
- **`CoordinatesViewModelSaveTest`** dropped a `withList` shim that existed only to satisfy the
  ViewModel's `LiveData allCoordinates` at construction; with the field now a `Flow`, the shared fake
  works directly. Assertions unchanged.
- **`docs/ar-precision-placement.md` is accurate.** Its numeric claims were checked against the
  implementations: 1000 ppm giving ≈0.0999 m at 100 m and ≈0.999 m at 1 km, `ulp(500000f)` = 0.03125,
  the 33 ms projection interval, 72 bytes per triangle of BVH scratch, and both the ppm and
  displacement formulas. It is also explicit about what the geometry budget does *not* bound (GLB
  parser allocations, Filament native resources, concurrent preloads) rather than overclaiming.
- **`ArFilamentRenderer` geometry admission (the DF-2 fix).** It previously sized a worst-case
  reservation from the *whole* budget and passed `allowEviction = true`, so the first geometry
  request could evict every other model's pick index. It now subtracts committed `indexBytes` and
  the outstanding `geometryReservation` to get the genuinely free budget, sizes the build with
  `buildLimits`, and passes `allowEviction = false`, reporting `MEMORY_LIMIT` instead of evicting.
  `admitGeometry` marks every entry `protected` when `allowEviction` is false, so `evictionPlan` can
  only return an empty plan or `null`. Accounting cannot double-count: `geometryBuildSemaphore` has
  one permit, and the previous build's `finally` clears `geometryReservation` before
  `indexBytes` is committed, both inside that permit.
- **Removed declarations have no callers.** `toEntityFromFix`, the deprecated `toEntity`,
  `storedSourcePosition`, the app `SourcePosition`/`toGeoSource`, `StoredDatum.toWgs84`/`plotted`
  and nine removed `CoordinateDao` methods are unreferenced (the two remaining `toWgs84` hits are
  `FixDatumNormalizer.toWgs84`, unrelated). `fromEmlidModel` *is* used, at
  `ReceiverIdentityRules.kt:18`. Removing `deleteOlderThan` also removes an unconditional
  destructive query.
- **`FileType` for `glb`/`gltf`.** Previously these fell through to `FileType.OTHER` — wrong for the
  app's primary model format. `fileType` is not a stored column (it is re-derived on read, and
  `ModelsViewModel:137` passes a placeholder saying so) and nothing branches on the value, so the
  correction cannot affect stored data or logic.
- **Model-location UTM retention.** `withModelLocationProvenance()` nulls `easting`, `northing` and
  `utmZone` along with the rest of the measurement metadata
  (`CoordinateProvenance.kt:93`) and does not touch `latitude`/`longitude`/`altitude`. The save path
  re-applies a UTM snapshot from `Utm.forward(latitude, longitude)` computed from the *same* model
  location it stores, so the grid fields always agree with the geographic ones. This closes a
  concern carried forward from the previous audit: valid grid coordinates were previously discarded
  with the measurement metadata. Verified that `utm` is not the live fix's — it is derived locally
  from the model position two statements earlier.
- **`qualityWaitReason` now reports the real admission rule.** Delegating to
  `CaptureAdmission.rejection` makes the dialog report `POSITION` and `VERTICAL_ACCURACY`, which the
  hand-rolled version omitted entirely — a fix rejected for an invalid position or an invalid
  vertical-accuracy marker previously produced no reason at all and fell back to "No accepted fixes
  yet". The `when` is exhaustive over the enum plus `null`.
- **`ObservationSession.rejectionCounts` is consumed end to end** — stamped per rejection with one
  primary reason per fix, logged at session end (`CaptureViewModel:442`) and surfaced in the capture
  dialog (`sessionExcludedSuffix`), with `"STALE"` and `"HOST_ADMISSION"` distinguished from the
  `CaptureAdmission.Rejection` enum names. **Confirmed on the tablet against a live Emlid RS2+ at
  RTK Fix**: a 25-fix capture logged `Session exclusions … count=0`, agreeing exactly with the
  independent `received=25 accepted=25 rejected=0` summary, and rendered no suffix. See the merge
  recommendation, item 3, for what that run could and could not establish.
- **`RenderSubmissionState`.** `pickFrame` is non-null only when the most recent `finish` had
  `submitted = true`; it is cleared at the top of every `beginTick` and `finish`. A `HOLD` keeps an
  already-projected overlay without exposing a pick frame and is bounded to one 30 Hz interval
  (33 ms) and to an unchanged frame identity and viewport. Picking therefore cannot use a camera
  that was never submitted.

## 4a. Pre-existing issues seen while reviewing (not introduced by this branch)

Recorded so they are not mistaken for regressions, and not fixed here because they are outside this
branch's scope.

- `CoordinatesFragment.kt:322`, `:365`, `:379` — `catch (_: Exception)` around a suspending
  `modelRepository.getAllModels().first()` swallows `CancellationException`, which breaks structured
  concurrency on fragment teardown. Identical on `main`. Notably, the two collectors this branch
  *did* migrate from `LiveData` to `Flow` both get this right (`if (e is CancellationException) throw e`
  in `CoordinatesFragment` and `RenderMapFragment`), so the new code is better than the code around it.
- `app/build.gradle.kts` has no lint baseline, so `lintDebug` fails the build on the first error.
  That is the behaviour that caught D-9, so it is working as intended — noted only because it means
  any new `NewApi` use is immediately fatal rather than advisory.

## 5. Build and test results

All runs on the host described at the top. Desktop JVM timings only — not tablet performance.

### As found, at `9f557131`

| Component | Command | Tests | Fail | Skip | Status |
|---|---|---|---|---|---|
| GeoKit libraries | `gradlew -p libs test jacocoTestReport checkKotlinAbi` | 1872 | 0 | 5 | **PASS** (1m44s) |
| App — compile | `gradlew testDebugUnitTest assembleDebug lintDebug` | — | — | — | **FAIL** `compileDebugKotlin`, 11 errors (D-1) |
| App — compile, after D-1 | same | — | — | — | **FAIL** `compileDebugKotlin`, 1 error (D-6) |
| App — unit tests, after D-6 | same | 2363 | **1** | 3 | **FAIL** `ProviderLegacyValuesTest` (D-8) |
| App — lint, after D-6 | same | — | — | — | **FAIL** 20 lint errors, all `NewApi` (D-9) |

So the branch as delivered failed at four independent points, in sequence: it did not compile, then
did not compile for a second unrelated reason, then failed a data-compatibility test, then failed
lint with 20 crash-level errors.

### After the fixes in this document

| Component | Command | Tests | Fail | Skip | Status |
|---|---|---|---|---|---|
| GeoKit libraries | `gradlew -p libs test jacocoTestReport checkKotlinAbi` | 1872 | 0 | 5 | **PASS** |
| GeoKit ABI | `checkKotlinAbi` (all five modules) | — | 0 | — | **PASS** |
| GeoKit publish + consumer | `publishAllPublicationsToLocalTestRepository`, `-p libs/consumer-check test` | — | 0 | — | **PASS** (CI job; not re-run locally) |
| App unit tests | `gradlew testDebugUnitTest` | 2363 | 0 | 3 | **PASS** |
| App APK | `gradlew assembleDebug` | — | — | — | **PASS** |
| Android lint | `gradlew lintDebug` | — | 0 errors | — | **PASS** (1030 warnings, all pre-existing) |
| **Total** | | **4235** | **0** | **8** | 11m22s + 1m44s |

The 8 skips are pre-existing conditional tests, including the symlink case guarded by
`Assume.assumeNoException` because Windows refuses symlink creation without privilege.

Release assembly was **not** attempted: no release signing configuration is available in this
environment, so it would prove nothing. `geokit-jvm-smoke` runs as part of the `-p libs test`
aggregate and passed.

## 4b. Status of the previous audit's carried-forward findings

`docs/verification/ar-model-interaction-2026-11-29.md` left two named deferrals and a §7 list. This
branch addresses most of them; recorded here because that report is the only place they exist.

| Previous finding | Status on this branch |
|---|---|
| **DF-1** scale-error blind spot (P2) | **Addressed.** `horizontalScaleDiscrepancyPpm` + `scaleDisplacementM`, surfaced in the registration dialog, archived in history, and documented with both formulas. No new acceptance threshold was invented, as requested. |
| **DF-2** geometry memory budget (P1) | **Addressed.** Build sized from free capacity with `allowEviction = false`; `buildEstimate` accounts for the 72 B/triangle BVH scratch; regression-tested across eight heap sizes. |
| Accuracy provenance "fabricated" as `NMEA` | **Withdrawn — the original report was wrong** (see §2). The branch independently reached the same conclusion and added two tests. Separately, the real estimate site now tags `DERIVED_MIXED`. |
| Duplicated East-Up-South ⇄ ENU flip | **Fixed.** `ModelTransform.nudge` delegates to `ArFrames.enuToAnchor`, bit-identically. |
| `PlacementInspection` accepting non-finite input | **Fixed**, with callers degrading to a visible FAIL rather than crashing. |
| Inverted criteria enforcement (advisory failures applied silently) | **Fixed.** Advisory failures now require an explicit acknowledgement, recorded in history. |
| Float32 resolution floor not surfaced | **Fixed.** Model-reference inspection reports `ulp` spacing at the picked magnitude, with honest caveats. |
| `withModelLocationProvenance` losing UTM | **Fixed.** Re-derived from the same model position. |
| `CoordinateSpatialQueries` excluding null-EPSG rows | **Fixed**, with the display-fallback semantics documented and tested. |
| `ObservationSession` admission / exclusion reasons hidden | **Fixed.** Real rejection reasons counted and surfaced in the capture dialog. |
| `GeographicBounds` vs `WrappedGeographicBounds` inconsistency | **Not a defect** — deliberately different representations, each documented. Cleared. |
| `appliedRenderSnapshot` clearing / stale renderer snapshots | **Fixed** via `RenderSubmissionState`. |
| Library policy leakage; library English strings | **Still open.** Untouched by this branch; both are public-API reshaping. |
| `SolutionQualityClassifier` boundary; `contains` vs `fromPoints` | **Still open.** Untouched. |

## 5c. Public API and ABI assessment

`checkKotlinAbi` passes at the branch tip, so the committed dumps already match the sources — they
were not regenerated to silence the check. Reviewing every changed line rather than trusting that:

| Module | Added | Removed |
|---|---|---|
| `geokit-ar` | `RegistrationAssessment$Result.getHorizontalScaleDiscrepancyPpm()`, `scaleDisplacementM(D)` | — |
| `geokit-core` | `SurveyPointCsv.quoteField(String)` | — |
| `geokit-gnss` | `ObservationSession.getRejectionCounts()` | — |
| `geokit-models` | *(dump unchanged)* | — |
| `geokit-receiver-emlid` | *(dump unchanged)* | — |

**Four additions, zero removals, zero signature changes — the branch is binary compatible.** No
migration notes are needed and no consumer can break.

Two points worth stating because they are easy to get wrong:

- `RegistrationAssessment.Result` is a `data class`, and the previous branch broke binary
  compatibility by adding *constructor parameters* to one. Here the additions are a computed
  property and a method, so the constructor descriptor, `copy`, `copy$default` and every
  `componentN` are untouched — confirmed by the absence of any removed or changed line in the dump.
- `geokit-models`' dump is unchanged even though `MeshSpatialIndex` was substantially rewritten,
  which independently confirms the BVH precomputation is entirely internal.

`SurveyPointCsv.quoteField` widens the API surface by promoting a private helper to public. That is
a deliberate sharing decision and its KDoc states the boundary ("spreadsheet-specific policies remain
the caller's responsibility"), which the app honours by keeping its own formula-injection prefix.

## 5a. GeoKit migration assessment

**Migrated and verified correct** (each checked against the code it replaced, not just against a
test): CSV field escaping → `SurveyPointCsv.quoteField` (app keeps its own formula-injection
policy); provider token parsing → one shared `ProviderTokens.parse` (with the asymmetry restored,
D-8); `CorrectionHealth`/`CorrectionHealthTracker` → `CorrectionAgeState` /
`CorrectionAgeMonitor` behind `CorrectionMonitorPolicy`; the `EpochReference`,
`TimeDependentGeoid`, `Geoid2022TimeDependent`, `PlacementResolution`, `PrecisionAlignment` and
`RegistrationComposition` typealiases → the library types directly; `ModelCorrespondenceGeometry` →
`MeshSnapping`; `BoundingBox` → `GeographicBounds`; the app's `SourcePosition`/`toGeoSource` →
`convert.SourcePosition`; `rayAabbEntry` → `MeshQueries.boxEntry`; the inline control-separation
`hypot` → `ResidualComparison.distanceM`; `AzimuthFormat.normalize` → `HeadingMath.normalize360`;
the null-island epsilon → `LatLonValidation.isNullIsland`; the duplicated East-Up-South ⇄ ENU flip →
`ArFrames.enuToAnchor`; `profileFor`/`modelFor` → `ExternalReceiverProfile.emlidModel` /
`fromEmlidModel`; the hand-rolled antimeridian test → `WrappedGeographicBounds`; and
`qualityWaitReason` → `CaptureAdmission.rejection`.

**Legitimately removed**, with no callers anywhere: `EmlidDeviceInfo`, `SelfTest`, `TestStatus`,
`SelfTestDisplay`, `CorrectionHealthTracker`, `toEntityFromFix` and its deprecated alias,
`storedSourcePosition`, `StoredDatum.toWgs84`/`plotted`, nine `CoordinateDao` methods (including the
unconditional `deleteOlderThan`), the `RtkStatusCount` projection, and about two dozen single-value
preference setters that only tests called.

**Legitimately app-specific, correctly left in the app:** field-tuned constants in thin adapters
over library mechanisms; Android lifecycle, Room, DataStore, permissions, Filament and ARCore
plumbing; display wording; `DiagnosticsLogger`. Nothing Android-specific was pushed into the
platform-independent libraries — `geokit-ar`'s additions (`RegistrationAssessment` accessors,
`PlacementInspection` validation, `ModelTransform.nudge`) are pure maths, and `MeshSpatialIndex`
remains allocation-only.

**Candidates deliberately not pursued here:** `GeometryIndexBudget` and `RenderSubmissionState` are
pure logic living in the app, which is right — the first reads the JVM heap and the second models an
Android renderer tick. The previous audit's library-policy-leakage and library-English-strings items
are untouched by this branch and remain open; both are public-API reshaping, out of scope for a
stabilization pass.

## 5b. Hardware validation checklist

**Partly superseded.** This list was written before device work took place. The branch was
subsequently built, installed and benchmarked on the physical tablet against `main` — see
[device-memory-benchmark.md](device-memory-benchmark.md), which records the device, both commit
hashes, the method and the raw numbers. That work covered process memory, startup, background and
sustained-AR lifecycle, and found **no regression from this branch** (it did find a pre-existing AR
teardown leak, documented there as B-1 and deliberately not fixed).

What it did **not** cover is unchanged from the list below: nothing was measured with models of
realistic complexity (the tablet holds only a 12-triangle test cube), and no AR placement, gesture
interaction or tracked session took place, because the device was stationary. The desktop JVM
timings in §5 remain desktop timings and are still not tablet performance.

The remaining items below are therefore still open unless marked otherwise.

Requires the field tablet:
- ARCore session behaviour, geospatial anchor tracking and anchor rebuild.
- Filament submission refusals — the whole `RenderSubmissionState` HOLD path only occurs when a real
  submission fails, which the unit tests simulate rather than reproduce.
- On-demand geometry builds under a real 128–256 MB heap: whether `buildLimits` admits a useful
  index for actual site models, and whether refusal (rather than the old eviction) is acceptable in
  practice. The DF-2 fix changes a failure mode from "other models lose their index" to "this model
  reports `MEMORY_LIMIT`"; which is better in the field is a judgement that needs a real multi-model
  site.
- Large-model picking latency after the BVH precomputation, and the claimed allocation reduction.
  **No benchmark was run; the change was verified for correctness and bit-identical keys only.**
- Model deletion and the orphan sweeper on real storage, including the new symlink refusals.
- An API 24–25 device for D-9, if any are still in scope. The fix removes the `NewApi` errors but
  was not executed on such a device.

Requires an external GNSS receiver and surveyed control:
- Emlid RS2+/RS4/RS4 Pro streams, RTK FIX/FLOAT transitions, correction aging and recovery
  hysteresis, tilt compensation and pole-tip reference binding.
- The new session exclusion counts against a real receiver — in particular whether
  `HOST_ADMISSION` and `STALE` appear at rates that make the capture-dialog suffix useful or noisy.
- Registration against surveyed control points, and the scale-discrepancy diagnostic: whether the
  reported ppm tracks real network scale error. The diagnostic is explicitly not an error bound and
  has never been compared against a known-scale network.
- Surveying accuracy end to end. Nothing in this audit measures positional accuracy.

## 6. Sections completed

- [x] §1 baseline, diff review, premise reconciliation
- [x] GeoKit library diff reviewed in full (`geokit-core`, `-gnss`, `-models`, `-ar`)
- [x] Compilation restored
- [ ] Full app test, lint, release, smoke, packaging
- [ ] GeoKit adoption / duplication audit
- [ ] Coordinate and surveying integrity
- [ ] GNSS architecture and receiver lifecycle
- [ ] Data layer
- [ ] AR interaction and GLB processing
- [ ] Regression tests for confirmed defects
- [ ] Documentation and CI
- [ ] Hardware validation checklist

## 7. Open questions / candidate work

- A guard test that fails on any `app.surrealar.*`-qualified reference to a declaration that no
  longer exists would have caught D-1 at `9f557131`. Cheap, and the repository already has the
  pattern (`ArchitectureGuardTest`).
- `horizontalScaleDiscrepancyPpm` divides by `target` while `scaleDisplacementM` divides by
  `source`, so a caller deriving displacement from the ppm figure gets a result differing by
  O(ppm²) — 0.2 m against the function's 0.1998 m at 1000 ppm and 200 m. **Both formulas are
  written out explicitly in `docs/ar-precision-placement.md`**, so this is documented at the
  architecture level and is not a defect; only the KDoc omits it. Negligible at field magnitudes.
  Documentation-only if anyone wants it closed.
- **Documentation lost with the `CorrectionHealth` typealias.** The alias in `GnssStatusInterpreter`
  carried the app's UI policy in its KDoc — that `OK` means "nothing to warn about" (including when
  corrections do not apply, e.g. device GNSS) so the UI never shows a permanent "Corrections OK",
  and that a more severe state is entered immediately while a less severe one waits for hysteresis.
  Deleting the alias left three blank lines; GeoKit's `CorrectionAgeState` documents the constants
  but not this app's presentation rule. Worth restoring as a comment on
  `GnssStatusInterpreter.Inputs.corrections`.
- **`Converters.toCorrectionSource` changes how existing rows read.** Previously an unrecognised
  non-empty value became `null`; it now becomes `CorrectionSource.UNKNOWN` (trimmed, upper-cased).
  This is intentional — it makes the Room converter agree with the repository mapper's documented
  rule, and `corrDomainStringToEnum` now delegates to it — but it does change the meaning of legacy
  rows such as `"Base Station 1116"` from "no correction source recorded" to "source applied,
  transport unreported". Correct, and more accurate, but it should be stated in the release notes
  because it alters how already-captured field points are described.
- **`ModelOrphanSweeper` now permanently skips link-containing bundles.** `safeTree` returning
  `null` means such an orphan is never swept rather than being removed with
  `deleteRecursively`. Safe direction and clearly intended, but those directories will accumulate
  with nothing reporting them.
- Cosmetic, grouped for one cleanup pass: several files place a new import above the existing block
  separated by a blank line (`GnssStatusInterpreter`, `AppGeoidModels`, `CoordinateConverter`,
  `OpenInARFragment`, the two `readiness` files — the last two tidied while fixing D-1);
  `CoordinatesFragment`'s re-indented `collect` body left trailing whitespace on blank lines;
  `ModelViewerActivity.kt:1448` hardcodes `"thumbnails"` instead of
  `ModelFileCleaner.THUMBNAILS_DIR_NAME`; and `CorrectionHealthTrackerTest` is named after a deleted
  class (D-5).

## 8. Checkpoint log

| Commit | What | Defect |
|---|---|---|
| `49e6988a` | Resolve relocated GeoKit types at their call sites | D-1 |
| `208dcc69` | Read the computed phase-centre offset once per decision | D-6 |
| `99459e23` | Delete model files without `java.nio.file` | D-9 |
| `7b3c8c26` | Keep domain provider tokens from widening | D-8 |
| `522f4ca3` | Fix the model-reference line breaks and a stale documentation link | D-7, D-2 |
| *(this commit)* | Run Android lint in CI; update docs naming deleted classes; add this report | D-12, D-11 |

Nothing was pushed to `origin` before the full suite was green locally. `main` was not touched and
the branch was not merged, reset, rebased or force-pushed.
