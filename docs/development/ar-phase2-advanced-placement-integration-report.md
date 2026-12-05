# SurReal AR — Phase 2 Advanced Placement Architecture and Integration

**Branch:** `feature/ar-phase2-advanced-placement-integration` (cut from `main` at `923538f1`, after PR #51 merged).
**Status:** in progress — foundation (Milestone A) under construction.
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
| B | Persistence + Room migration | **Deferred** | No producer of richer-than-yaw placement this session (apply is yaw-only, gesture controls deferred); migrate when 3D-apply or gesture controls land |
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

## 7.1 Sequencing note

Milestone **B (persistence + Room migration)** is intentionally **not** done yet: the stored columns
already round-trip everything the current app produces (yaw + ENU move + scale), and the authoritative
representation's extra capacity (full 3D rotation, adjustment scale, pivot, a non-trivial registration
correction) is not yet written by any path. Adding schema columns before a producer exists would be a
migration for unused fields. B therefore follows **E/F** (registration that emits full 3D rotation /
scale) or a richer move interaction — whichever first produces placement data beyond yaw + ENU.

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
- **D** renderer + picking routed through it, **device-verified** on the SM-X940.
- **E/F** full-3D rigid + similarity registration computed as diagnostics (apply yaw-only by decision).

Intentionally not done, with rationale above: **B** (no producer yet), **C** (already built), applied 3D
registration, and the gesture move-controls redesign (deferred follow-up card). **Not touched:** GNSS
capture, receiver lifecycle, NMEA. Phase 2 advanced placement is therefore **partially integrated** —
the authoritative representation is live and verified through calculation, rendering and picking;
persistence of richer placement and applied 3D registration remain future slices. This is **not** a
claim that Phase 2 is complete.

---

## 10. Milestone G — cleanup

No superseded code was removable this session. The new representation is **additive**:
- the legacy scalar `ModelPlacement` (geokit-ar) is still the stored/serialised representation that
  `AuthoritativePlacement.fromLegacy` bridges from — it retires only when the stored form is replaced,
  which is gated on Milestone B (and the gesture-controls follow-up);
- `ResolvedModelTransform` is reduced to a **pure diagnostic helper** for the renderer's log fields
  (`anchorPoint` / `effScale` / `nudge`); the behaviour-critical transform is single-sourced through
  `AuthoritativePlacement`, so this is not a parallel placement path.

Final verification: the full `:app:testDebugUnitTest` suite is green on the branch (the pre-existing
`ModelTransformGoldenTest` and all other tests pass unchanged), confirming A/D/E/F introduced no
regression. Draft PR #52 carries the branch; CI runs the libraries + android jobs on each push. The
maintainer decides when to mark the PR ready and merge — this work does not merge itself.
