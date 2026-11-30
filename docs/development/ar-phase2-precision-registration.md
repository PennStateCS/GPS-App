# AR Phase 2 — precision registration roadmap

## Baseline and branch

- Started from `main` at `42883fb4c82468294a2adcde93f2330fb7781388` (2026-11-30; Filament material-provider teardown fix).
- Working branch: `feature/ar-phase2-precision-registration`.
- `libs/ARCHITECTURE.md` and `docs/ar-precision-placement.md` are the architecture and feature references.
- Keep the branch separate from `main` and from `exp/large-heap`. Do not touch tablet configuration or geometry-memory constants without the independent physical-device benchmark.

## Objectives

Improve control-point selection and correspondence reliability first (2A), then registration lifecycle and archives (2B), diagnostics and independent validation (2C), coordinate provenance and compatibility (2D), and only then advanced placement workflows (2E). Preserve the GeoKit module boundaries and existing numerical conventions. Do not treat residuals or conditional uncertainty as field-accuracy claims.

## Current implementation status

### Initial audit — 2026-11-30

- **2A1 occlusion:** the historical gap is already addressed in current `main`. Correspondence capture checks other visible models using exact ray intersections where indexed and conservative world-AABB occlusion where exact geometry is unavailable. Ordinary selection also compares ray distance for unindexed foreground models. Existing `ModelPickTest` covers front/behind, exact and possible occlusion.
- **2A2 duplicates:** current manager rejects same-reference pairs, coincident model points and surveyed targets within a documented 1 mm separation guard; it can resolve model-local points into placed metres and rechecks separation after restore/scale changes. This guard is a numerical/network-separation safeguard, not an accuracy tolerance. Tests cover fit/check pairs and replacement.
- **2A3 availability:** geometry refusal messages now include the effective vertex/triangle cap from the on-demand build attempt, or report that no additional index fits the retained-index budget. Loading and stale/unsubmitted-pose states have separate explanations. The geometry budget constants are unchanged.
- **2A4 renderer consistency:** render submission invalidates picking on skipped frames; correspondence capture uses only the latest successfully submitted snapshot and checks tracking, visibility, current pose, geometry readiness, model revision and renderer-backed pick transforms. Existing regression coverage includes skipped/new/invalid frames, model-load generations, anchor snapshot invalidation and stale correspondence resolutions. Source audit found no current mismatch to fix.

### Work packages

- [ ] 2A — control-point selection and correspondence reliability.
  - [x] A1 historical occlusion fix verified in source and tests.
  - [x] A2 numerical duplicate guard verified in source and tests.
  - [x] A3 expose effective dynamic geometry-index limits and verify reason-specific user feedback.
  - [x] A4 complete frame/model-revision consistency source audit; existing state/revision regressions cover the identified gates.
- [ ] 2B — bounded/lazy calibration history; background archive processing; process-restorable registration session; explicit history transitions; storage lifecycle.
  - [x] B1 calibration history rows now retain only bounded summaries; selected records load on demand. Corrupt/malformed entries remain deletable, sorting is deterministic, list scans check cancellation, and tests cover 100 large records plus one maximum-size record.
  - [x] B2 archive capture/restore processing runs off the main thread from immutable snapshots, rechecks current model/session state before publication, and supports cooperative cancellation. Initial CI unit tests passed; lint found and identified a formatting issue fixed in the follow-up.
  - [ ] B3 private draft checkpoints restore control pairs and roles with explicit confirmation. Session placement and undo recovery remain open. Criteria already persist per anchor.
  - [ ] B4 history distinguishes active applications from interrupted attempts without rewriting older records. Undo, redo and saved placement events remain open.
  - [ ] B5 temporary share copies expire after 24 hours and are pruned at startup and before export. Failed or cancelled exports are cleaned up immediately. Archive and draft ownership and cleanup remain open.
- [ ] 2C — honest uncertainty and robust-fit reporting; network geometry diagnostics; independent check-point assessment; independent numerical validation.
- [ ] 2D — model georeference provenance; frame/epoch compatibility policy; GeoKit integration; complete archive provenance.
- [ ] 2E — evaluate full rigid registration integration and workflow/history improvements only after earlier foundations.

## Decisions and constraints

- Shared mathematical/geospatial/geometry mechanisms belong in the existing GeoKit module that owns them. Android UI, lifecycle, persistence, ARCore, Filament and field-tuned policy stay in the app.
- Fit controls and independent check controls remain separate. Check points must not influence fitting or covariance.
- Preserve archives and public/binary compatibility where practical. Unknown provenance remains unknown.
- Do not alter the geometry memory budget, enable `largeHeap`, or address the independent ARCore/native-heap investigations in this phase.
- Validation must distinguish host numerical/unit checks, Android runtime checks, CI, and physical surveying validation.

## Tests, validation and commits

- Added a regression for dynamic on-demand index limits in `GeometryIndexBudgetTest`.
- `git diff --check` passed. The targeted Gradle test command could not start because Gradle 9.6.0 is not cached and network access to `services.gradle.org` is unavailable; schedule GitHub CI through a draft pull request.
- Record each focused test command/result, CI result, and commit SHA below as work proceeds.
- Required eventual validation includes app and GeoKit tests, lint, debug assembly, ABI checks, JVM smoke/consumer checks, and GitHub Actions where available.

## Remaining work and continuation point

Phase 2A, B1, and B2 are implemented. On the first B2 CI run, all Android unit tests and GeoKit JVM/ABI/consumer checks passed; Android lint identified one suspicious-indentation error in the serializer, now corrected. Rerun CI to verify lint and debug APK assembly. Do not repeat the A1/A2 implementation already present in baseline.

CI run [46522288181](https://github.com/PennStateCS/GPS-App/actions/runs/46522288181) passed Android unit tests, lint, debug APK assembly, and GeoKit JVM, ABI and consumer checks on `50c8e3c`. This predates the draft checkpoint work.
