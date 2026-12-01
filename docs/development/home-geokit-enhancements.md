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
