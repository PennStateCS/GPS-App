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
