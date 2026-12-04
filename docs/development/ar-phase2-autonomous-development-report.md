# Phase 2 advanced registration development

## Starting state

PR [#47](https://github.com/PennStateCS/GPS-App/pull/47) merged. Its last head was
`2d8d460651449909fd1f7e7aab3eb7916319d5f3`. The starting branch and baseline are
`main` at `174a92d1cc1df5197b417cd504cea0a4bd62d849`.
The development branch is `feature/ar-phase2-advanced-registration`.
The earlier registration-quality and finalization branches still existed at checkout.
No other open PR was returned. No CLAUDE.md or AGENTS.md was present in the checkout.
The tracked module ownership guide places alignment math in geokit-ar.

## Feature inventory and backlog

| Task | Priority | Status | Implementation | Verification | Commit |
|---|---|---|---|---|---|
| Existing translation, heading, vertical, robust registration and independent checks | 1 | Completed and verified | RegistrationCalculation, RegistrationAssessment, RegistrationVerticalAlignment | PR #47 CI and earlier official report | baseline |
| Recovery, undo, redo, placement saves and history events | 1 | Completed and verified | RegistrationPlacementDraft, RegistrationHistory, Room generation and receipts | PR #47 CI and earlier Robolectric tests | baseline |
| Physical AR tracking, field repeatability, interrupted saves and release recovery dialogs | 1 | Blocked | Production paths exist | Tablet, ARCore, instrumentation and field controls outstanding | baseline |
| Full 3D rigid solver | 2 | Completed and verified | RigidCalibration, RigidCalibrationDiagnostics, RigidTransform3D | Existing weighted Kabsch fixtures, uncertainty/observability tests, PR #47 JVM CI | baseline |
| Explicit positive-scale similarity solver | 3 | Not started | No published similarity fit found | Needs weighted SVD oracle, planar, reflection and holdout cases | — |
| Geometry | 4 | In progress | Existing rotation lever arms, horizontal coverage, held-out sensitivity and radial trends | Existing JVM tests; extend for advanced fits | baseline |
| Advanced placement and scale approval | 5 | Deferred | ModelPlacement stores scale, pitch and roll, but ModelMove and its recovery and transaction payload encode ENU plus yaw only | Requires composition, undo/redo, receipt replay and renderer tests | — |
| Verification report | 6 | In progress | JSON already records fit/check vectors, RMS, weights, model hash, placement and app version | Audit missing version/provenance fields and CSV | baseline |
| History comparison | 7 | Not started | Rows support individual inspection, controls-only restore and edit events | Verify compatibility and read-only behavior | — |
| Identity and provenance | 8 | In progress | Model-byte fingerprints, reference frame, epoch and vertical policy already checked | Review historical measurement provenance and legacy archives | baseline |
| Candidate assistance | 9 | Not started | Manual pairing exists | Only advisory proposals are in scope | — |
| Performance | 10 | Deferred | Existing bounds on history, archive bytes and held-out calculations | Require evidence of cost before tuning | baseline |

The original roadmap's unchecked 2B3–2B5 entries predate the merged recovery, history
and storage work. The source and the finalization validation report supersede those interim entries.
The official report's 2,463 passing app tests and four skips are historical Windows results.

## Verification environment

Local command `./gradlew -p libs :geokit-ar:test --console=plain` could not download Gradle
9.6.0 (network unreachable). There is a Java runtime, no Kotlin compiler or Android SDK.
Use the draft PR's existing CI for compiled JVM tests, public ABI, published-artifact consumer,
Android unit/Robolectric tests, lint and debug assembly. Release compilation and connected
instrumentation are separate tasks. The field checklist is in the
[official validation report](../validation/ar-phase2-finalization-official-validation.md).
