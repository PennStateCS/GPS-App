# AR precision placement — surveyed model registration

How SurReal AR corrects a placed 3D model against surveyed control points, what the maths assumes,
and what the numbers do and do not mean. Companion to the verification report in
[`docs/verification/ar-precision-placement-2026-11-29.md`](verification/ar-precision-placement-2026-11-29.md).

> **Nothing in this feature establishes field accuracy.** Every figure it reports is a residual or a
> conditional statistic computed from the operator's own control pairs. Independent validation
> against survey control has not been performed.

## Workflow

Entered from the pin sheet's "Move model", then the **Precision placement** menu:

1. Select model geometry — tap the rendered model; snap to SURFACE, VERTEX, EDGE or EDGE_MIDPOINT.
2. Pair the selection with a saved surveyed reference, as a **fit** or an independent **check** point.
3. Manage control points (roles, removal).
4. Calculate registration — translation-only, translation + heading, and Huber robust heading.
5. Review residuals and quality.
6. Select a solution, which opens a **preview**.
7. Toggle corrected / original placement.
8. "Verify & apply" re-checks renderer agreement, then commits one undoable session edit.
9. Undo / redo.
10. Optionally save the placement permanently (a separate, explicit action).

## Coordinate conventions

| Frame | Convention |
|---|---|
| Authored model-local | glTF coordinates, flattened through the node hierarchy by `GlbMeshReader` |
| Renderer anchor frame | **East-Up-South**: `east = +X`, `up = +Y`, `north = −Z` |
| Survey / solver frame | **East-North-Up** metres, origin at the anchor's geodetic position |
| Geographic | WGS84 as ITRF2014; heights are **ellipsoidal** throughout |

`ArFrames` is the canonical place for the EUS ⇄ ENU flip. Three registration sites currently do the
flip inline (`RegistrationComposition`, `ModelCoordinateResolution`, `RegistrationOverlayGeometry`);
all three are numerically correct and agree with `ArFrames`, but they are a convention risk and
should be routed through it.

The renderer transform is `T(nudge) · Ry(yaw) · Rx(pitch) · Rz(roll) · cm`, where `cm` carries the
2000 m normalisation, per-model scale, global scale and the origin preset. Positive renderer `yaw`
is **counter-clockwise** seen from above. A solver heading is a **clockwise azimuth**, so the
renderer yaw delta is `−headingDeg`.

## The composition — the one piece of maths to get right

For an existing placement `p = Rm·q + n` and a correction `p' = Rc·p + t`:

```
p' = Rc·Rm·q + Rc·n + t        so        delta_n = Rc·n + t − n
```

The `Rc·n − n` term rotates the existing translation (the lever arm). **Adding the solver's
translation and heading straight onto the placement is wrong** whenever `n ≠ 0` and `Rc ≠ I`; the
error is `|Rc·n − n| = 2·|n_horizontal|·sin(|heading|/2)` — 0.175 m for a 1° correction at a 10 m
lever arm, and hundreds of metres in the general case.

`RegistrationComposition.delta` gets this right by applying the correction to `n` and differencing,
rather than hand-rolling the formula — which also makes it immune to a change in the solver's
internal parameterisation. Because `Rc` is a yaw rotation and yaw is the outermost rotation,
`Rc·Rm` is exactly a yaw addition, so pitch, roll and scale are untouched.

## Model identity and prepared provenance

Registration is keyed on `modelRevision` = `coordinateId : modelId : renderPath : fileLength :
lastModified : SHA-256(indexed bytes)`. The hash is of the exact bytes that produced both the
Filament asset and the pick index, computed off the UI thread; it is re-verified against the file on
disk before every save, restore and apply. Size and mtime are never trusted alone.

**Registration is anchor-relative and frame-agnostic by design.** The correction is solved in the
anchor's own ENU frame, so the ARCore world transform cancels out and the result is drift-free with
respect to ARCore localization. A consequence: the model's *own* georeference plays no part, and the
upstream `PreparedModelReference.placementCompatible` check is deliberately **not** consulted. Today
no AR-placed model carries real frame/epoch provenance anyway (`ManagedGlbImport` assigns a location
only to legacy-reprojected or legacy-prepared-origin models, flagged `referenceAssumed` with `LOW`
confidence; explicitly declared models get no location). **Limitation:** a datum or epoch difference
between the model and the control points is therefore absorbed silently into the reported
translation and heading. Deciding which import paths registration should support, and gating on
provenance for those, is open work.

## Acceptance criteria

