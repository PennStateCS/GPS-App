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

## Follow-up: horizontal network coverage and extrapolation

- Compute independent check coverage against the unweighted horizontal convex hull of fit controls in both source/model and target/survey frames. The diagnostic uses normalized local coordinates, a monotone-chain hull and logarithmic fan-triangle lookup; it does not add a quadratic per-check scan.
- Warn when checks are outside the network, or when a meaningful coverage polygon cannot be formed. Outside checks can be valuable; the warning is advisory, not an acceptance failure. Boundary tolerance is a floating-point calculation allowance, not field accuracy. This is extent, not statistical leverage, uncertainty or proof of independence.
- Six new regression methods: exterior/boundary/permutation, triangular vs bounding-box coverage, degenerate geometry, projected-size offsets and vertical independence, grid comparison against independent octagon inequalities, and separate model/survey coverage in registration assessment.
- CI run 46543033275: GeoKit JVM, ABI and consumer checks passed for the preceding commit (891f0824); Android job was in progress when checked. New coverage work is pending CI.

## Follow-up: signed independent-check residual diagnostics

- Add unweighted signed mean ENU check residuals (target minus corrected source), with warnings on horizontal magnitude or absolute vertical mean exceeding the existing operator-specified check RMS limit. This is a comparison scale only, not a new acceptance criterion; two or more checks are needed. A mean does not prove a systematic error or identify its cause. Equal influence prevents a low assigned weight from concealing a directional discrepancy.
- Warn if either horizontal or vertical check RMS worsens despite non-increasing 3D RMS. No additional fitting, tilt, scale, height-type conversion or datum correction is applied.
- Six new regression methods cover hand-derived signed means with unequal weights, opposite residuals, one check, component deterioration, extreme finite residuals and the assessment integration.
- CI run 46543748302: GeoKit JVM tests, ABI and published consumer passed for 1133b456; Android unit tests were still running. New changes await CI.

## Follow-up: site-scale sensitivity, weak geometry, scale-like residuals and weights

- Report first-order heading-only conditional 1-sigma displacement at 100 m and 1 km from the weighted fit centroid when the illustrative 1 km contribution exceeds the existing parameter sigma criterion. These are not physical error bounds; report the farthest independent check's existing propagated parameter sigma when it exceeds the configured criterion outside the weighted RMS radius.
- Count unavailable heading leave-one-out fits and explicitly report the existing 128-control computation cap. Warn on configured angular uncertainty exceedance. These are advisory and never establish field accuracy.
- Estimate an equal-weight horizontal radial residual trend in ppm from independent checks, with common translation eliminated, in the corrected model axes. At least three checks and the existing minimum RMS spread are required. A positive slope means the surveyed check pattern expands relative to the corrected model. This is separate from the existing fit-network radius-ratio scale discrepancy; it neither proves a scale error nor applies scale. Report it only if its illustrative uniform-scale displacement at 100 m exceeds the existing check RMS criterion (a comparison scale, not a new acceptance rule). Rotation, deformation, correspondence error, or reference mismatch can also contribute.
- Normalize relative weights in covariance computation while preserving absolute inverse-variance behavior, reject unrepresentable relative weights. Existing solver and robust weighting remain in place. Before wiring operator weights into Android, keep equal defaults, validate finite positive values, explicitly separate relative importance from GNSS uncertainty, preserve weights across archive/draft/restore and role changes, and invalidate calculations/previews on edits. No arbitrary weight ranges or new acceptance policy imposed here.
- Eight new regression methods cover small-angle sensitivity, signed scale trends, translation/tangential separation, large offsets/rotation, insufficient spread, weak held-out geometry, long lever arms, independence of fitting, and common weight rescaling.
- CI run 46544185587: GeoKit JVM/ABI/consumer job passed for f09cff3a; Android job was still running when inspected. New changes await CI. Do not repeatedly push while the full validation is underway.

## Android follow-up: weights, quality report, archives and provenance

