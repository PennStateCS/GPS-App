# SurReal AR — Phase 2 Advanced Placement Architecture and Integration

**Branch:** `feature/ar-phase2-advanced-placement-integration` (cut from `main` at `923538f1`, after PR #51 merged).
**Status:** Milestones A, B, D live and G complete; registration (E/F) computed as diagnostics. Final
architecture corrections (§6/§7/§8 data integrity, P3 regression) landed 2026-12-05 — see §12.5. Merge
readiness is determined in [docs/validation/ar-phase2-final-verification.md](../validation/ar-phase2-final-verification.md);
the canonical placement system is described in [docs/development/model-placement-architecture.md](model-placement-architecture.md). See §1.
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
| G | Remove superseded code + docs | **Done** | scalar placement columns dropped (B5.3, DB v19); the legacy scalar factory `AuthoritativePlacement.fromLegacy` removed (B5.6); `ResolvedModelTransform` retained only as the pure diagnostic helper + golden parity oracle (frozen geokit-ar, off the behaviour-critical path) |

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
  composed onto by the save — the live read/write source of truth (B1–B3, §11). Coordinate backup
  carries the canonical columns (B4); the legacy scalar columns were **removed in B5 (DB v19, §12.3)**, so
  canonical is now the sole placement storage.
- **D** renderer + picking routed through it, **device-verified** on the SM-X940.
- **E/F** full-3D rigid + similarity registration computed as diagnostics (apply yaw-only by decision).

Intentionally not done, with rationale above: **C** (already built), applied 3D registration, and the
gesture move-controls redesign (deferred follow-up card). **Not touched:** GNSS capture, receiver
lifecycle, NMEA. Phase 2 advanced
placement is therefore **substantially integrated** — the authoritative representation is live, is the
sole persisted source of truth (legacy scalar storage removed, B5/§12.3), and is verified through
calculation, rendering, picking and the save path; applied 3D registration remains a future slice. This
is **not** a claim that Phase 2 is complete.

---

## 10. Milestone G — cleanup

Milestone B's placement-storage cleanup is **complete** (B5, DB v19, §12.3):
- the **stored source of truth is `CanonicalPlacement`** (DB v18, §11): `resolve` reads it and the save
  composes onto it. The seven legacy scalar columns were **dropped in B5 (DB v19)** after freezing any
  remaining model-linked placement into canonical — there is no transitional mirror left.
- `AuthoritativePlacement.fromLegacy` has been **removed** (B5.6): no production code built a placement
  from scalar Euler fields (the render path consumes `CanonicalPlacement` directly since B5.1) and the
  migrations freeze via `PlacementResolution.resolve → CanonicalPlacement.fromResolved`, not `fromLegacy`,
  so it was already test-only. The two tests that used it as a convenience oracle (`ResolvedPlacementTest`,
  `AuthoritativePlacementTest`) now anchor on the retained golden oracle
  `ResolvedModelTransform.correctionMatrix` (production path) or build through `fromCanonical` directly.
- `ResolvedModelTransform` stays as a **pure diagnostic helper** for the renderer's log fields
  (`anchorPoint` / `effScale` / `nudge`, via `ArPlacementPreview`) and as the golden parity oracle pinned
  to `android.opengl.Matrix` by `ModelTransformGoldenTest`. It is a frozen geokit-ar public type off the
  behaviour-critical path (single-sourced through `AuthoritativePlacement`), so "retire where unused" is
  satisfied — it is not a parallel placement path and is deliberately kept.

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
- **B5 (landed):** dropped the scalar columns (DB v19 — freezing any remaining model-linked row that
  had no canonical columns first, and writing canonical on model assignment so no un-mirrored row is
  created), and removed the legacy scalar factory `AuthoritativePlacement.fromLegacy` (B5.6). This
  completes Milestone G for placement storage.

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
`ResolvedPlacementTest.cutover_matrixEqualsHistoricalRenderer`: the canonical render matrix matches the
historical renderer matrix (`ResolvedModelTransform.correctionMatrix`, pinned to `android.opengl.Matrix`
by `ModelTransformGoldenTest`) across a fixture grid, so no model point moves.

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

### 12.3 B5.3 — DB v19 scalar-column drop (landed, 2026-12-05)

The seven superseded scalar columns — `modelScale`, `modelYawDeg`, `modelPitchDeg`, `modelRollDeg`,
`modelMoveEastM`, `modelMoveNorthM`, `modelMoveUpM` — are **gone**. The canonical columns are the sole
durable placement; there is no transitional mirror left. Delivered as one atomic slice:

1. **Migration `MIGRATION_18_19` (table rebuild, not `DROP COLUMN`).** minSdk 24 has no reliable
   `ALTER TABLE … DROP COLUMN` (SQLite 3.35 / Android 12+ only), so `coordinates` is rebuilt: create the v19
   table (the exact DDL the Room tooling exported to `app/schemas/.../19.json`, as `coordinates_new`),
   `INSERT … SELECT` the kept columns verbatim, drop the old table, rename, and recreate all six indices.
   **Freeze stragglers first** (defensive — after v18 every model-linked row is already frozen): any
   model-linked row with scalar placement but all-NULL canonical columns is resolved via
   `PlacementResolution.resolve` → `CanonicalPlacement.fromResolved` and its eight columns written before the
   drop (`runCatching`, never aborts on a bad row). The anchoring columns
   (`modelPlacementOrigin`, `modelOriginOffset*M`, `modelVerticalOffsetM`) and the eight canonical columns are
   retained; the PK is preserved; no foreign keys; no survey field (lat/lon/alt/quality) is read or written.
2. **Schema JSON regenerated through Room** — `@Database(version = 19)`; `app/schemas/.../19.json` is the
   tooling's output (not hand-written), and the migration's CREATE TABLE is that artifact's `coordinates` DDL.
3. **Seven fields removed** from `CoordinateEntity` and domain `Coordinate`; their mappings dropped in
   `CoordinateMappers` (both directions). Torn/invalid canonical records are classified by
   `CanonicalPlacement.readColumns` (`Incomplete`/`Invalid`) and surfaced by `ValidateCoordinateForSaveUseCase`
   and `DataHealthChecker` — never silently replaced by anything.
4. **Reader/writer cutover complete, no new compatibility layer:** `ModelPlacement.resolve`,
   `SaveModelMoveUseCase` (its `baseCanonicalOf` reads only canonical columns, `?: IDENTITY`),
   `CoordinateModelPlacementDetails`, `ValidateCoordinateForSaveUseCase`, `DataHealthChecker` and
   `TestAnchorController` read placement only from canonical. No scalar-mirror writes remain.
5. **Backup:** `CoordinateBackup.SCHEMA_VERSION` stays `1`. Canonical columns are exported; the scalar JSON
   keys are now **import-only legacy** — a pre-canonical backup's scalar override is reconstructed into
   canonical only when the canonical columns are absent *and* a legacy override is present *and* the row has
   a `modelId` (otherwise there is no model default to resolve against, so no placement is created).
6. **Tests rewritten to assert through canonical, not the dropped storage** (24 files), e.g.
   `SaveModelMoveUseCaseTest`, `CoordinateUpdateByIdRoomTest`, `CoordinateMappersTest`, `ModelPlacementTest`,
   `CanonicalPlacementWriteTest`, `ValidateCoordinateForSaveUseCaseTest`, `DataHealthCheckerTest`,
   `PlacementParityTest`, the `CoordinateBackup*` suite. **Migration coverage:** `MigrationsRobolectricTest`
   runs the whole exported chain (v3…v18) through v19 on real SQLite (JVM), asserts every retained column is
   byte-identical and the seven columns are gone, and freezes a v12 scalar placement into canonical through
   the chain; the instrumented `MigrationTest.migrate18To19_…` seeds v18 (scalars + canonical) and verifies
   the surveyed position, the canonical placement (combined rotation, non-unit scale, non-zero EUS
   translation) and the anchoring metadata all survive while the seven columns drop.
7. **§14 legacy-field sweep:** the only remaining references to the seven names are legitimate — the
   historical exported schema JSONs (v10–v18), the migration SQL (the freeze step and the earlier
   `ADD COLUMN` migrations), the backup import's legacy JSON keys, accurate historical doc comments, and the
   **unrelated** AR-display `modelScale` *setting* (`ArDisplaySettings`, a per-session render scale, not a
   placement column). No production or domain code reads a dropped field.

**Verification:** `:app:testDebugUnitTest` (2530 tests green), `:app:assembleDebug`, `:app:compileReleaseKotlin`,
`:app:lintDebug`. No GeoKit library sources changed, so `-p libs test` is unaffected.

**On-device migration test — run and green (SM-X940, Android 17, 2026-12-05).** `MigrationTest` (incl.
the new `migrate18To19_…`) is instrumented (`androidx.room.testing.MigrationTestHelper`) and runs with
`:app:connectedDebugAndroidTest`. All six cases pass on the tablet (`fullChain_3To10`, `migrate9To10`,
`migrate12To13`, `migrate13To14`, `migrate17To18`, `migrate18To19_…`). Running it first required an
instrumented-test-only serialization lift: Room 2.8.5's `MigrationTestHelper` parses the exported schema
JSON with `kotlinx-serialization-json` 1.8.1, but AGP consistent resolution pinned the androidTest
classpath to the app runtime's `kotlinx-serialization` 1.7.3 (the Kotlin 2.4.21 toolchain's
serialization-bom alignment), so the helper threw `AbstractMethodError` in `createDatabase` before any
migration ran. `app/build.gradle.kts` now forces the `*AndroidTest` classpaths to 1.8.1 (APK, app runtime
classpath and the load-bearing Kotlin pin untouched — the shipped app declares no kotlinx-serialization).
The JVM `MigrationsRobolectricTest` exercises the same chain and also passes. Before upgrading the
maintainer's installed field DB to v19, take a recoverable backup (Settings → export) and restore-verify
it; do not uninstall or clear app data.