Per model-linked anchor (there is no registration-project entity, and none should be added for
this): fit 3D RMS, check 3D RMS, maximum check error, minimum check count, heading sigma, parameter
sigma, robust cutoff, and an `enforce` flag. Stored in SharedPreferences and loaded
**all-or-nothing** — a record that is incomplete, unparseable or invalid is rejected outright, and
the caller falls back to an *enforcing* policy and warns, so partial corruption can never silently
relax the policy. `enforce` currently **defaults to false** (advisory). A solution that fails any
advisory criterion requires explicit acknowledgement before application; acknowledgement is recorded
in history and never bypasses renderer verification or stale-input checks. Enforced failures remain
blocking. No new numerical acceptance threshold is introduced.

## Scale discrepancy and coordinate resolution

The weighted horizontal fit-control RMS radii in model and survey frames are compared as
`(sourceRadius / targetRadius - 1) × 10^6` ppm. Independent check points do not enter this comparison.
If either radius is below the existing heading spread floor, the diagnostic is unavailable.
This is a spread-ratio indicator, not a least-squares similarity fit: picking errors, deformation,
and survey error can also change the ratio.

For a hypothetical uniform scale mismatch the displacement at source distance D from the weighted
fit centroid is `D × abs(sourceRadius - targetRadius) / sourceRadius`. The dialog and archives
report examples at 100 m and 1 km. A 1000 ppm discrepancy implies approximately 0.10 m and 1.00 m
respectively under that assumption. These are not error bounds. Check independent points across
the intended working area; a small residual inside the control network cannot establish accuracy
outside it. Registration remains rigid and never adjusts scale automatically.

Model-reference inspection displays float32 spacing at the picked local magnitude in authored
units. For example, a value of 500000 stored as float32 has spacing 0.03125 units. Interpolated
or node-transformed positions are not necessarily original float32 vertices; spacing at the
displayed magnitude is not a bound on original mesh quantization or survey accuracy.

## Uncertainty — what it excludes

The reported sigmas are **conditional** statistics from the control residuals. They exclude
systematic GNSS error, correlated observations, source-feature (picking) uncertainty, model geometry
error, epoch motion and ARCore localization drift. They are **not** a statement of AR placement
accuracy. "Zero" does not mean perfect.

**Robust registration carries no covariance.** Ordinary least-squares covariance is not valid for a
Huber M-estimator, so none is reported for the robust solution. The safeguard is that an absent
covariance always produces the failure "Conditional uncertainty unavailable", so under
`enforce = true` a robust registration can never satisfy enforced uncertainty requirements. Do not
remove it. Downweighted controls stay visible in the residual reports and are labelled
"Downweighted candidates (not proven outliers)" — a low Huber weight is not a confirmed outlier.

Heading observability is refused, not approximated, when fewer than two controls exist, controls are
coincident, the weighted RMS radius in either frame is below 0.10 m, or the cross-covariance
vanishes. Note that *collinear* controls are fine for a planar heading fit — collinearity is an
advisory coverage warning, not a refusal.

## The seven-day epoch policy is an approximation

A control point whose coordinate epoch differs from the anchor's by more than 7 days is rejected; a
smaller gap requires explicit acknowledgement. **This is an engineering approximation for static-site
work, not epoch propagation**: no plate motion is applied and no datum transformation is performed.
(The day conversion uses 366.0 days/year, so the bound is really ≈6.986 days — conservative.)

## Preview and application

The preview is **pure** with respect to the saved placement, the session movement state and the undo
history. It writes only the renderer's cached placement, and restores it on dismissal. Toggling
corrected/original is drift-free because both placements are immutable snapshots, never re-derived.

Application is gated three times — after hashing the file, after writing the history record, and by
a fresh renderer re-verification — and the commit block itself has no suspension point, so a stale
asynchronous completion is rejected rather than applied. It is **one** undoable operation. Axis
locks are all-or-nothing: a lock that would block any component nulls the whole correction rather
than applying part of it.

**Renderer agreement is checked to 1 mm.** This is a numerical consistency threshold reflecting
`Float` rounding in the render-side matrix — **not** a surveying accuracy claim and not an
acceptance tolerance. It compares the solver's signed predicted residual vectors against residuals
re-derived from the corrected renderer snapshot.

## Threading

The registration solve runs off the main thread, so the inputs are snapshotted rather than shared.
`RegistrationCalculation.snapshot(manager, resolution)` **must** run on the main thread: it reads
the mutable `ControlPointCorrespondenceManager` and resolves against the renderer's cached
placement. `RegistrationCalculation.calculate(inputs)` is pure and safe anywhere. Never pass the
manager, the renderer or a `SurveyReferenceController` into a background computation.

