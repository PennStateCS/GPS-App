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

## Phase 2B2 — background archive processing

- Archive capture snapshots the controller's pair membership and referenced coordinate records on the main thread, then builds the JSON on `Dispatchers.Default`.
- Archive restoration parses/reads on IO and performs validation and controller reconstruction on `Dispatchers.Default`; it rechecks model hash/revision, anchor and reference inputs before replacing the live session.
- History creation uses the same snapshot/background-serialization pattern. In-flight guards prevent repeated save, export or restore work, and the model file is rehashed after computation before publishing results.
- Long archive loops and file hashing have cooperative cancellation checkpoints; added a regression for cancelled serialization.
- Added a regression that mutating the live controller after snapshot creation does not change the archive payload and that snapshot membership cannot be cleared through the exposed list.
- First CI run on `ba96f328c82c8b6bb948fc8aa15100d0d067dca4` (`46520524415`): Android unit tests passed; GeoKit JVM tests, ABI check, and standalone consumer passed. Android lint found a single `SuspiciousIndentation` error in `RegistrationArchive.kt`, which has been corrected; lint and APK assembly need rerun.

## Test results

- `git diff --check`: passed.
- Targeted command `./gradlew :app:testDebugUnitTest --tests 'app.surrealar.ui.openinar.GeometryIndexBudgetTest' --tests 'app.surrealar.ui.openinar.ModelPickTest' --tests 'app.surrealar.ui.openinar.ControlPointCorrespondenceManagerTest'`: blocked before Gradle startup because the Gradle 9.6.0 distribution is not cached and `services.gradle.org` is unreachable from this environment. No test result is claimed.
- A standalone arithmetic check of `GeometryIndexBudget.buildLimits`' formula confirmed effective caps scale with available budget (8 MiB → 25,845 vertices / 38,767 triangles; 48 MiB → 173,531 / 260,297). This is a formula sanity check, not a substitute for the unit test.
- B1 tests could not execute locally for the same Gradle distribution download blocker; the full Android unit-test step subsequently passed on CI run `46518817851`.

## Device/field validation

No tablet benchmarking, Android runtime capture, or field-survey validation has been performed for this branch. Physical tablet work remains with the independent benchmark effort.

## GitHub Actions

- Run `46518817851` on commit `dd0b312093026a76d241baf5c21d5b9cc1a96748`: GeoKit tests, ABI checks and published-consumer checks passed; Android unit tests passed. Android lint and debug APK assembly were still running at the time of this update.
- Run `46520524415` on commit `ba96f328c82c8b6bb948fc8aa15100d0d067dca4`: Android unit tests and GeoKit/JVM checks passed; lint failed on one indentation diagnostic, corrected locally. Debug APK assembly did not run because CI stopped after lint.

## Commits

- `db8916917549cf2aee86ecff5c39fac6d40ebdb5` — Phase 2 roadmap and Phase 2A geometry feedback.
- Phase 2B1 implementation commit: `dd0b312093026a76d241baf5c21d5b9cc1a96748`.
- Phase 2B2 implementation commit: `ba96f328c82c8b6bb948fc8aa15100d0d067dca4`.

CI run [46522288181](https://github.com/PennStateCS/GPS-App/actions/runs/46522288181) passed Android unit tests, lint, debug APK assembly, and GeoKit JVM, ABI and consumer checks on `50c8e3c`.

The draft checkpoint regression covers role restoration, changed model hash rejection, and explicit clearing. The draft stores no placement correction or calculated solution. Draft validation is pending CI.

CI run [46528434356](https://github.com/PennStateCS/GPS-App/actions/runs/46528434356) passed on the draft recovery commit `acbdca0`. The export cleanup follow-up removes unshared files after failure or cancellation and prunes expired share copies at startup and before export.

CI run [46533272844](https://github.com/PennStateCS/GPS-App/actions/runs/46533272844) passed on export cleanup commit `b51f4a9`. The history follow-up adds coverage for interrupted status, preservation of the stored record, and deletion after the attempt ends.