### 12.4 B5.6 — remove `fromLegacy`, confirm `ResolvedModelTransform` scope (landed, 2026-12-05)

`AuthoritativePlacement.fromLegacy` is **removed**. It was already `internal` with no production caller
(the render path consumes `CanonicalPlacement` directly since B5.1, and the v17→18 / v18→19 freeze resolves
via `PlacementResolution.resolve → CanonicalPlacement.fromResolved`), so it was purely a test oracle. The
two tests that used it now anchor on the retained golden oracle `ResolvedModelTransform.correctionMatrix`:
`ResolvedPlacementTest`'s end-to-end cutover guard (renamed `cutover_matrixEqualsHistoricalRenderer`, at the
float-vs-double bound `CanonicalPlacementTest` already uses against that oracle) and `absentCanonical…`; the
remaining `AuthoritativePlacementTest` cases build through the production `fromCanonical` path. The redundant
`fromLegacy` grid parity test was dropped — its production equivalent
`CanonicalPlacementTest.fromCanonical_reproducesTheRendererCorrection` survives and pins the same grid.

`ResolvedModelTransform` is kept deliberately: a frozen geokit-ar public type serving as the renderer's
diagnostic helper (`ArPlacementPreview`) and the golden parity oracle, off the behaviour-critical placement
path — so "retire where unused" is satisfied without removing it. No `libs/` source changed, so no GeoKit
library run was required. Verified: `:app:testDebugUnitTest`, `:app:assembleDebug`, `:app:compileReleaseKotlin`,
`:app:lintDebug`.

