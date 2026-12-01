# Coordinates screen enhancements

Branch from main 42883fb4; independent of AR Phase 2. No schema or stored record changes.

## First work package
- Detail map uses existing GeoKit-backed StoredDatum.plot.
- Historical quality uses canonical solution classifier via GnssStatusInterpreter. Missing origin is unverified; derived/mixed is not reported. Invalid vertical accuracy is hidden and flagged. Correction age refers to capture.
- Expose accepted height/geoid source counts and final-epoch accuracy origin via MeasurementSummaryCodec.
- Expose EPSG, frame consistency, and conversion epoch policy without changing historical conversions.
- List refreshes on height model availability and labels coordinate fallback.
- Existing presentation expectations updated and focused tests added. No local build or physical validation.

## Next
Shared conversion snapshot, reactive selection, copy safety, effective placement, comparison and stakeout, thumbnail/lifecycle work. Registration history after Phase 2; projection factors require separate numerical verification.

## Second work package
- Selected coordinate reacts to repository Flow, including same-ID updates and deletion; selection changes clear old values and are saved across recreation. Guard model asynchronous publication by bind generation and selected record.
- Position/elevation share one GeoKit pipeline result; copy uses the displayed snapshot, includes reference context and refuses unavailable grids rather than copying raw fallback. Unknown CRS assumptions remain visible on screen.
- Map view destruction follows view lifecycle; thumbnail decode bounded to a 512 px preview. Broader retained view field cleanup and background row preparation remain future work.
- Updated list formatting regression expectations. No local Gradle/device execution.

## Third work package
- Linked-model summary uses GeoKit PlacementResolution (same inputs as renderer adapter), not nullable overrides alone. Show stored origin, scale multiplier, rotation, offsets and saved ENU move in configured units. Distinguish saved placement from runtime normalization/tracking and session adjustments. No historical event implies current alignment.
- Clipboard includes reference integrity and the actual conversion epoch policy. Added focused reference, clipboard and placement resolver tests. No test execution locally.
