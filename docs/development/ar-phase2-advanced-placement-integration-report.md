# SurReal AR — Phase 2 Advanced Placement Architecture and Integration

**Branch:** `feature/ar-phase2-advanced-placement-integration` (cut from `main` at `923538f1`, after PR #51 merged).
**Status:** in progress — Milestones A, B (core), D live; registration (E/F) computed as diagnostics. See §1.
**Author:** Claude Opus 4.8 (autonomous local development session), reviewed against the live source tree.

> This report is updated as work lands. It records what is **actually integrated**, not what is
> planned. A milestone is only marked complete when it is wired through the paths named in its row.
> Device verification (ARCore / Filament / real GNSS) is tracked separately in
> [§7 Device verification](#7-device-verification) — JVM/Robolectric parity is necessary but not
> sufficient to call a rendering/placement path "working".

---

## 1. Milestone progress

| ID | Milestone | State | Integrated through |
|----|-----------|-------|--------------------|
| A | Authoritative transformation representation + conventions | **Device-verified** | `AuthoritativePlacement`; unit-tested + renderer parity pinned; drives the renderer via D, verified on SM-X940 |
| B | Authoritative placement persistence + Room migration | **Wired** | `CanonicalPlacement` (quaternion + uniform scale + EUS translation) persisted in **DB v18**; existing placements frozen by `MIGRATION_17_18`; `resolve` reconstructs from it (scalar fallback) and the save composes onto it — canonical is the live read/write authority (B1–B3, §11). Coordinate backup now carries the canonical columns across a round trip (B4); scalar columns dropped in a later slice (B5) |
| C | Journals / receipts / recovery / undo–redo | **Pre-existing** | Journaling / receipts / DB-generation binding / recovery already built (PRs #45, #47); undo–redo rides on the deferred gesture controls |
| D | Renderer composition + model coordinate mapping | **Device-verified** | `ArFilamentRenderer` correction + picking via `AuthoritativePlacement`; verified on SM-X940 (place-cube AR): place/move/rotate/scale/pick unchanged |
| E | Full rigid registration | **Calculation (diagnostic)** | `AdvancedRegistration` full-3D `RigidCalibration` fit + ENU→EUS bridge; unit-tested; apply stays yaw-only (maintainer decision 2026-12-04) |
| F | Similarity registration + scale acknowledgement | **Calculation (diagnostic)** | `AdvancedRegistration` `SimilarityCalibration` scale in ppm + range + handedness; reported, never applied |
| G | Remove superseded code + docs | **Done** | report finalized; no superseded code removable yet (legacy `ModelPlacement` still the stored/bridge source; `ResolvedModelTransform` kept as a pure diagnostic helper) |

State vocabulary: *Not started* · *In progress* · *Calculation* (math layer done + unit-tested) ·
*Calculation (diagnostic)* (computed and surfaced for judgement, deliberately not applied) ·
*Wired* (used by production code paths, builds green) · *Device-verified* (confirmed on the tablet) ·
*Pre-existing* (already built before this effort) · *Deferred* (intentionally not done; rationale given) ·
*Complete* (wired + device-verified + superseded code removed).

---

## 2. Established repository state

- PR #51 (`feature/geokit-phase3-6-foundations`) is **merged** into `main`; `main` head `923538f1`.
- This branch was created from that head. Untracked maintainer files (`benchmarks/`,
  `scripts/bench/*.txt`) were preserved, not committed.
- The GeoKit math foundations referenced throughout this assignment are therefore present in `main`
  and available to the app as published-library coordinates
  (`io.github.pennstatecs.geokit:geokit-core`, `…:geokit-ar`).
- Constraints honoured for the whole effort: do not merge PR #51; do not merge this branch into
  `main`; do not force-push; do not destroy survey data or clear installed app data; do not silently
  reinterpret stored coordinates, placements or registration records; data integrity is a
  requirement.

---

## 3. The authoritative placement representation (Milestone A)

### 3.1 What it replaces

The renderer today composes a model's correction from **independent Euler angles** accumulated in the
East-Up-South (EUS) anchor frame
(`io.github.pennstatecs.geokit.ar.model.ModelTransform.compose`):

```
correction = T(nudge) · Ry(yaw) · Rx(pitch) · Rz(roll) · cm
cm         = R(180° about Y) · S(effScale) · T(−anchorPoint)
world      = anchorWorld · correction
```

with translation carried as ENU `moveEastM / moveNorthM / moveUpM` folded into `nudge` via
`ArFrames.enuToAnchor`. Rotation is three separately stored degrees (`yaw`, `pitch`, `roll`). This is
the "three independent accumulated Euler-angle deltas" representation the assignment forbids: it has
no single composition, no exact inverse across all three axes, and no proper pivot/scale algebra.

### 3.2 The replacement — GeoKit types, no new in-app math

Milestone A introduces **one** authoritative in-app representation backed entirely by GeoKit. No new
quaternion, matrix or transform mathematics is written in the app.

- **User/designer adjustment** → `io.github.pennstatecs.geokit.geometry.PivotAdjustment`
  (pivot + proper 3D rotation `Rotation3` + uniform positive scale + translation, all in the working
  frame). Absolute↔incremental via `PivotAdjustment.frameIncrement` / `modelIncrement`; composition
  via `then`; exact inverse via `inverse`; re-pivot via `aboutPivot`.
- **Rotation** → `io.github.pennstatecs.geokit.geometry.Rotation3` (unit quaternion, **authoritative**).
  Euler angles are produced only for display/input via `Rotation3.toEuler(EulerSequence.YAW_PITCH_ROLL)`
  and consumed only via `Rotation3.fromEuler(...)`. They are never stored as the source of truth and
  never accumulated.
- **Full placement chain** → `io.github.pennstatecs.geokit.georef.ModelPlacementPipeline` with the
  canonical stage roles `EMBEDDED_TRANSFORM → MODEL_UNITS → MODEL_AXES → GEOREFERENCING →
  MODEL_ADJUSTMENT → REGISTRATION_CORRECTION → TARGET_PLACEMENT`. Composition reads right-to-left and
  works relative to a **working origin** so site-sized values keep nanometre resolution even over a
  projected grid.
- **Composition / normals / bounds** → `io.github.pennstatecs.geokit.geometry.Affine3`
  (`composite`, `applyNormal` via cofactor, `transformBox`, `rebased`).
- **Frame flip** → `io.github.pennstatecs.geokit.ar.frame.ArFrames` is the single place for the
  anchor EUS ⇄ ENU conversion (`east=+X, up=+Y, north=−Z`).

### 3.3 Conventions (fixed; grounded in the library API)

These are set by the GeoKit libraries and do not change:

1. **Quaternion ordering:** scalar-first `(w, x, y, z)`, canonical sign (non-negative `w`).
   `Rotation3.apply(v) = R·v`; `fromQuaternion(w,x,y,z)`.
2. **Multiplication / composition order:** right-to-left, `(a * b).apply(v) == a.apply(b.apply(v))`,
   consistent across `Rotation3`, `RigidTransform3`, `SimilarityTransform3`, `Affine3` and the
   pipeline's stage fold.
3. **Matrix layout at the ARCore/Filament boundary:** column-major `float[16]`
   (`homogeneousColumnMajor()`), translation in elements 12–14 — the layout `ArFrames` and
   `android.opengl.Matrix` already use.
4. **Source → target direction:** every transform maps *source* frame to *target* frame; a placement
   chain maps model-local → working-frame (relative to the working origin) → absolute target.
5. **Working origin:** a target-frame point near the site; all stages from `GEOREFERENCING` onward act
   on offsets from it. Rebasing via `ModelPlacementPipeline.withWorkingOrigin` /
   `Affine3.rebased` preserves every model point's absolute position.
6. **Pivot frame:** the working (ENU, metres) frame. The model-adjustment pivot is the model's
   reference point expressed there.
7. **Coordinate conversion vs physical adjustment:** kept distinct (`PlacementStageKind`). A user move
   is a `MODEL_ADJUSTMENT` (physical); a registration refinement is a `REGISTRATION_CORRECTION`
   (coordinate conversion). They are never merged, so refining georeferencing later does not silently
   move the model.
8. **Precision types:** geodetic / accuracy maths in `Double`; only the final renderer matrix narrows
   to `Float` at the `float[16]` boundary.

### 3.4 Parity obligation

The renderer's existing output is pinned bit-for-bit by `ModelTransformGoldenTest` (app, Robolectric)
and `ModelTransform` mirrors `android.opengl.Matrix` operation-for-operation. The authoritative
representation must **reproduce the current composition** before any cutover: Milestone A adds a
parity test proving the `PivotAdjustment`/`Affine3` path yields the same `float[16]` (to float
rounding) as `ModelTransform.compose` for the same yaw/pitch/roll/scale/nudge, so the migration is
provably behaviour-preserving rather than a blind rewrite of field-tested code.

---

## 4. Scope boundaries (deferred, per assignment §25)

Not touched by this effort: automatic authoritative geographic placement UI, new import formats,
LandXML operator workflows, terrain/earthwork UI, live tracking/drift, multi-model streaming, new GNSS
receiver functionality, broad visual redesign. GNSS coordinate capture and receiver lifecycle are **not**
modified because the placement architecture is changing.

**Deferred follow-up (maintainer, 2026-12-04):** replace the button-panel model-move controls with
direct gesture manipulation (drag to translate, two-finger twist to rotate, pinch to scale, about the
model pivot), built on `AuthoritativePlacement`'s incremental `PivotAdjustment` composition. A UX change
to field-tablet controls, to be done conservatively on-device after this placement branch merges; not
part of Milestones A–G.

---

## 5. §18 — Android runtime-API guard

A plan for a permanent automated check that catches unsupported Android runtime APIs in GeoKit (the
`Math.fma` minSdk-24 blind spot fixed in PR #51) is recorded in
[§6](#6-android-runtime-api-guard-plan) and will be expanded; implementation is lower priority than the
placement milestones.

---

## 6. Android runtime-API guard plan

_(to be detailed — candidate approaches: Animal Sniffer against the Android API-24 signature set in the
`libs` build; a lint/ktlint rule denylisting `java.lang.Math.fma`/`Math.multiplyFull`/etc. not present
below minSdk; a desugaring-aware check. Must run in the `libraries` CI job with no Android SDK.)_

---

## 7. Device verification

The field tablet (SM-X940, serial `R5GL82C2R6X`) is connected over USB for this session, so the
rendering/placement paths are checked on device rather than left JVM-only.

Done:
- Debug APK built and installed on the tablet; app launches with no crash and `MainActivity` renders.
- **Milestone D verified on device** (place-cube AR, indoors): a placed asset renders at its anchor
  and move / rotate / scale / tap-to-pick all behave as before the cutover. The renderer composition
  path is identical for the test cube and a coordinate-linked GLB, so this exercises the cutover; a
  coordinate-linked model outdoors under RTK remains a useful additional spot-check but is not
  required to trust the change (its behaviour is pinned equal by `AuthoritativePlacementTest`).

Future, device-gated slices (not in this session, see §8–§9): applied 3D registration and its
persistence (B), and undo–redo on the deferred gesture controls (C).

## 7.1 Milestone B sequencing

The earlier deferral of Milestone B was **reversed by the maintainer (2026-12-05)**: the canonical
placement is now the application's actual source of truth rather than waiting on a richer-than-yaw
producer. It is implemented as the coherent slice **B1–B3** (durable type → DB v18 migration →
authoritative read/write), detailed in **§11**, independent of the yaw-only *apply* policy. The
canonical save/render path's **on-device verification** (place/move/save/reopen a coordinate-linked
model and confirm the stored placement reloads identically) is a pending on-tablet slice; JVM /
Robolectric parity and the full unit suite are green.

---

## 8. Registration (Milestones E/F)

The existing registration is deliberately a **heading (yaw) + ENU translation** solve, with horizontal
scale reported only as a discrepancy diagnostic (`RegistrationAssessment.Result.horizontalScaleDiscrepancyPpm`)
— never applied, because tilting or stretching a gravity-referenced surveyed model to fit noisy control
is a control/units error, not a real correction.

`AdvancedRegistration` (app `ui/openinar/placement`) adopts the full-3D GeoKit calibrators on the same
weighted control correspondences:

- **E — `RigidCalibration`** (weighted Horn quaternion + Gauss–Newton): a proper 3D rotation +
  translation, **bridged into the anchor East-Up-South working frame** as a geokit-core `RigidTransform3`
  (`R' = F·R·Fᵀ`, `t' = F·t`, `F` the ENU→EUS basis change), ready to drop into
  `AuthoritativePlacement.registrationCorrection` when/if apply is enabled. A `tiltDeg` diagnostic
  reports how far the fit tilts the vertical off a pure heading (≈0 when level).
- **F — `SimilarityCalibration`**: the uniform scale, reported in ppm with the caller's acceptance range
  and handedness resolution — **acknowledged, never applied**.

**Maintainer decision (2026-12-04): registration apply stays yaw-only.** So `AdvancedRegistration` is a
calculation/diagnostic layer; it changes nothing in the live apply path
(`RegistrationComposition.delta` → journaled `ModelMove`), and field behaviour is unchanged.
`AdvancedRegistrationTest` pins that the rigid fit is a strict generalisation of the heading fit
(horizontal control → identical mapping, `tiltDeg ≈ 0`), recovers a known 3D rotation and a known
scale, and that the ENU→EUS bridge is exact to 1e-9. Wiring the 3D correction through the renderer and
persisting it (with Milestone B) remains a future, device-verified slice, gated on that decision being
revisited.

---

## 9. End state (this session)

Delivered and on `feature/ar-phase2-advanced-placement-integration` / draft PR #52:
- **A** authoritative `AuthoritativePlacement` representation (GeoKit-backed; no in-app transform maths).
- **B** `CanonicalPlacement` persisted (DB v18, existing data frozen), reconstructed by `resolve` and
  composed onto by the save — the live read/write source of truth (B1–B3, §11). Coordinate backup now
  carries the canonical columns (B4); scalar columns kept as a consistent transitional mirror, removed in B5.
- **D** renderer + picking routed through it, **device-verified** on the SM-X940.
- **E/F** full-3D rigid + similarity registration computed as diagnostics (apply yaw-only by decision).

Intentionally not done, with rationale above: **C** (already built), applied 3D registration, the
gesture move-controls redesign (deferred follow-up card), and Milestone B's scalar-column removal
(B5, §11.6). **Not touched:** GNSS capture, receiver lifecycle, NMEA. Phase 2 advanced
placement is therefore **substantially integrated** — the authoritative representation is live and is
now the persisted source of truth, verified through calculation, rendering, picking and the save path;
applied 3D registration and the legacy-storage removal remain future slices. This is **not** a claim
that Phase 2 is complete.

---

## 10. Milestone G — cleanup

Milestone B began the removal; it is **staged**, not complete:
- the **stored source of truth is now `CanonicalPlacement`** (DB v18, §11): `resolve` reads it and the
  save composes onto it. The legacy scalar columns remain only as a consistent **transitional mirror**
  for the serializers that reconstruct placement losslessly from scalars — a derived view, not a second
  authority — and are dropped in **B5** (DB v19).
- `AuthoritativePlacement.fromLegacy` still bridges a (now canonical-derived) `ModelPlacement` into the
  renderer matrix and backs the `MIGRATION_17_18` freeze and the legacy-row read fallback; it retires
  from the production read path in B5, and the render path drops its Euler round-trip when the renderer
  consumes `CanonicalPlacement` directly (deferred, §11.4/§11.6).
- `ResolvedModelTransform` is reduced to a **pure diagnostic helper** for the renderer's log fields
  (`anchorPoint` / `effScale` / `nudge`); the behaviour-critical transform is single-sourced through
  `AuthoritativePlacement`, so this is not a parallel placement path.

Final verification: the full `:app:testDebugUnitTest` suite is green on the branch (the pre-existing
`ModelTransformGoldenTest`, `CoordinateConverterGoldenTest` and all other tests pass unchanged),
confirming A/B/D/E/F introduced no regression, plus the new canonical, migration and save-path tests. Draft PR #52 carries the branch; CI runs the libraries + android jobs on each
push. The maintainer decides when to mark the PR ready and merge — this work does not merge itself.

---

## 11. Milestone B — authoritative placement persistence

The maintainer **reversed the Milestone B deferral (2026-12-05)**: the canonical placement is now the
application's actual source of truth — persisted, reconstructed and used — not a parallel set of unused
columns. This is independent of the registration-apply policy (still yaw-only, §8): the *representation*
can carry full 3D rotation, uniform scale and translation even though the current *apply* path exercises
only yaw + ENU translation. Delivered as one coherent slice, **B1–B3**.

### 11.1 The durable representation — `CanonicalPlacement` (B1)

`app.surrealar.ui.openinar.placement.CanonicalPlacement` is the one durable placement type: a proper
unit-quaternion `Rotation3`, a uniform positive `scale`, and an East-Up-South `translation`, built on
geokit-core's `SimilarityTransform3` / `PivotAdjustment` — **no quaternion or matrix maths in the app**.
It persists as eight `Double` columns (`modelQuatW/X/Y/Z`, `modelAdjScale`, `modelAdjEusXM/YM/ZM`). It
does **not** store a pivot (an absolute similarity is pivot-free; a pivot is an operator-selected
manipulation reference, not an intrinsic property) and it does **not** store the derived renderer base:
auto-normalisation, the origin preset, the 180°-about-Up flip and the global/render scale are
reconstructed at runtime from the model bounds + retained origin metadata (durable vs derived state is
kept separate; physical scale is not folded into normalisation). `AuthoritativePlacement.fromCanonical`
combines the durable adjustment with that derived base and is proven equal to the legacy composite;
`applyMove` composes a proper rotation (`Ry(Δyaw)·R`) rather than accumulating a Euler angle, so it
generalises past yaw without drift.

### 11.2 Frame convention (item 19)

The adjustment is expressed **entirely in the AR anchor East-Up-South (EUS) frame** (`east=+X, up=+Y,
north=−Z`, `ArFrames`) — the frame the renderer consumes, so the golden render path performs zero basis
conversion. ENU⇄EUS conversion happens exactly once, at the ENU boundaries (operator move input via
`applyMove`, and registration). The eight columns are stored in this one convention, so a placement is
never written in one frame and read in another.

### 11.3 Persistence and migration (B2, DB v18)

`MIGRATION_17_18` adds the eight nullable canonical columns and **freezes every existing model-linked
placement** into them using the real historical rotation order (`resolve` → `CanonicalPlacement
.fromResolved`), so installed survey data is preserved — never cleared or silently reinterpreted;
coordinates with no model are left unset. The migration is verified by comparing **transformed model
points** (not stored fields) in both `MigrationsRobolectricTest` and the instrumented `MigrationTest`.
The v18 schema JSON is exported by the configured Room tooling, not hand-written. The legacy scalar
columns are retained this version as a read fallback.

### 11.4 Reconstructed and used (B3)

- **Read:** `ModelPlacement.resolve(coordinate, model)` reconstructs rotation / scale / move from the
  canonical columns when present (scalar fallback for a legacy row), so the renderer and every consumer
  render from the canonical placement. The origin preset / offsets / vertical offset stay scalar
  metadata (they are model-anchoring inputs to the derived base, not part of the canonical adjustment).
  The reconstruction is lossless for every placement the app can currently produce.
- **Write:** `SaveModelMoveUseCase` composes each move onto the point's authoritative base canonical
  and writes the canonical columns as the authority; `OpenInARViewModel` derives the base from the save
  journal, so the field-tested renderer and live-move/gesture controller are untouched.
- Read and write move **together**: a save writes the canonical columns the renderer reads, so a saved
  move is never ignored. Routing the renderer to consume `CanonicalPlacement` directly (dropping the
  Euler round-trip on the render path, item 8) is a later step, deferred to keep the live-move path
  unchanged in this slice.

### 11.5 `withWorkingOrigin` rebasing (item 18)

`AuthoritativePlacement.withWorkingOrigin` no longer silently returns a possibly-inconsistent placement
when a rebase cannot be represented: it rebases the pivot's similarity and rebuilds via
`PivotAdjustment.fromSimilarity` with the pivot shifted by the origin delta, preserving absolute
positions under nonzero pivot, rotation, scale and repeated rebasing (pinned by `AuthoritativePlacementTest`).

### 11.6 Transitional scalar mirror and remaining slices

The legacy scalar columns (`modelYawDeg`, `modelScale`, `modelMove*`) are still written on save as a
**consistent, non-authoritative mirror** of the canonical placement — they agree to the AR pipeline's
working precision (the canonical is mm-exact `Double`; the scalar is independently mm-rounded), with
the canonical authoritative on read. This keeps the not-yet-migrated recovery journal, registration
archive and coordinate backup working unchanged. It is a derived view, not a second authority.

- **B4 (landed):** coordinate backup (`CoordinateBackup`) now exports and re-imports the eight canonical
  columns (`modelQuatW/X/Y/Z`, `modelAdjScale`, `modelAdjEusXM/YM/ZM`), so a backup round trip preserves
  the authoritative placement instead of silently dropping to the scalar mirror on restore. Decode is
  backward compatible — a backup written without these keys reads as null and falls back to the scalar
  fields via `CanonicalPlacement.fromColumns`, so `SCHEMA_VERSION` is unchanged
  (`CoordinateBackupFidelityTest`). The other save/restore surfaces needed no canonical column: the
  recovery draft (`RegistrationPlacementDraft`) serializes live gesture-edit state (a `ModelMove` plus a
  `ModelPlacement` base) on the out-of-scope move-controls path and reconstructs losslessly for the
  currently producible yaw+translation placements; the registration archive (`RegistrationArchive`)
  snapshots `CoordinateEntity` anchors — which already carry the canonical columns — plus the
  registration-input placement; and the save receipt (`PlacementSaveReceipt`) is commit-audit metadata
  with no placement payload.
- **B5:** drop the scalar columns (DB v19 — freezing any remaining model-linked row that
  has no canonical columns first, and writing canonical on model assignment so no un-mirrored row is
  created), remove `fromLegacy` from the production read path (migration-only), and retire the scalar
  placement fields. This completes Milestone G for placement storage.

Device verification of the canonical save/render path on the SM-X940 (place / move / save / reopen a
coordinate-linked model and confirm the stored placement reloads identically) is a pending on-tablet
slice; JVM / Robolectric parity and the full unit suite are green.

## 12. Milestone B5 — canonical finalization (progress)

B5 removes the legacy scalar placement from the architecture. It is split into coherent, independently
green slices. Two have landed and are pushed to PR #52; the physical schema removal is scoped below as
the remaining work, deliberately not rushed into the tail of a session because it is an irreversible
table-rebuild migration against the maintainer's installed field DB plus ~20 intent-encoding tests.

### 12.1 B5.1 — canonical is the live render authority (landed)

The renderer now consumes `CanonicalPlacement` directly; the quaternion → Euler → quaternion round-trip
is gone from the render path (§6, §8). `ResolvedPlacement` carries the canonical placement + anchoring
metadata to the renderer, and `ResolvedPlacement.correctionMatrix` builds the `float[16]` straight from
the quaternion via `AuthoritativePlacement.fromCanonical` — double precision is preserved through the
placement maths and narrowed only at the renderer's final matrix boundary. `CanonicalPlacement.readColumns`
classifies a row's eight columns into a typed `ColumnState` — `Present` / `Absent` / `Incomplete(n)` /
`Invalid(reason)` — so a torn or corrupt record is surfaced (`statusReason`, renderer skips the model)
and can never silently become a made-up placement (§9). `ArFilamentRenderer` keeps `ModelPlacement` only
as a non-authoritative change-detection/preload key. The decisive guard is
`ResolvedPlacementTest.cutover_matrixEqualsLegacyPath`: the canonical render matrix is bit-for-bit the old
`fromLegacy(scalar)` matrix across a fixture grid, so no model point moves.

### 12.2 B5.2 — every write path writes canonical as authority (landed)

Because the render path now prefers the canonical columns, a write that touched only the scalar fields
would be ignored (a stale quaternion would win). `CanonicalPlacementWrite` adds `withCanonicalFromScalars(model)`
(freeze the current scalar pose + model defaults into the eight canonical columns, ignoring any
pre-existing canonical columns — via `PlacementResolution` + `CanonicalPlacement.fromResolved`, no app-side
quaternion maths) and `withPlacementCleared()`. Routed through it:

- **Manual edit** (`EditCoordinateDialogFragment`): a scale/yaw/pitch/roll edit refreezes canonical from
  the edited scalars (and clears all placement columns when unlinked).
- **Model assignment** (`CoordinateDetailFragment.linkModel`): freezes the model's **current default**
  pose into the coordinate's canonical columns at assignment — the §13 model-default inheritance policy:
  a placed model keeps its pose when the shared model default is later edited; only future assignments
  pick up the new default. Unlink (`removeLink`) now clears the canonical columns too.
- **Readiness one-tap fix** (`ModelReadinessRepository`): `ROTATE_UP_AXIS` changes pitch (a canonical
  rotation), so it refreezes canonical; the origin-preset and vertical-offset fixes touch only anchoring
  metadata and leave canonical untouched.

`SaveModelMoveUseCase` already wrote canonical authoritatively (B3). Full openinar + readiness suite green
(485 tests), golden/parity matrices unchanged.

### 12.3 Remaining work — DB v19 scalar-column drop (B5.3, scoped, not yet done)

The seven superseded scalar columns — `modelScale`, `modelYawDeg`, `modelPitchDeg`, `modelRollDeg`,
`modelMoveEastM`, `modelMoveNorthM`, `modelMoveUpM` — are now a transitional mirror only; the runtime
reads and writes canonical everywhere, and backup already carries canonical (B4). Dropping them is one
atomic slice (entity field + domain field + mapper + migration + every reader must change together).
Precise plan for the next session:

1. **Migration `MIGRATION_18_19` (table rebuild, not `DROP COLUMN`).** minSdk 24 has no reliable
   `ALTER TABLE … DROP COLUMN` (SQLite 3.35 / Android 12+ only), so rebuild `coordinates`: create the new
   table from the regenerated `19.json` DDL (all columns **except** the seven), `INSERT … SELECT` the kept
   columns, drop the old table, rename, and recreate the three indices (`rtkStatus`, `icon`,
   `horizontalAccuracyM`). **Freeze stragglers first**, exactly as `MIGRATION_17_18` does: for every
   model-linked row with scalar placement but no canonical columns, resolve via `PlacementResolution.resolve`
   → `CanonicalPlacement.fromResolved` → write the eight columns, so no placement is lost before the drop.
   Retain the anchoring columns (`modelPlacementOrigin`, `modelOriginOffset*M`, `modelVerticalOffsetM`) and
   the eight canonical columns. No survey field (lat/lon/alt/quality) is read or written.
2. **Regenerate the schema JSON through Room** (`exportSchema = true`, bump `@Database(version = 19)`) —
   build so `app/schemas/.../19.json` is emitted by the Room tooling; copy its `coordinates` CREATE TABLE
   verbatim into the migration. Do **not** hand-write the schema artifact.
3. **Remove the seven fields** from `CoordinateEntity` and domain `Coordinate`; drop their two mappings in
   `CoordinateMappers`.
4. **Reader cutover (main):** `ModelPlacement.resolve` (base no longer reads scalar overrides — scale/
   rotation/move come from canonical, anchoring from the kept columns + model defaults);
   `SaveModelMoveUseCase` (remove the scalar-mirror writes and the scalar fallback in `baseCanonicalOf`);
   `CoordinateModelPlacementDetails` (UI reads `displayEulerDeg()`/`scale`/translation from canonical);
   `ValidateCoordinateForSaveUseCase`, `DataHealthChecker`, `TestAnchorController` (scalar reads → canonical).
5. **Backup:** decide whether to bump `CoordinateBackup.SCHEMA_VERSION` (B4 kept it unchanged by reading
   canonical-or-scalar; once scalars are gone, the scalar keys become import-only legacy).
6. **Tests:** update the ~20 unit files + `androidTest/MigrationTest` that construct coordinates with the
   seven columns (notably `SaveModelMoveUseCaseTest`, `CoordinateUpdateByIdRoomTest`, `CoordinateMappersTest`,
   `ModelPlacementTest`, the backup tests) to express placement via canonical columns, preserving each
   test's intent. Add an `18→19` migration test that **compares transformed model points** pre/post (never
   field equality), matching the `MIGRATION_17_18` test style, to prove no model moved.
7. **Then B5.6:** make `AuthoritativePlacement.fromLegacy` migration/test-only (remove from the production
   read path) and retire `ResolvedModelTransform` where unused (§29–31).

Full verification for the drop slice: `:app:testDebugUnitTest`, `:app:assembleDebug`, `compileReleaseKotlin`,
`lintDebug`. The canonical architecture is already the runtime read/write authority (12.1–12.2); this slice
removes the redundant legacy storage and APIs.
