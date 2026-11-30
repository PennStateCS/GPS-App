# AR Phase 2 — precision registration validation

## Baseline

- Date: 2026-11-30
- Branch: `feature/ar-phase2-precision-registration`
- Starting commit: `42883fb4c82468294a2adcde93f2330fb7781388`
- Scope: initial source/documentation reconciliation before Phase 2A changes.

## Source review

- `ModelPick` and `OpenInARFragment.captureCorrespondence` already reject exact and possible foreground occlusion. Exact mesh misses take precedence over bounding-box approximations for that model; an unindexed foreground box is treated conservatively as a possible occluder.
- `ControlPointCorrespondenceManager` already rejects duplicate reference IDs, model-local equality, resolved source locations and survey targets within 1 mm, across fit/check roles. The 1 mm guard is explicitly described in code as a separation guard, not a field-accuracy claim.
- `ModelGeometryAvailability` already distinguishes common static and transient availability reasons. The user-facing explanation for mesh limits is still framed around configured maxima, and does not expose the effective current free-budget limit.
- `RenderSubmissionState` clears pick state at each tick and only sets it on successful submission. Capture additionally checks current tracking/anchor/pose and correspondence resolution validates the selected model revision inputs. A complete cross-check of the captured snapshot identity remains open.

## Phase 2A changes

- Geometry availability feedback now distinguishes model loading from an unavailable current pose.
- Failed on-demand indexing reports the effective vertex and triangle cap used for that attempt, or reports that the retained-index budget has no room for another build. This cap is explicitly described as an estimate for retained JVM geometry, not whole-process memory.
- Updated `docs/ar-precision-placement.md` to remove historical claims about already-fixed occlusion, exact-equality duplicate detection and generic "no surface" feedback.
- No geometry budget constants or tablet settings were changed.

## Phase 2B1 changes

- History list entries now retain only scalar summary fields; the complete JSON record is read only after a row is selected.
- A list scan checks coroutine cancellation between records, sorts by timestamp descending and token ascending for ties, and truncates display strings to bounded lengths.
- Corrupt records remain visible and deletable, including files with malformed names; deletion validates a basename and refuses path traversal.
- Added coverage for a 100-record collection with 16 KiB payloads, lazy selected-record loading, deterministic tie ordering, malformed-name cleanup and an 8 MiB record.

## Test results

- `git diff --check`: passed.
- Targeted command `./gradlew :app:testDebugUnitTest --tests 'app.surrealar.ui.openinar.GeometryIndexBudgetTest' --tests 'app.surrealar.ui.openinar.ModelPickTest' --tests 'app.surrealar.ui.openinar.ControlPointCorrespondenceManagerTest'`: blocked before Gradle startup because the Gradle 9.6.0 distribution is not cached and `services.gradle.org` is unreachable from this environment. No test result is claimed.
- A standalone arithmetic check of `GeometryIndexBudget.buildLimits`' formula confirmed effective caps scale with available budget (8 MiB → 25,845 vertices / 38,767 triangles; 48 MiB → 173,531 / 260,297). This is a formula sanity check, not a substitute for the unit test.
- B1 tests have not executed locally for the same Gradle distribution download blocker. CI will be checked on the updated draft PR.

## Device/field validation

No tablet benchmarking, Android runtime capture, or field-survey validation has been performed for this branch. Physical tablet work remains with the independent benchmark effort.

## Commits

- `db8916917549cf2aee86ecff5c39fac6d40ebdb5` — Phase 2 roadmap and Phase 2A geometry feedback.
- Phase 2B1 implementation commit: pending.
