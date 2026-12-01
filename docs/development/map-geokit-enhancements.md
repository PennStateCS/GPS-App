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