Because the session can change while a solve is in flight, a finished result is publishable only
while the live session still matches its snapshot — model path and id, placement, global scale,
acceptance criteria, the control pair set, the control session and a live stored anchor. If any of
those moved, the result is discarded rather than offered; it is never silently applied.

The AR overlay caches its camera-independent metric geometry behind an invalidation token: model
revision, survey frame, placement, global scale, anchor id, the control pair set (which carries
membership and fit/check roles) and the warning threshold. The previewed placement *is* the
placement in the token, so preview state is covered. Screen projection is throttled to 30 Hz on submitted frames.
**If you add an input that can move a marker, add it to the token** — and note that the cheap
validity conditions (tracking loss, anchor rebuild, vanished pose) deliberately sit above the
30 Hz throttle so a stale overlay still disappears immediately, while the expensive
`currentControlSession` check sits below it, because it stats the model file.

## Renderer submission and geometry admission

Picking uses only a successfully submitted renderer frame. A skipped submission invalidates
picking even if the last camera snapshot still exists, because scene/picking transforms may
have changed. An already projected registration overlay can be held for at most one 33 ms
projection interval on the identical frame and matching session/viewport; it is never
reprojected with pending transforms. Tracking loss, anchor reconstruction and invalid inputs
clear the overlay. Preview validity is separate from transient submission refusal, but applying
a correction still requires a submitted frame and fresh residual verification.

On-demand geometry builds reserve from currently free retained-index capacity, without
speculative eviction. BVH construction uses a scratch allowance of 72 bytes per triangle for
cached bounds/centroids. This is not a complete process memory bound: GLB parser allocations,
Filament/native resources and concurrent eager preloads still require device profiling. A large
index may be refused when free capacity is insufficient rather than evicting other models.
Construction/query parity and allocation reduction must be benchmarked in validation.

## Calibration history semantics

Private, append-only, per-anchor records under `noBackupFilesDir`. A record is written
`verified_pending_application` *before* the correction is applied, then moves to exactly one
terminal status:

| Status | Meaning |
|---|---|
| `verified_pending_application` | Verified, not committed. **On restart this means the application never completed** — it must never be read as applied. |
| `applied_session_only` | Applied to the in-session placement. Says nothing about the saved placement, and nothing about whether the correction is still in effect (it can be undone). |
| `rejected_not_applied` | A check after the record was written refused the application; nothing was applied. |
| `unreadable` | Synthetic, never written: reported for a file that cannot be parsed, so it can be deleted instead of silently consuming the 100-record cap. |

Only a pending record may reach a terminal status, so a double finalize is detectable. The recorded
verification figures are the **final** ones, taken immediately before committing. An in-memory
session edit and a file write cannot be made atomic, so the ordering is deliberate: write pending →
verify → commit in-session → finalize under `NonCancellable`. **Undo currently writes no history
event**, so the history can still show `applied_session_only` for a correction no longer in effect;
the screen says it is not proof of current placement.

## Persistence and privacy boundaries

- Calibration archives and history live in `noBackupFilesDir` — excluded from cloud backup by
  construction. Exports go to `cacheDir/registration_exports`, shared only through FileProvider on
  explicit user action.
- Ordinary diagnostics contain **only** booleans and counts for registration (calculated, fit/check
  counts, applied, archive saved/restored/rejected), all reset per session. No names, IDs, hashes,
  coordinates or residuals.
- Precise survey coordinates leave the device only through a full calibration export the user
  explicitly performs.
- All external JSON — archives, history records and coordinate backups — is parsed with the
  bounded strict validator `BoundedJson` (iterative, depth ≤ 128, duplicate names rejected).
- CSV export quoting neutralises spreadsheet formula injection.

## Known limitations

The 2026-11-29 verification report is historical; its findings table predates follow-up fixes. Current
correspondence capture checks visible foreground models, rejects duplicate model/survey locations
within its documented 1 mm separation guard, and reports why exact geometry is unavailable. The
effective vertex/triangle cap depends on the free retained-index budget, and its message is an
estimate of retained JVM geometry only, not a whole-process memory guarantee.

Remaining product limitations include: control weights are still 1.0; registration session state
does not survive process death or a `uiMode` / `locale` / `fontScale` configuration change; archive
processing and some history paths still need lifecycle and responsiveness work. See the Phase 2
roadmap and validation report for current status.

## Field testing

Use the registration checklist in §12 of the verification report. Two cautions: `connectedAndroidTest`
uninstalls the app and would erase the field data on the test tablet — use `install -r`, a separate
test `applicationId`, or an emulator; and ARCore Geospatial tracking is not fully testable in an
emulator. Keep computational verification, Android runtime verification and physical field
verification clearly separate when reporting results.
