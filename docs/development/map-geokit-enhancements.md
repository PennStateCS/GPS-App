# Map GeoKit enhancements

Based on combined validation revision 7a057e23. Separate feature branch; main and integration untouched.

## Work package 1–2
- Shared receiver-core attribution extracted from Home; production Map consumes nullable currentFix + selected source + attribution + staleness. Legacy constructor seam retained for older controller fixtures. Draw throttled to 250 ms, invalidation immediate. Provider/generation changes clear trail and position.
- Live marker color uses shared quality classification for RTK Fixed; circle distinguishes reported and unverified values. Replay marker is explicitly labelled and cannot drive live stakeout. Loss clears dependent readouts, line, arrow, labels, and feedback latch. Selected relationship updates with position. Stakeout uses GeoKit status and accuracy warning, configured units, local offset label. Existing proximity feedback policy retained; uncertainty-aware arrival is not implied.
- No validation executed yet.

## Work package 3–5 (first pass)
- Shared map presentation uses one converted result for selected point / info window, labels actual reference and height unavailable/loading; no implicit raw altitude fallback. Saved horizontal accuracy uses stored provenance and units. Settings/geoid version refresh drawer and selection.
- Bounded descriptor caches (128 entries each), sampled marker/selected thumbnails, cancellation and identity fencing, reuse unchanged label descriptors, deleted visibility entries pruned, MapView callback identity and teardown. The existing thumbnail sampler bounds the shorter dimension, so extreme aspect ratios still need a stricter cap. No benchmark claim.
- Grid now reports actual CRS name and drawn spacing, or unsupported/empty state; remains viewport-centre UTM in metres. Configured projected grid datum transformation and background grid generation remain open.

## Work package 4–6 (second pass)
- Measure tool in Map Tools: two marker or map selections, GeoKit ellipsoidal distance, forward/reverse true azimuth, local offsets; coincident azimuth undefined. Temporary overlays/dialog only, no persisted coordinates. Explicitly approximate map taps and unverified epoch/target provenance; no vertical difference yet. Mutually exclusive with stakeout.
- Grid request captured on main, generated on Default dispatcher; generation token and map identity fence publication. Camera movement, mode changes and destruction invalidate pending geometry. UTM only; State Plane frame-aware integration remains open.
- Shared thumbnail decoder enforces 512 px longest decoded dimension (power-of-two sampling), including extreme aspect ratio files; legacy sampleSize contract retained. Added numerical and thumbnail regression source. No full tests executed.

## Work package 5–6 (third pass)
- State Plane 83 and opt-in SPCS2022 grid generation via existing GeoKit CRS registry / frame transformation lookup / ProjectedGrid. Transform sampled viewport boundary into selected frame and vertices back into map frame. Explicit h=0 and current epoch visualization approximation, beta label, no fallback to UTM for unavailable zone. Spacing remains projected metres. Not ground or terrain grid; rigorous grid-to-ground not implemented.
- Saved-point measurement adds height difference only for matching non-beta vertical reference, frame, known geoid model/version where needed, compatible epoch, and finite heights. Receiver MSL rejected because its model is unknown. Map taps remain horizontal only. Saved EPSG and epoch shown.
- Saved-target stakeout now displays the same compatible-reference vertical difference (target minus current, cut/fill). It is informational only; no vertical arrival claim. Performance tuning and source accuracy checks still needed.
- No compilation or tests executed. Control-network visualization, uncertainty policy and shared conversion caching remain outstanding.

## Shared conversion cache and stakeout confidence
- View-scoped 128-entry LRU-style cache keys complete saved record, settings and height-data version; reused by drawer, label, selected card, info window, measurement and stakeout target. Cleared on settings/data refresh and teardown; deleted/edited records pruned. Live conversions remain uncached. GeoKit confidence helper interprets reported radius geometrically without changing feedback or arrival policy. Tests authored, not executed. New GeoKit public API requires ABI check/update according to library policy.

## Historical registration network viewer
- Select a saved model anchor and Network in Map Tools, choose an explicit history event, inspect archived fit/check controls and horizontal residual lines, with vertical/spatial residuals on marker detail and horizontal RMS summary. Uses archived anchor ENU via GeoKit LocalEnu and StoredDatum plotting; never re-solves or mutates placement. Fail closed on unsupported solution, frame mismatch, malformed or oversized control list. Historical status is explicit, no current-placement claim. Background history load fenced by selection/map/generation; cleanup on toggle and view teardown. Control hull and model footprint overlays not included. Compilation/device validation pending.

## Final feature pass
- Exposed existing GeoKit horizontal control coverage calculation to return the hull and individual exterior flags; legacy outsideCount delegates to it. Historical map shows polygon and exterior check markers; no polygon for degenerate geometry. Coverage is descriptive, not an acceptance criterion. Added source-level ABI declarations for both new public APIs; generated ABI verification remains required. Updated invalid plotted record visibility cleanup. Main advanced by a tree-identical merge commit; merge parent included without overwriting feature code. CI pending.

## GeoKit extraction pass 1
- Moved frame-aware projected grid geometry and height compatibility into geokit-core; Map retains CRS selection and presentation adapter. Combined GeographicLib inverse returns forward/reverse azimuth and offsets from one calculation; MapMeasurement delegates. New library tests for inverse and height comparison, source-level ABI declarations updated; compile/ABI generation not verified. Stakeout aggregation, track filter and registration geometry extraction remain.

## GeoKit extraction pass 2
- Added pure StakeoutCalculation aggregating a single inverse measurement, existing proximity status and confidence; cut/fill classification in library. Map keeps observation attribution and UI/feedback, and displays undefined azimuth at coincidence. TrackPointFilter accepts typed positions/course with explicit thresholds; Map retains trail size and rendering. RegistrationNetworkGeometry reconstructs typed residual endpoints, magnitudes and fit hull/check coverage in anchor ENU; app retains archive decoding and StoredDatum plot conversion. Added library tests for all three and manually updated ABI declarations. No test execution yet.

## Cross-screen integration pass 1
- AR coordinate labels, anchor-input debug logs, resolved anchor diagnostics and pending terrain diagnostics now share one inverse calculation per distance/azimuth pair. Coincident point labels omit direction; diagnostic numeric sentinel retained for compatibility. Moved height comparison adapter into shared coords/ElevationComparison, retaining Map alias. AR antenna/pole-tip and static-site epoch policies unchanged. Build/tests pending; remaining cross-screen UI and geometry work not included.

## Cross-screen integration pass 2
- Coordinate detail now provides Compare coordinates with explicit second saved-point selection; shared SavedCoordinateComparison uses known stored frames, plotted positions, GeoKit inverse and shared height comparison. Read-only, no common-epoch propagation; refuses unknown/inconsistent frame. Worker fenced by selection, settings, height data version and view teardown. Existing UI unchanged otherwise. Saved-point comparison only; live-position comparison and Home grid remain outstanding. Build/device validation pending.
