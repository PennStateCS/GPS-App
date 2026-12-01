# AR registration validation

Reviewed the registration and solver development notes, architecture boundaries and previous precision-placement validation. GeoKit owns translation, heading, robust fitting, observability, covariance, coverage, residual and site diagnostics. The Android layer owns renderer verification, configured criteria, archive/history, draft and placement persistence. Focused fixture families include CalibrationDiagnostics, RegistrationAssessment, RegistrationComposition, HorizontalControlCoverage, CheckResidualDiagnostics, RegistrationSiteDiagnostics, RegistrationPreview, RegistrationArchive, RegistrationHistory and RegistrationModelProvenance.

Independent vertical fixture derivation uses Up differences 1 m and 5 m with relative weights 3 and 1. The weighted correction is 2 m. Residuals are −1 and +3 m, so conditional variance is (3 × 1 + 1 × 9) / (4 × 1) = 3 m². An independent 6 m observation retains a 4 m residual regardless of its assigned weight. Horizontal residuals remain visible. The renderer composition produces zero horizontal and yaw deltas for a pure Up translation. The save regression separately checks exact preservation of stored East/North and yaw/pitch/roll/scale.

The saved-placement verifier evaluates identity residuals at the stored pose and refuses an outstanding save. The archive rechecks live inputs and model identity before publishing asynchronous work. Draft input retains roles and weights and the worker coalesces pending writes per anchor. Interrupted application status represents an unconfirmed outcome. Restoring draft pairs requires revalidation and recalculation.

## Permanent heading save

The persisted yaw increment is 0.1°. For a maximum 0.05° rounding error, an independent Python calculation evaluated the chord `2 * r * sin(radians(0.05) / 2)` with `r` measured horizontally from the rotation axis.

| Lever arm | Maximum yaw-only displacement |
| --- | --- |
| 10 m | 8.727 mm |
| 100 m | 87.266 mm |
| 500 m | 436.332 mm |
| 1,000 m | 872.665 mm |

Changed horizontal offsets can independently contribute up to 0.707 mm of 2D millimetre rounding. These are arithmetic effects of storage, excluding tracking, reference, survey, geometry, and floating-point errors. Verify saved placement against independent checks at the intended radius. No acceptance limits were altered.

## Heading storage precision correction

Following the original report, the save helper now preserves the stored Double yaw and adds the Float session correction without decimal rounding. It normalizes to (-180, 180], retains unchanged yaw exactly, and uses the shared placement resolver fallback for invalid stored yaw. Manual rotation steps and millimetre translation rounding are unchanged. Room already stores yaw as Double/REAL, so no migration is needed. Renderer and session state remain Float; reopening can differ from the preview by normal floating-point rounding, which is not a physical accuracy guarantee. Added tests for fractional edits, repeated opposite edits, wrap, invalid inputs, a kilometre lever-arm comparison, and Room read-back. New tests and CI pending; earlier passing CI does not validate this correction.
