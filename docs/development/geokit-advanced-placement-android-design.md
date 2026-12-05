# Advanced model placement in the Android app — design

Roadmap phases 2 (precision placement and survey registration) and 3 (authoritative georeferenced model
integration). Status: **design only**. Nothing here is implemented in the app. The GeoKit APIs it relies on exist and are unit
tested on the JVM; the app changes described below need on-device verification (ARCore tracking, Filament
rendering, a real GNSS receiver) before any of them can be called working. This document makes no accuracy claim.

Related: [`ar-precision-placement.md`](../ar-precision-placement.md) (the current registration workflow),
[`geokit-phase3-integration-design.md`](geokit-phase3-integration-design.md) (the order of integration),
[`geokit-phase3-6-foundations-report.md`](geokit-phase3-6-foundations-report.md) (what the library provides and how it
was verified).

## 1. Problem

Today a model is placed by a single rigid transform from its authored frame to the anchor's East-North-Up (ENU)
frame (rendered as East-Up-South). That is adequate for a small model already in a local frame. It is not adequate,
or not checked, when:

1. The model carries projected-grid coordinates (state plane, UTM) and possibly a grid-to-ground scale. A single
   rigid placement then silently drops the grid scale, the convergence angle and the Earth's curvature.
2. The model is large. Section 4 of the foundations report shows a flat ENU placement of a 100 m site is
   1.6 mm low at its corners from curvature alone, 157 mm at 1 km, and that off the central meridian the horizontal
   error of one transform grows as the square of the extent.
3. The registration is corrected from control points. The correction has an uncertainty, but there is no path from
   that uncertainty to what the user sees.

## 2. What GeoKit now provides (JVM-tested)

| Need | API | Module |
|---|---|---|
| One explicit chain from model coordinates to the working frame, with every stage named | `ModelPlacementPipeline`, `PlacementStage`, `PlacementStageRole` | core |
| Pivot-aware user adjustments (rotate or scale about a picked point) | `PivotAdjustment` | core |
| Is the georeferencing usable, and how should the model be placed? | `GeoreferenceValidation.validate` → issues + `PlacementPlan` (fail-safe: `Blocked` on any ERROR) | core |
| Are the model's frame and epoch the session's? | `FrameCompatibility` (inside `validate`) | core |
| The validated placement as a staged chain into ENU | `GeoreferenceValidationResult.placementPipeline` | core |
| How far a single transform is from the exact per-point map over the model's extent | `ExtentDistortion`, `GridLocalApproximation` | core |
| Registration uncertainty in the core transform convention, propagated to model points | `CalibrationUncertaintyBridge`, `CoreRigidUncertainty`, `FootprintUncertainty` | ar |
| Outlier-resistant registration from many control pairs | `RobustGeometricFit.rigid`, `AbsoluteOrientation` | core |
| Whether a drift estimate's uncertainty is honest under correlated tracking errors | `CorrelatedTrend`, `SerialCorrelation` | core |

## 3. Proposed placement flow

```
model file ──► format detection ──► reader ──► ModelGeoreferencing (declared or entered)
                                                   │
          GeoreferenceValidation.validate(georef, modelBox, workingFrame = FrameEpoch(frame, epoch), tolerance)
                                                   │
                                         any ERROR? ── yes ──► Blocked (show errors; diagnosticPlan for display only)
                                                   │ no
             ┌─────────────────┬──────────────────┬┴────────────────────┐
        TangentPlane   LocalApproximation   PerPointProjection   ControlRegistrationRequired
        (exact)        (one affine)         (per vertex)         (pick control)
             └─────────────────┘
                     │  executablePlan
              result.placementPipeline(workingOrigin, embedded, adjustment, registrationCorrection)
                     │
                  composite Affine3 ──► Filament transform (EUS via ArFrames)
```

1. **Detection.** `FormatDetection.detect` decides the reader from content. An extension mismatch is shown as a
   warning, not acted on.
2. **Validation before rendering.** The app calls `GeoreferenceValidation.validate` with the model's bounding box
   and the GNSS session's frame and epoch as a `FrameEpoch` (for example `FrameEpoch("NAD83(2011)", 2010.0)`). Any
   ERROR makes `plan` a `PlacementPlan.Blocked`: `executablePlan` and `placementPipeline()` return null, so the app
   cannot place the model by accident. Errors include `FRAME_MISMATCH` (different or unrecognised frames),
   `EPOCH_MISMATCH` (epochs whose possible site motion, at 0.1 m/yr, exceeds the tolerance), `EPOCH_MISSING` in a
   global or unrecognised frame, `FRAME_ENSEMBLE` (WGS 84 without a realisation), `NO_PROJECTION`, and orthometric or
   site heights on a projected grid. They are shown in plain language; `diagnosticPlan` may be shown to explain what
   would have happened, never used to place. Warnings (`EPOCH_DIFFERS`, `EPOCH_MISSING` in a plate-fixed frame,
   `NOT_AUTHORITATIVE`, `EXTENT_EXCEEDS_LOCAL_APPROXIMATION`, `WORKING_FRAME_UNSPECIFIED`) are shown and logged with
   the placement.
