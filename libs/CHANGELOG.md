# GeoKit changelog

One version for all five modules (`GEOKIT_VERSION` in `libs/gradle.properties`). Developer preview: no API stability
promise before 1.0; every public API change is visible in the committed ABI dumps (`libs/<module>/api/*.api`).

## Release process (lightweight)

1. Update this file under **Unreleased** in the same change as the code (API, numerical behaviour, integrity fixes).
2. `.\gradlew.bat -p libs test checkKotlinAbi` — if the API changed on purpose, run `updateKotlinAbi` and commit the dump.
3. `.\gradlew.bat -p libs publishAllPublicationsToLocalTestRepository` then `.\gradlew.bat -p libs/consumer-check test`.
4. For a tagged preview: set `GEOKIT_VERSION` (e.g. `0.2.0-preview1`), move **Unreleased** to a dated heading, tag
   `geokit-v<version>`. No external publishing without approval (see RELEASE-READINESS.md).

## Unreleased (0.1.0-SNAPSHOT)

### Surveying integrity
- `OccupationReferenceGate`: averaging is suspended while reference evidence is insufficient and the occupation stops
  after a configurable `referenceLossMs` (`REFERENCE_UNCERTAIN`, `RECEIVER_WARNING`); NOT_APPLICABLE evidence after a
  pole-tip binding stops (`REFERENCE_CHANGED`); provenance comes only from averaged epochs (`commit`,
  `uncertainAveraged`, `averagedByReference`).
- `ObservationSession(onAveraged = …)` reports each fix actually averaged.
- SurReal AR: AR altitude AUTO needs a valid vertical-accuracy figure (RTK status alone is not evidence; invalid / marker
  figures rejected); explicit Stored accepts unverified accuracy; no live-height substitute for a missing point height.

### Coordinate conversion
- One calculation for a position and its elevation details: `PipelineCoordinate.heightDetail` (h used, its frame, N,
  geoid model); `ConvertedCoordinate.geoid18EllipsoidalHeightM` / `geoid18UndulationM`. GEOID18 N is the N used, never
  re-derived from a displayed value. Numbers unchanged (golden / identity tests).
- `SourcePosition` rejects invalid input (non-finite or out-of-range lat/lon, non-finite epoch, NaN/infinite heights:
  unknown is `null`).

### Public API (breaking, SurReal AR updated)
- Removed `PipelineCoordinate.legacy` and `OccupationReferenceGate.uncertainAdmitted`.
- Now internal: `ModelHeightConverter`, `BetaCoordinateConverter`, `Lcc1`, `HomB`, the standard NMEA parsers
  (`GgaParser`, `RmcParser`, `GsaParser`, `ZdaParser`, `GstParser`, `AccuracyParser`; `DefaultNmeaRegistry` is the
  entry point), `GlbContainer.readHead`.
- Renamed `AccuracyEstimator.Accuracy1Sigma` → `AccuracyEstimate(horizontalM, verticalM)`, `estimate1SigmaMeters` →
  `estimate`; `StakeoutGuidance` `…Meters` parameters/fields → `…M`.
- `SpcsZone.areaOfUse` is a read-only `List<Double>` (was a mutable shared `DoubleArray`).
- ABI baseline introduced (KGP built-in, experimental ABI validation).

### Earlier in the developer preview (2026-11-28, merged at 9f58d17)
- Reliability: `TcpNmeaSource.start()` single connection; fail-closed correction age in `ObservationSession`.
- New mechanisms: `CorrectionAgeMonitor`, `NmeaFraming`, `HeightAdmission`, `EpochReference` + `OccupationReferenceGate`,
  `EmlidEpochReference`, `EmlidReachModel.hasImu`, conservative Emlid unknown-output rule, `GroundHeightHysteresis`,
  `ModelTransform.verticalExtent`, `VerticalAccuracyValidity.classify(vAcc, stdDevUp)`, `CaptureResult.hAccReported`.
- `PipelineCoordinate.zoneLabel` / `verticalDatumName`.
- Build: Java 17 API enforced; local Maven publishing (sources JARs, GPL-3.0 POM, LICENSE in JARs); `consumer-check`;
  architecture guard tests.

### Known limitations
- GEOID2022, NSRS2022 frames and SPCS2022 are NGS beta products (opt-in, not authoritative).
- `ModelTransform` previews ignore AR "move" shifts in the readiness preview.
- Java: Kotlin objects need `INSTANCE`; functions taking `CoordinateEpoch` (value class) are not callable from Java.
- No end-to-end field accuracy validation; nothing here is survey-grade certified.