**Not done (future slices, unchanged):** none for placement storage — Milestone G is complete. The
v18→v19 migration is now verified on the SM-X940 (§12.3, above). Device verification of the canonical
save/render path (place/move/save/reopen a coordinate-linked model) remains (§7). The registration-apply
policy stays yaw-only (§8).

### 12.5 Final architecture corrections — data integrity + regression (landed, 2026-12-05)

The closing pass over the placement architecture, verified in
[docs/validation/ar-phase2-final-verification.md](../validation/ar-phase2-final-verification.md). The
canonical placement system is now documented end-to-end in
[docs/development/model-placement-architecture.md](model-placement-architecture.md).

- **§7 write-path integrity (`2f323143`).** A durable placement write no longer silently defaults when the
  stored canonical columns are *torn* (`Incomplete`) or *invalid* (`Invalid`). `Coordinate.canonicalWriteBase`
  returns `Usable` (a `Present` record, or an `Absent` one resolved to the caller's explicit model default)
  or `Rejected`; every write path refuses a `Rejected` base — the edit dialog prompts reset/reassign,
  `OpenInARViewModel.saveJournaledMove` and `SaveModelMoveUseCase` fail the guarded save, and
  `ModelReadinessRepository` skips the corrupt record for `DataHealthChecker` to surface. The unsafe
  `CanonicalPlacement.Companion.fromCoordinate` (which did `fromColumns(...) ?: fromResolved(resolved)`) is
  removed. This closes the hazard of promoting an unreadable historical placement into a valid-looking pose
  and discarding its EUS translation.
- **§6 migration fail-safe (`0a665601`).** `MIGRATION_18_19` records every row the freeze step *attempted*
  (model exists → the JOIN reached it) and verifies each was frozen before the scalar-column drop; a
  reached-but-unfrozen row aborts the migration (Room rolls back, v18 preserved, no default substituted).
  Total conversion means it never fires today — it is the structural net against a future non-total
  conversion. Dangling-`modelId` rows are deliberately not guarded (their inert placement drop is the
  established, byte-identity-test-pinned contract; guarding them would abort real field upgrades). An
  earlier draft of the guard keyed on `modelId IS NOT NULL` and was corrected after it broke the v19
  byte-identity test — see the final-verification report, Defects C-1.
- **§8 transaction architecture — already satisfied.** The one durable write
  (`SaveModelMoveUseCase.saveJournaled` → `CoordinateRepository.commitPlacementInGeneration`) already
  persists the complete canonical adjustment (quaternion + scale + EUS translation) with `updatedAt`,
  atomically with the operation receipt and its generation binding. The scalar columns are gone (v19), so
  there is no second representation to keep in step; the payload is complete by construction. No change
  made; documented and test-pinned.
- **P3 regression (`60801d29`).** The flaky Emlid device-lifecycle test
  (`ReceiverDeviceManagerTest`) is made deterministic by injecting the device's coroutine scope through the
  existing `newScope` seam so poll/corrections run inline (`Dispatchers.Unconfined`), removing a
  cross-thread TOCTOU. 5/5 forced reruns green. No production/connection/NMEA behaviour changed.

Verified: `:app:testDebugUnitTest` (2533 tests, 0 failures, 4 skipped), the three targeted suites, 5×
P3 reruns, and the on-device `MigrationTest` on the SM-X940 (see the final-verification report §3).
