# Phase 2C — registration solver consistency

Independent workstream based on `311519f7` of `feature/ar-phase2-precision-registration`. No Android UI, archive, draft, geometry budget, or AR lifecycle changes.

## Changes

- Conditional uncertainty linearizes at the accepted ordinary least-squares solution instead of refitting with the library's default 0.01 m heading radius.
- Leave-one-out fitting uses the caller's minimum radius directly. The previous implementation fit at the default, then performed a second guard fit, which could incorrectly refuse otherwise valid smaller networks.
- Robust heading applies the caller's minimum radius to the initial and every normalized IRLS refit. The previous final-only check could permit unsupported intermediate geometry; its unnormalized weight multiplication also differed from the solver's normalization/flooring.
- Existing public diagnostic methods retain their signatures and default 0.01 m behavior. Maximum residual remains intentionally unweighted (worst individual point); RMS remains weighted.
- Independent checks remain outside fitting and covariance; robust uncertainty remains unavailable, as before.

## Regression coverage

- Explicit radius below the public default: heading, conditional uncertainty, held-out residuals and robust result.
- Stricter caller radius: individual held-out fits are refused or accepted according to their actual geometry.
- Robust reweighting: initially admissible geometry loses spread and is rejected.
- Hand-derived weighted translation, weighted RMS, unweighted maximum residual and exclusion of a very heavily weighted independent check.

## Validation

Source review only at commit creation. Run GeoKit JVM tests and ABI/consumer compatibility via GitHub Actions. No local Gradle execution or physical-device validation claimed. No changes to production surveying acceptance thresholds.

## Next steps

Review operator-assigned control weights, archive round-trip coverage, independent registration diagnostics, and field verification separately. Keep app lifecycle work on the parent Phase 2 branch.