3. **Plan selection.**
   - `TangentPlane` and `LocalApproximation`: take `result.placementPipeline(...)`, which includes the grid → ENU map
     (convergence and combined factor), and hand its composite to the renderer as one matrix.
     `ModelPlacementPipeline.of` is not used for this: it stays in the georeferencing's target (grid) frame and does
     no validation. When `PlacementPlan.LocalApproximation.isSimilarity` is false (grid-length models,
     anisotropic scaling), the renderer must accept a general affine transform; a rotation-plus-uniform-scale node
     would drop the non-uniform part. The plan's `similarityExtraErrorM` says what forcing a similarity would cost.
   - `PerPointProjection`: the model is too large for one transform at the chosen tolerance. The app either tiles it
     (`MeshTiling`) and places each tile with its own local approximation, or declines to place it. Tiling keeps
     each tile's error within tolerance because the error grows with the square of the tile size.
   - `ControlRegistrationRequired`: the current control-point workflow, unchanged.
4. **User adjustments** are `PivotAdjustment`s about a picked point, composed as the pipeline's `MODEL_ADJUSTMENT`
   stage. This replaces ad hoc nudge, yaw, pitch and roll fields with one auditable stage that has an exact inverse.
5. **Registration correction** from control points becomes the `REGISTRATION_CORRECTION` stage. It can come from the
   existing solver (`RegistrationCalculation`) or from `RobustGeometricFit.rigid` when there are enough pairs to
   reject outliers.
6. **Uncertainty display.** `CalibrationUncertaintyBridge.toCore` converts the solver covariance; the resulting
   `CoreRigidUncertainty.footprint` gives the worst horizontal confidence ellipse over the model's footprint. The
   app shows it as a conditional statistic ("if the control is right and the errors are as modelled"), never as
   accuracy.

## 4. Renderer contract

- The renderer receives the pipeline composite (`Affine3`) in the working ENU frame, converted once through
  `ArFrames` to East-Up-South. The three inline flips noted in `ar-precision-placement.md` should be routed through
  `ArFrames` first, so that there is one conversion.
- Normals use `Affine3.applyNormal` (the inverse transpose), so non-uniform scale shades correctly.
- Large coordinates never reach the GPU: the pipeline's working origin is the anchor position, and
  `ModelPlacementPipeline.withWorkingOrigin` rebases the chain when the anchor moves.

## 5. What has to be verified on a device (not done)

1. A grid-coordinate model placed through `LocalApproximation` matches surveyed control within the stated residuals
   at a real site, with the residuals reported, not assumed.
2. The renderer handles a general affine composite: shading, culling and picking.
3. Tiled placement of a model larger than the tolerance allows: no visible seams at tile boundaries (each tile has its
   own origin) and no z-fighting where tiles abut.
4. Pivot adjustments are exactly undoable through the session edit history.
5. Frame rate and memory with tiling on the target devices.

## 6. Risks and open questions

- **Vertical datum.** `GeoreferenceValidation` treats orthometric or site heights on a projected grid as an ERROR
  (`PlacementPlan.Blocked`), because no geoid is applied.
  The app must supply a geoid model and say which one, or the model cannot be placed vertically.
- **Frame and epoch.** A frame mismatch is an error by design. Epochs are compared but not propagated: no velocity
  model is applied. Any transformation between frames must be explicit and is out of scope here.
- **Similarity uncertainty.** The uncertainty bridge covers rigid registration only; a scale-estimating
  (`SimilarityCalibration`) registration has no core-convention covariance yet.
- **Large rotation uncertainty.** The uncertainty bridge is first order. It was checked by Monte Carlo at rotation
  σ ≈ 10⁻⁴ rad; poorly conditioned control would need a second-order treatment.
- **Tracking drift.** Placement accuracy is bounded by ARCore tracking, which none of this measures. `CorrelatedTrend`
  can report a more honest drift-rate uncertainty from logged anchor poses. In the report's simulation (AR(1) noise,
  φ = 0.9) the naive 95 % interval covered the true rate in 33 % of trials and the corrected ones in 62–85 %, so even
  the corrected intervals are too narrow when errors are strongly correlated.