- Operator-assigned relative weights now editable from control-point details (Actions). Default remains 1. Finite positive values accepted, no inferred GNSS inverse variances. Pair snapshots include the weight, so stale solve/preview checks invalidate changed results; drafts persist it and archives restore numeric positive values. Older app versions deliberately reject non-unit archived weights, although the v1 shape is unchanged.
- New grouped diagnostic report separates model/reference provenance, network geometry, conditional uncertainty, check patterns and configured criteria. Existing detailed calculation and preview safeguards remain.
- Archive provenance comparison is order-independent, with exact keys, numeric values and types (numeric strings rejected). Added weighted fit/check/robust/uncertainty archive round trip, CSV formula-injection fixture, invalid weight and provenance tests, draft weight test and preview invalidation.
- Use GeoKit's bounded prepared-reference and declaration readers off the UI thread before calculation. Known prepared models must match anchor frame/epoch/output axes and the current registry; unprepared declared and invalid models are refused. Unknown/legacy models remain usable with explicit unverified-provenance advisory. This chooses exact prepared epoch compatibility, not the approximate seven-day survey-control policy; no frame transformation or origin-based authoritative placement is attempted. Physical field validation and full import/prepared-origin integration remain Phase 3.
- Vertical-only alignment evaluation: useful for independently adjusting elevation while retaining horizontal placement. A future explicit candidate would minimize sum(w*(targetU-sourceU-dU)^2) over FIT controls only, with dU the weighted mean and E=N=heading=0. Check residuals retain horizontal components; vertical fit/check quality should be presented separately without hiding 3D failures. Conditional covariance must use a one-parameter model and 1-D residual variance with n-1 degrees of freedom (unavailable for n=1), not reuse the 3-parameter translation covariance. Axis locks, history/archive schema, preview verification, height provenance and criteria semantics need dedicated integration tests. Do not ship a pretend vertical solution by zeroing horizontal components of the existing fit or applying tilt/scale. Recommend explicit evaluation with the surveyor before introducing new acceptance policy; no vertical-only production candidate in this commit.
- CI run 46544616275: GeoKit JVM/ABI/consumer passed before this follow-up; Android job was in progress. All Android changes here require CI and physical tablet validation. This commit touches the parent branch's registration UI/archive files, so inspect integration conflicts with any parallel lifecycle work before merging.

- Added four targeted Android/Robolectric or JVM regression methods for undeclared vs prepared model metadata, supported frame alias, frame/epoch/axes mismatch, invalid/unprepared declarations, and preservation of all grouped diagnostic and acceptance messages. Minimal GLB JSON fixtures test metadata parsing only, not renderability. These tests also await CI.

## Vertical-only alignment, acceptance and stored-placement verification

- Added an explicit vertical-only registration candidate. Delegate the weighted Up mean to GeoKit's translation solver on vertical projections, evaluate the original full ENU fit and check observations. Conditional Up sigma uses one estimated parameter, weighted vertical residuals, and n-1 degrees of freedom; unavailable for one fit control. No heading, horizontal, scale or tilt change.
- Retain existing configured 3D fit/check RMS, maximum individual check error, independent check count and parameter sigma criteria. Heading sigma does not apply to the vertical candidate; missing Up uncertainty is a failure. Existing enforced/advisory acknowledgement and renderer verification/locks apply. Other candidates fail closed if their quality object is absent. Robust nonconvergence remains unavailable for application.
- Carry the vertical candidate from the immutable solve snapshot into calculation, details, preview, history and optional archive/CSV sections; v1 archive control restoration remains backward-readable. Added focused regression source for weighting, conditional uncertainty, locks and read-only verification; full validation intentionally deferred at owner's request.
- Added explicit Verify saved placement command: requires a live renderer snapshot and no session/pending placement difference; evaluates current stored fit/check residuals without refitting, rechecks state after background work and does not assert parameter uncertainty or field accuracy. User can restore controls from archive/draft before verifying. Existing save quantization (mm, 0.1 degree yaw) remains unchanged; large lever arms may magnify rounding, so verify after save. Follow-up precision-save policy needs owner review.
- Recheck state after archive/export final I/O. Local immutable historical saves are labeled as such if state changes; stale share operation is cancelled and its temporary file cleaned up. Model metadata I/O moved to IO dispatcher.
- Integration: this branch already includes all seven lifecycle commits of parent 311519f7. Parent and main remain untouched; draft PR #38 is the integration boundary. Do not merge unvalidated code into main. No full test/build/physical validation performed in this work package.

- Follow-up integration safeguards: saved-placement verification rejects outstanding pending saves even when offsets happen to equal the database row. Registration drafts now coalesce pending writes per anchor with one serialized worker; a clear supersedes queued older snapshots and load flushes its pending anchor checkpoint. This preserves process-scope ownership without retaining an unbounded sequence of obsolete edits to a single anchor. No validation executed by request.
