# Phase 2 advanced registration development

Living report for the Phase 2 advanced registration work. Another engineer should be able to resume from
[Remaining work](#remaining-work).

## Repository state

| Item | Value |
|---|---|
| Baseline `main` | `174a92d1cc1df5197b417cd504cea0a4bd62d849` (merge of PR #47; PR #47's last head `2d8d4606`) |
| Session 1 branch | `feature/ar-phase2-advanced-registration`, head `898598fd`, draft PR [#48](https://github.com/PennStateCS/GPS-App/pull/48) → `main` |
| Session 2 branch | Stacked development branch of draft PR #49, a strict fast-forward of `898598fd`, draft PR [#49](https://github.com/PennStateCS/GPS-App/pull/49) → `feature/ar-phase2-advanced-registration` (stacked) |
| Other branches | `feature/ar-phase2-registration-finalization`, `feature/ar-phase2-registration-quality` (merged history; untouched) |

Session 2 work is stacked on #48 in a separate branch instead of being appended to #48's branch. Because it is a fast-forward, a maintainer can fast-forward `feature/ar-phase2-advanced-registration`
to it, or merge #49 into #48's branch. Nothing was merged into `main`. No branch was force-pushed or deleted.

`libs/ARCHITECTURE.md` governs module ownership: alignment mathematics belongs in
`geokit-ar`, while wording, thresholds tuned in the field, persistence and UI stay in the app.

## Feature inventory

Based on source and tests as of session 2, not only on earlier reports.

| Capability | Status | Where | Verification |
|---|---|---|---|
| Translation, heading, vertical, robust registration, independent checks, residuals | Implemented and verified | `RegistrationAssessment`, `RegistrationQuality`, `RegistrationVerticalAlignment` | PR #47 CI and official report; GeoKit tests rerun in session 2 |
| Recovery drafts, undo/redo, journaled placement transactions, receipts, generation-scoped ids, history events | Implemented and verified (host) | `RegistrationPlacementDraft`, `RegistrationHistory`, Room v17 | PR #47 CI; physical interruption tests outstanding |
| Full 3D rigid solver (weighted Horn + Gauss–Newton polish), uncertainty, rotational observability | Implemented and verified | `RigidCalibration`, `RigidCalibrationDiagnostics` | 30-case weighted Kabsch fixture (`rigid.txt`): identity, axes, near/exact 180°, random quaternions, noisy, weighted, ECEF offset, planar, nearly collinear, collinear, coincident, reflected, ambiguous; Monte Carlo |
| 3D similarity solver (positive scale, proper rotation, explicit scale range, planar handedness flag) | Implemented and verified | `SimilarityCalibration` | 10 SVD fixtures, 80 seeded rotations with holdouts |
| Control geometry assessment per model | Implemented and verified (GeoKit) | `ControlGeometryAssessment` (session 2) | 13 tests incl. independent hat-matrix reference |
| Geometry guidance in existing workflow | Implemented and verified (host/CI) | `RegistrationAssessment.Result.geometry`, `RegistrationGeometryGuidance`, diagnostic report, archive field | GeoKit local; app via PR #49 CI |
| Transform comparison | Implemented and verified (GeoKit) | `TransformComparison`, `ComparableTransform` (session 2) | 7 tests |
| History record comparison (read-only) | Implemented and verified (host/CI) | `RegistrationRecordComparison`, history dialog "Compare…" | 7 Robolectric tests via PR #49 CI |
| Rigid/similarity registration modes in the app | Not implemented (deliberately) | — | See [Advanced placement](#advanced-placement-integration) |
| Scale correction with operator acknowledgement | Not implemented | — | Depends on advanced placement |
| Candidate control assistance (advisory) | Implemented and verified (host/CI) | `ControlCandidateAssistance`, `RegistrationCandidateSuggestions`, Details → "Suggest control points" | 9 GeoKit tests, 4 app unit tests |
| Physical AR tracking, field repeatability, interrupted saves on device | Blocked by hardware | Production paths exist | Tablet, ARCore, GNSS receiver |

The unchecked 2B3–2B5 boxes in `ar-phase2-precision-registration.md` predate the merged recovery, history and
storage work. The source and `docs/validation/ar-phase2-finalization-official-validation.md` supersede them.

## Task table

| Task | Priority | Status | Implementation | Verification | Commit |
|---|---|---|---|---|---|
| Phase 2 inventory | 1 | Completed and verified | This report | Source review | `f0ac5b0`, this update |
| Full 3D rigid registration | 2 | Completed and verified | Pre-existing `RigidCalibration` | Fixture suite rerun locally | baseline |
| Similarity registration | 3 | Completed and verified | `SimilarityCalibration` | Local GeoKit + PR #48 CI | `2d5c8f9` |
| Control geometry assessment | 4 | Completed and verified | `ControlGeometryAssessment` | Local GeoKit, ABI, consumer | `ac6f463` |
| Geometry guidance in app (existing modes) | 4/6 | Completed and verified | Report section + archive field | PR #49 CI | `89fba31` |
| Advanced modes in app | 5 | Deferred | Architecture review below | — | — |
| Verification report expansion | 6 | Completed and verified | `RegistrationVerificationReport` over the archive record; algorithm version and build revision archived | 5 Robolectric tests via PR #49 CI | `d65ce73`, `62d9451`, `5aa2888` |
| Transform comparison (GeoKit) | 7 | Completed and verified | `TransformComparison` | Local GeoKit, consumer | `ba5ac0a` |
| History comparison (app) | 7 | Completed and verified | `RegistrationRecordComparison` | PR #49 CI | `b9149d8` |
| Provenance auditing | 8 | Completed and verified | `RegistrationProvenanceImpact` in the revision audit | PR #49 CI | `5093555` |
| Candidate assistance | 9 | Completed and verified | GeoKit ranking + app suggestions dialog | GeoKit local; app via PR #49 CI | `60fec5c`, `d1ef86b` |
| Model footprint in diagnostics and suggestions | 4/9 | Completed and verified | Bounding-box corners from `ModelCoordinateResolution` | GeoKit local (ar 250, consumer 34); PR #49 CI | `c0087b6` |
| Performance review | 10 | Completed and verified | `ControlGeometryAssessment` split for JIT compilation; faster neighbour search | Local GeoKit, ABI, consumer; timings below; PR #49 CI | `adf8e05` |
| GeoKit helper review (move reusable AR maths out of the app) | 10 | Completed and verified | `ScreenRay`, `CameraOptics`, `ArFrames.invert`/`cameraPosition`, `ControlPointCalibration.fitVertical`, `HeadingMath.normalize180` | GeoKit local, ABI, consumer; PR #49 CI | `13b275e` |

## Engineering decisions

### Geometry assessment: information matrix in centred, normalized parameters

Alternatives considered: (a) heuristic scores from spreads and counts; (b) per-model leave-one-out solves;
(c) the linearized least-squares information matrix. Option (c) was chosen because it is the quantity that determines
both identifiability and the propagated parameter variance. It differs per model automatically: collinear controls
identify heading but not a full rotation, and vertical-only separation identifies translation but not heading. It
also yields reliability measures that surveyors already use.

Around the weighted source centroid, with coordinates divided by the weighted RMS radius ρ, the normal matrix is
block-diagonal. Σωu = 0 removes the translation coupling, and [u]×ᵀu = 0 removes the rotation–scale coupling. The
translation block is I₃, and the heading and scale entries are 1. The rotation block is T/ρ², with eigenvalues
1 − λₖ/ρ², where λₖ are the principal second moments. So relative conditioning is 2/3 for an isotropic network, ½ for a
square and 0 for collinear controls, which makes the reported numbers interpretable.

- *Local redundancy* is the smallest eigenvalue of I₃ − ωᵢAᵢN⁻¹Aᵢᵀ (Baarda reliability). Zero marks a critical control:
  removing it makes the model unidentifiable, and its errors cannot appear in residuals.
- *Prediction amplification* is √(tr(A(x)N⁻¹A(x)ᵀ)/3), a geometry-only dilution relative to the centroid. For heading
  it is √(1 + r²/(3ρₕ²)).
- Defaults are policy, not standards: conditioning 0.01, local redundancy 0.3 (geodetic rule of thumb), footprint
  amplification 2 (about 3ρₕ for heading), azimuth gap 180°, clustering 5 % of extent. The app passes defaults today.
- Planar networks are not rejected for rigid fits. For similarity fits they are flagged only because handedness
  becomes unobservable.

### Transform comparison

Rotations are compared via the geodesic angle of R_B R_Aᵀ, computed as atan2(‖vee(R−Rᵀ)‖, tr R − 1). This is accurate
near 0° and 180°. Near 180° the axis comes from the dominant column of R + I. Euler angles are never subtracted.
Positional differences are reported as displacements of the same source points, b(x) − a(x). These do not depend on
the origin; rotation and translation components alone do.

### History comparison without placement reconstruction

Archived records do not store the renderer's auto-normalized bounds, so rebuilding a full model-to-ENU matrix from an
archive would be speculative. Each archived residual is target − predicted, so predicted = target − residual. The
displacement of the same model point between two registrations is therefore computable exactly from archived data,
for controls whose reference id and model-local point agree. Records are not compared numerically when the following
differ: model id or SHA-256, anchor provenance (exact value comparison already used by restore), frame description or
epoch policy. Scale, pitch/roll, origin preset, criteria and app-version differences are reported as notes.

### Candidate assistance

Each candidate is an existing survey point with an approximate model-frame position: its anchor-ENU coordinate,
mapped back through the calculated heading correction when there is one. Each candidate is assessed as an extra fit
control with `ControlGeometryAssessment`. The ranking is lexicographic so that it stays explainable:

1. makes the model solvable;
2. removes critical controls;
3. conditioning gain;
4. lowest-redundancy gain;
5. footprint-amplification gain.

Gains 3–5 count only when they fix a current weakness under the criteria, and gains under 1 % are ignored. Without
that rule every candidate looked useful, because any extra point raises redundancy. Candidates that fix nothing are
suggested as checks, farthest from existing controls first, or omitted when clustered. A clustered candidate is
suggested as a fit only if it makes the model solvable or brings every formerly critical control up to the minimum
local redundancy. A test showed that a 1 mm neighbour otherwise appears to "remove" criticality.

The app ranks for the heading model and only considers points that:

- pass the pairing provenance checks;
- lie within 1 km of the anchor (at most 200 points);
- are not the anchor itself.

The suggestions dialog states that proximity is not a correspondence. Nothing is paired.

### Verification report

The archive record is the report model. The JSON export is the record itself, the residual CSV is derived from it,
and `RegistrationVerificationReport` now renders it as a human-readable report. Saved archives and history records
can therefore be reported later, and the three formats cannot disagree. The report covers:

- status (calculated, not applied), calculation time, methods, registration algorithm version, archive and geometry
  assessment versions, app version and build revision;
- model id and SHA-256 fingerprint, anchor identity and provenance, coordinate frame and epoch policy, and the
  placement the solution was calculated against;
- each control's identity, role, relative weight, snap, epoch gap and observation provenance;
- residuals before registration, then for each solution its parameters and per-point residual vectors, under
  separate headings for calculated fit quality and independent validation (a solution without checks is stated to be
  unvalidated), conditional uncertainty, leave-one-out results and acceptance-criteria outcomes;
- network geometry, scale discrepancy and the per-model conditioning assessment, verbatim diagnostics, the configured
  criteria and fixed limitations.

Two additive archive fields were added without changing the archive version: `registrationAlgorithmVersion` (an app
constant, incremented when a change can alter results for the same inputs) and `buildRevision`. GeoKit is an included
build of this repository, so the build revision identifies the GeoKit code too. History comparison notes differing
algorithm versions. The residual CSV gained a trailing `relative_weight` column; columns are only appended. Every field
is read optionally, so older archives produce a report with missing items marked "not recorded", and unknown future
finding types are shown verbatim.

The report is available from "Share verification report" in the calibration archive menu and from "Report" in a
calibration history entry. Both warn that it contains precise surveyed coordinates. No PDF generator was added.

### GeoKit AR review: helpers moved out of the app

A review of the app's AR code looked for reusable maths that should live in GeoKit, following `libs/ARCHITECTURE.md`
(mechanism in GeoKit; wording, thresholds and policy in the app). Added to GeoKit and adopted by the app:

| GeoKit addition | Replaces in the app |
|---|---|
| `ArFrames.invert` (4×4, double precision, null when singular) and `ArFrames.cameraPosition` | Two inline camera-position and `Matrix.invertM` blocks |
| `screenRay(view, proj, x, y, w, h)` | Tap unprojection duplicated in `correspondenceRay` and `modelAtScreen` |
| `projectBoxToScreen` with `ScreenBox.contains(x, y, slack)` | The 8-corner projection loop in `modelAtScreen` |
| `CameraOptics.fieldOfViewDeg`, `projectionFieldOfViewDeg` | FOV formulas in the AR debug optics. The projection FOV is now exact for an off-axis principal point (it used 2·atan(1/p₀)) |
| `ControlPointCalibration.fitVertical` (`VerticalFit` with conditional Up sigma) | The vertical-only solve in `RegistrationVerticalAlignment`, which keeps the acceptance checks and wording |
| `HeadingMath.normalize180` (GeoKit Core) | `SaveModelMoveUseCase.normalizeDeg` and `TransformComparison.wrap` now delegate |

Left in the app on purpose: the control-pair manager and model picking depend on GeoKit Models types (mesh points,
rays, snapping), and GeoKit AR may not depend on GeoKit Models. Overlays, dialogs and report text are wording.
`GeoAnchorGate`, `ArViewQuality` and the plane-fill constants are field-tuned policy. Depth occlusion reads ARCore
frames. The renderer already delegates its bounds and placement maths to GeoKit.

### Provenance impact classification

The revision audit (`RegistrationRevisionAudit`) already reported *whether* a saved draft or snapshot still matches
the database. It did not say what a mismatch means, so a timestamp-only re-save and a moved anchor looked the same.
`RegistrationProvenanceImpact` now classifies each inspected record, most severe first:

| Impact | Cause | What remains usable |
|---|---|---|
| Not applicable | Model bytes or model link changed; model or anchor missing | Nothing: archived model-local points may not lie on the same geometry |
| Re-confirm controls | A reference was deleted, or its position, antenna height, frame, epoch or method changed | All other controls |
| Recalculate | Anchor position or basis changed, or the saved placement differs from the one the solution used | Model-point correspondences; the solution is obsolete |
| Metadata only | Accuracy, RTK status or capture time changed | Positions and residuals; relative weights may deserve review |
| None | No relevant change | Everything |

Provenance fields are compared one at a time with the same exact value comparison that restore uses. Drafts with an
unknown or stale database generation are at least "recalculate", because their session placement may rest on values
that have since changed. The audit's findings and their counts are unchanged, and restore policy is not relaxed:
restore still refuses any provenance change. The classification only explains the findings in the storage report.

### Advanced placement integration

`ModelPlacement` has scale, yaw, pitch and roll fields. However, `ModelMove`, its recovery draft and the journaled
placement transaction payload encode only an ENU translation plus yaw. `RegistrationComposition.delta` composes only a
`HeadingTransform`. Applying a rigid or similarity solution therefore requires these changes:

1. A move representation carrying a proper rotation (quaternion) and an explicit, acknowledged scale.
2. Room schema and transaction-receipt changes, with a migration test.
3. Renderer composition and verification for tilt.
4. Undo/redo and draft replay for the new payload.

Rotation must not be stored as Euler deltas. This is a data-integrity-sensitive change that cannot be validated
without Android builds here and would need device checks. It was deferred rather than shipped as a partial mode. The
GeoKit solvers, geometry assessment and comparison are ready for it.

### Performance of geometry assessment and candidate ranking

Candidate ranking re-runs the full geometry assessment once per candidate, on a background dispatcher in the app.
It was measured on desktop HotSpot (JDK 21, same container), heading model with an 8-corner footprint and 3 checks,
random controls in a 100 m square. Each figure is the mean of three repetitions after two warm-up repetitions, from one run per configuration. These are
desktop-JVM timings, not device measurements; a tablet will be slower.

| Fit controls | Candidates | Rank before | Rank after | One assessment before | After |
|---|---|---|---|---|---|
| 5 | 200 | 41 ms | 22 ms | 0.24 ms | 0.12 ms |
| 20 | 200 | 68 ms | 38 ms | 0.30 ms | 0.15 ms |
| 100 | 200 | 358 ms | 102 ms | 1.5 ms | 0.73 ms |
| 500 | 200 | 3.45 s | 0.57 s | 18 ms | 2.8 ms |
| 500 | 1000 | 16.2 s | 2.4 s | — | — |

A stack-sampling profile put 75 % of the time in the O(n²) nearest-neighbour loop. Replacing nested `hypot` with a
square root of summed squares gained only about 20 %. A run with HotSpot's huge-method limit disabled was 4–7×
faster, which showed that most of `assess` was not being compiled: it inlined every local helper into one very
large method. The neighbour search, information matrix, design block and projection are now private functions. The
neighbour search compares squared distances on primitive arrays, takes one square root per point, and falls back to
an exact distance for any pair whose squared distance overflows or underflows. Results are unchanged: all existing
tests pass, and a new test compares neighbour distances with an exact reference at 1 m and 1e-150 m scales. ART also
declines to optimize very large methods, so the split should help on devices; that has not been measured.

## Numerical verification

| Algorithm | Configuration | Expected | Observed / tolerance | Result |
|---|---|---|---|---|
| Geometry: conditioning | Square (planar), octahedron | ½, 2/3 | within 1e-14 | Pass |
| Geometry: leverage | 40 seeded weighted networks × 4 models | Σ leverage = parameter count | within 1e-9 | Pass |
| Geometry: vs independent reference | 25 networks, half at 4e6 m offsets, uncentred Gauss–Jordan hat matrix | leverage and local redundancy | within 1e-8 (dimensionless) | Pass |
| Geometry: invariance | 6e6 m translation, rotation, weights × 1e-30; full 3D rotation for rigid | unchanged | 1e-9 / 1e-10 | Pass |
| Geometry: amplification | Heading, square at corners and 20× corners | √(1 + r²/(3ρₕ²)) | 1e-12 / 1e-10 | Pass |
| Transform comparison | Arbitrary axes, 1e-9° to 180°, ×8 each | angle | 1e-12 + 1e-12·θ deg | Pass |
| Transform comparison: axis | as above | axis | 1e-15/sinθ + 1e-12 (input roundoff/sinθ); 1e-6 near 180° | Pass |
| Transform comparison: pivot | 3° about a pivot, r = 10, 30 m | 2r sin(1.5°) | 1e-9 m | Pass |

Rigid and similarity verification from session 1 remains valid (see git history of this file at `898598f`).

## Build and test results

Environment: Linux, JDK 21, Gradle 9.6.0 wrapper. Maven Central returned intermittent HTTP 429. Builds were retried
until dependencies were cached; no failure was caused by code. There is no Android SDK (`dl.google.com` is blocked by
the environment's network policy), so app compilation and tests rely on PR CI.

| Command | Result |
|---|---|
| `./gradlew -p libs test checkKotlinAbi publishAllPublicationsToLocalTestRepository` (head `d1ef86b`) | Pass. core 561 (1 skipped), ar 249, gnss 564 (4 skipped), models 266 (4 skipped), emlid 268 (1 skipped), jvm-smoke 2 |
| `./gradlew -p libs/consumer-check test` | Pass, 34 tests |
| PR #49 CI run [47280331142](https://github.com/PennStateCS/GPS-App/actions/runs/47280331142) on `29ba081` | Pass: Android unit/Robolectric tests, lint, debug assembly; GeoKit JVM, ABI, consumer |
| PR #49 CI run [47281681828](https://github.com/PennStateCS/GPS-App/actions/runs/47281681828) on `1c05a67` (adds candidate assistance) | Pass: same jobs |
| PR #49 CI run [47284155101](https://github.com/PennStateCS/GPS-App/actions/runs/47284155101) on `c0087b6` (adds model footprint) | Pass: same jobs |
| PR #49 CI run [47285524166](https://github.com/PennStateCS/GPS-App/actions/runs/47285524166) on `5093555` (adds provenance impact) | Pass: same jobs |
| PR #49 CI run [47289014155](https://github.com/PennStateCS/GPS-App/actions/runs/47289014155) on `35b5cdd` (adds performance changes) | Pass: same jobs |
| PR #49 CI run [47349532813](https://github.com/PennStateCS/GPS-App/actions/runs/47349532813) on `d65ce73` (adds verification report) | Fail: Android app compile error (nullable call); fixed in `62d9451` |
| PR #49 CI run [47350067132](https://github.com/PennStateCS/GPS-App/actions/runs/47350067132) on `62d9451` | Fail: one report test expected the wrong check-control label; test corrected in `5aa2888` |
| PR #49 CI run [47351585011](https://github.com/PennStateCS/GPS-App/actions/runs/47351585011) on `13b275e` (adds report fixes and GeoKit helper moves) | Pass: same jobs |

Release compilation, Room migration instrumentation and connected tests were not run in session 2.

## Known issues

- PR #48's head lacks session 2 work. Fast-forward or merge #49 first.
- The model footprint is the mesh's axis-aligned bounding box (8 corners), not its hull. It overstates the extent of
  irregular models, so footprint findings are conservative.
- `RegistrationRecordComparison` compares records only with the same archive `VERSION` (1).

## Remaining work

1. Advanced placement (Priority 5), following the four steps above. Physical-device validation is required.
2. Field validation from the official validation report's checklist (tablet, ARCore, GNSS).
