# Home GeoKit enhancements

Independent branch from main 42883fb4.

## First implementation
- Preserve GeoKit per-axis standard deviations and use native measurement provenance for Home and report quality. Unknown/derived accuracy cannot be treated as receiver reported. Toolbar uses the same provenance rule and retains its existing DOP fallback.
- Home map uses the receiver core's attributed observation, including replay labeling and invalidation on loss. No duplicate wall-clock stale-fix logic. Saved points use StoredDatum.plot for camera bounds. Camera throttling uses monotonic elapsed time.
- GNSS report uses the matching toolbar correction state and native fix. Reject nonfinite/invalid display inputs.
- Existing conversion and capture policy unchanged. No database or AR changes.
- Full validation deferred; review toolbar fixtures that formerly assumed untagged accuracy was reported.

## Next
Actual conversion health from toolbar frames; honest satellite count formatting; arrival rate/readiness; lifecycle and UI improvements.

## Second implementation
- Home coordinate settings consumes the existing toolbar conversion frame, matched against selected source/receiver, coordinate settings and connection generation. Shows actual output, grid coverage, height availability, live recorded source/output frame and transformation/epoch. No extra per-fix conversion and no stale coordinate numbers in this card.
- Shared satellite count presentation retains unknown denominators and real zero values, and does not invent visible counts when reports disagree. Home and toolbar share this formatter.
- Rate-limit map location updates to 500 ms while retaining immediate withdrawal on an unattributed/invalid fix. Track provider and connection generation for camera resets. Use original switchboard fix for status. Added focused regression source; tagged existing fixtures that explicitly intend receiver-reported accuracy. Additional older toolbar tests may require fixture updates.
- Outstanding: fix arrival rate (must measure accepted observation arrivals rather than NMEA throughput), explicit capture readiness via existing policy, richer layout and configured accuracy units, full validation. No changes to capture thresholds.

## Third implementation
- Field Status displays a read-only capture admission summary using GeoKit CaptureAdmission and the selected capture preset. Replay and unattributed observations cannot qualify. Explicitly distinguish stateless basic admission from occupation-specific reference, freshness, duration, and precision gates.
- Show coarse receive age from the existing monotonic arrival provenance, never GNSS UTC or wall-clock subtraction. Unknown arrival time remains hidden.
- Skip chip reinflation if the actual chip presentation is unchanged.
- Fix arrival rate remains outstanding: a reliable rate requires counting source observations at the switchboard rather than counting conflated StateFlow updates. No full validation performed.

## Fourth implementation
- Measure normalized observation publication rate under the switchboard publication lock, using a constant-memory two-second window. Clear on rebind, transform failure or stale fix. Label as published fixes/s, not raw receiver frequency (upstream conflation can discard observations).
- Home accuracy presentation respects selected linear units; classification remains in metres. Metre formatting preserved for existing users.
- Separate configured settings and live conversion rows with a Material section heading. Existing default summary remains unchanged for tests and other consumers.
- Added focused rate-window regression tests. No local validation. Remaining work includes legacy badge consolidation, rate attribution across reconnects within one binding, layout testing, and full validation.

## Fifth implementation: dashboard cleanup and lifecycle
- Removed the always-GONE Home FixBadge from both layouts and its two collectors. Removed Home-only replay wrappers for fix, sky and diagnostic data; the shared switchboard/diagnostics remain authoritative. Removed redundant provider collector; attributed map stream already fences source/provider/generation.
- Reset publication rate on connection generation changes in the same binding. Unknown generation cannot establish reconnect identity; existing stale/rebind resets still apply.
- Reuse coordinate settings rows when their structural keys remain unchanged. Update text in place, and avoid rewriting Field Status headline/action/warnings on chip-only updates.
- Phone/tablet detail text can wrap rather than clipping provenance and warnings; table columns can shrink. Tablet map/sidebar weights adjusted where applicable; existing navigation and themes preserved. Physical layout inspection outstanding.
- Map callback fenced by owning MapView; tile callbacks check active map; map state stored in a dedicated Bundle; stop animation and detach callbacks/source during destruction; clear retained row references. No local build or device validation.
