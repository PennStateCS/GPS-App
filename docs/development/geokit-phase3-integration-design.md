# Integration of the GeoKit foundations into the app — design

Status: **design only**. No app code was changed on this branch. This document orders the integration of the
foundations on this branch into the Android app, by roadmap phase (1 model interaction stabilization, 2 precision
placement and survey registration, 3 authoritative georeferenced model integration, 4 advanced registration and
tracking, 5 professional surveying and construction tools, 6 large-scale and multiple-model AR), so that each step can be verified on a device before the next begins.
None of the library capabilities have been verified on a device.

## 1. Principles

1. **Libraries stay Android-free.** GeoKit modules do not depend on the Android SDK. The app adapts; the library does
   not.
2. **One change of behaviour per step.** Each step is behind a setting or a debug flag until a device check passes.
3. **Unavailable is a result, not a crash.** Library calls return typed results (`PlacementPlan.Blocked`,
   `PlacementPlan.Unavailable`,
   `TerrainElevation.Multiple`, `CorridorSectionIssue`, `RansacTermination.NO_MODEL`). The app shows them; it does not
   substitute a default.
4. **No new accuracy claims.** Every number shown is a residual, a conditional statistic or a bound, labelled as such.

## 2. Integration sequence

| Step | Roadmap phase | App change | GeoKit API | Device verification needed | Depends on |
|---|---|---|---|---|---|
| 1 | 1 | Detect the format of an opened file from its content; warn on extension mismatch | `FormatDetection` | Open each supported file type from the Android file picker, including a mislabelled one | — |
| 2 | 1 | Route the three inline EUS⇄ENU flips through `ArFrames` (refactor, no behaviour change) | — | Existing registration verification passes unchanged | — |
| 3 | 3 | Validate a model's georeferencing before rendering; show errors and warnings | `GeoreferenceValidation`, `FrameCompatibility` | Models with grid, ground, local and tangent-plane georeferencing; a frame mismatch and an epoch mismatch are blocked | 1 |
| 4 | 1, 3 | Build the renderer transform from `GeoreferenceValidationResult.placementPipeline` instead of the ad hoc TRS fields | `ModelPlacementPipeline`, `PivotAdjustment`, `Affine3` | Identical placement for existing rigid models (pixel comparison); undo/redo of pivot edits | 2, 3 |
| 5 | 3 | Accept affine (non-similarity) placements for grid-length models | `PlacementPlan.LocalApproximation` | Shading and picking with non-uniform scale | 4 |
| 6 | 2 | Show registration uncertainty as a footprint ellipse | `CalibrationUncertaintyBridge` | Ellipse orientation and size against the residuals of a real control set | 4 |
| 7 | 4 | Offer robust registration when there are six or more control pairs | `RobustGeometricFit.rigid` | Field control set with a deliberately wrong pair | 4 |
| 8 | 6 | Tile large models | `MeshTiling`, `MeshPartitioning`, `LodMath` | Seams, memory and frame rate on target devices | 4, 5 |
| 9 | 5 | Import LandXML surfaces and alignments; show stations, offsets and cut/fill against a surface | `LandXml`, `Alignment3D`, `TerrainSurface`, `Corridor` | A real LandXML export from the design package used on site | 1 |
| 10 | 5 | Export points and lines as GeoJSON | `GeoJsonWriter` | Round trip through a GIS package | — |
| 11 | 4 | Report drift-rate uncertainty in diagnostics | `CorrelatedTrend`, `SerialCorrelation` | Logged anchor poses from a long session | — |

Steps 1, 2, 10 and 11 are independent and low risk. Steps 3 to 7 are the placement core and must be done in order.
Steps 8 and 9 are larger features and need their own design review.

## 3. Data that must be added or persisted

- **Georeferencing provenance** (`GeoreferenceProvenance`) and the validation result with each placement, so a later
  review can see which warnings were accepted.
- **The pipeline stages**, not only the composite matrix, so that a placement can be audited and replayed: embedded
  transform, units and axes, georeferencing, adjustment, registration correction.
- **Working frame and epoch** of the GNSS session at placement time.

Room schema changes are out of scope for this branch. They need a migration plan of their own.

## 4. Testing strategy

- **JVM (already present):** the library tests listed in the foundations report, including the ABI dumps.
- **App unit tests (to add with each step):** pure adapters, such as converting a pipeline composite to the
  Filament column-major matrix through `ArFrames`, tested against fixed inputs.
- **Instrumented and device tests (manual for now):** each row in the table above. A step is complete only when its
  device check is written up in `docs/verification/` with the device, build, site and results.

## 5. What remains blocked or open

- **IFC georeferencing against the specification.** The buildingSMART documentation hosts were unreachable from the
  development environment (workstream K; on the final retry the network proxy refused them with HTTP 403). The existing IFC reader behaviour is unchanged and its mapping was not
  re-verified against the specification text.
- **Geoid for vertical placement.** Needed whenever a model uses orthometric heights.
- **Frame transformations** between the GNSS frame and a model's frame are not part of this design.
