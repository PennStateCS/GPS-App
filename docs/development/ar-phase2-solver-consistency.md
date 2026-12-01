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

## Follow-up: independent site-scale and normalization coverage

- Fix the public leave-one-out diagnostic for a single control: report unavailable, not an unrelated empty-fit exception.
- Document that the maximum individual residual is deliberately unweighted, even when RMS is weighted.
- Add relative-weight scale invariance coverage for conditional covariance.
- Add independent, hand-derived end-to-end composition fixtures with a 156 m model origin offset, a 200 m placement lever arm and active 1/8000 normalization. These close explicit gaps from the original verification report without changing production renderer tolerances or scaling rules.
- All new tests await CI; no on-device results claimed.

## Follow-up: independent check and network diagnostics

- Reject duplicate fit/check identifiers and overlap at both public registration assessment entry points. Distinct identifiers do not establish physical or statistical independence; the application still owns physical correspondence validation.
- Compare robust heading against the original placement and ordinary heading using independent check RMS. Warn on increased maximum individual check error for each candidate, even when weighted RMS improves.
- Flag strongly concentrated fit/check weights (at least three observations, equivalent equal-weight count below two). This is an advisory concentration indicator, not an acceptance threshold, a redundancy estimate, or proof of independence. Actual counts and existing criteria are unchanged.
- Added six tests: robust-vs-ordinary independent checks, maximum deterioration despite improved RMS, concentrated weights, overlapping/duplicate identifiers, direct quality API overlap, and hand-derived weighted geometry/scaling invariance.
- No public signatures, Android UI files, geometry budget, or numerical acceptance criteria changed. Existing warning consumers display the additional warnings; physical validation is still required.
